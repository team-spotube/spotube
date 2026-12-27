//! Pure-Rust MP4 (`shiguredo_mp4`) and WebM/Matroska (`matroska-demuxer`) video demuxer.

use std::io::Cursor;

use matroska_demuxer::{Frame as MkvFrame, MatroskaFile, TrackType};
use shiguredo_mp4::TrackKind;
use shiguredo_mp4::boxes::SampleEntry;
use shiguredo_mp4::demux::{Input, Mp4FileDemuxer};

/// Video codec of a demuxed track.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum VideoCodec {
    H264,
    Hevc,
    Vp9,
    Av1,
}

/// Out-of-band codec configuration extracted from the container.
#[derive(Debug, Clone)]
pub enum CodecConfig {
    /// H.264 AVCC configuration: NAL length prefix size (1..=4) plus raw SPS/PPS NAL units.
    H264Avcc {
        length_size: usize,
        param_nals: Vec<Vec<u8>>,
    },
    /// H.264 Annex B (start-code delimited, parameter sets in-band).
    H264AnnexB,
    /// HEVC HVCC configuration: NAL length prefix size (1..=4) plus raw VPS/SPS/PPS NAL units.
    HevcHvcc {
        length_size: u8,
        param_nals: Vec<Vec<u8>>,
    },
    /// HEVC Annex B (start-code delimited, parameter sets in-band).
    HevcAnnexB,
    /// VP9 / AV1 require no out-of-band parameter sets for decoding.
    None,
}

/// One coded video packet in decode order.
#[derive(Debug, Clone)]
pub struct DemuxedSample {
    pub data: Vec<u8>,
    pub pts_ms: i64,
    pub duration_ms: u32,
}

/// A demuxed video track ready for decoding.
#[derive(Debug, Clone)]
pub struct DemuxedVideo {
    pub codec: VideoCodec,
    pub config: CodecConfig,
    pub samples: Vec<DemuxedSample>,
}

/// Auto-detects MP4 or WebM/Matroska from [bytes] and extracts the first video track.
pub fn demux_video(bytes: &[u8]) -> Result<DemuxedVideo, String> {
    if bytes.len() < 8 {
        return Err("video data too short".to_string());
    }
    // EBML header magic: 0x1A 0x45 0xDF 0xA3 (WebM / Matroska)
    if bytes.starts_with(&[0x1A, 0x45, 0xDF, 0xA3]) {
        demux_matroska(bytes)
    } else {
        demux_mp4(bytes)
    }
}

fn demux_mp4(bytes: &[u8]) -> Result<DemuxedVideo, String> {
    let mut demuxer = Mp4FileDemuxer::new();
    while let Some(required) = demuxer.required_input() {
        let start = required.position as usize;
        if start >= bytes.len() {
            demuxer.handle_input(Input {
                position: required.position,
                data: &[],
            });
            break;
        }
        let end = match required.size {
            Some(sz) => start.saturating_add(sz).min(bytes.len()),
            None => bytes.len(),
        };
        demuxer.handle_input(Input {
            position: required.position,
            data: &bytes[start..end],
        });
    }

    let video_track_id = demuxer
        .tracks()
        .map_err(|e| format!("mp4 tracks: {e}"))?
        .iter()
        .find(|t| t.kind == TrackKind::Video)
        .map(|t| t.track_id)
        .ok_or_else(|| "mp4 contains no video track".to_string())?;

    let mut codec: Option<VideoCodec> = None;
    let mut config: Option<CodecConfig> = None;
    let mut samples = Vec::new();

    while let Some(sample) = demuxer
        .next_sample()
        .map_err(|e| format!("mp4 sample: {e}"))?
    {
        if sample.track.track_id != video_track_id {
            continue;
        }
        if codec.is_none()
            && let Some(entry) = sample.sample_entry
        {
            let (c, cfg) = parse_mp4_sample_entry(entry)?;
            codec = Some(c);
            config = Some(cfg);
        }
        let start = sample.data_offset as usize;
        let end = start.saturating_add(sample.data_size);
        if end > bytes.len() {
            return Err("mp4 sample extends past end of file".to_string());
        }
        let timescale = sample.track.timescale.get() as i64;
        let pts_ticks =
            (sample.timestamp as i64).saturating_add(sample.composition_time_offset.unwrap_or(0));
        let pts_ms = pts_ticks.saturating_mul(1000) / timescale;
        let duration_ms = ((sample.duration as u64).saturating_mul(1000) / timescale as u64) as u32;

        samples.push(DemuxedSample {
            data: bytes[start..end].to_vec(),
            pts_ms,
            duration_ms,
        });
    }

    let codec = codec.ok_or_else(|| "mp4 video track had no sample entry".to_string())?;
    let config = config.unwrap_or(CodecConfig::None);
    if samples.is_empty() {
        return Err("mp4 video track has no samples".to_string());
    }
    fill_missing_durations(&mut samples);
    Ok(DemuxedVideo {
        codec,
        config,
        samples,
    })
}

fn parse_mp4_sample_entry(entry: &SampleEntry) -> Result<(VideoCodec, CodecConfig), String> {
    match entry {
        SampleEntry::Avc1(avc1) => {
            let avcc = &avc1.avcc_box;
            let length_size = avcc.length_size_minus_one.get() as usize + 1;
            let mut param_nals = Vec::with_capacity(avcc.sps_list.len() + avcc.pps_list.len());
            param_nals.extend(avcc.sps_list.iter().cloned());
            param_nals.extend(avcc.pps_list.iter().cloned());
            Ok((
                VideoCodec::H264,
                CodecConfig::H264Avcc {
                    length_size,
                    param_nals,
                },
            ))
        }
        SampleEntry::Hvc1(hvc1) => Ok(extract_hvcc(&hvc1.hvcc_box)),
        SampleEntry::Hev1(hev1) => Ok(extract_hvcc(&hev1.hvcc_box)),
        SampleEntry::Vp09(_) => Ok((VideoCodec::Vp9, CodecConfig::None)),
        SampleEntry::Av01(_) => Ok((VideoCodec::Av1, CodecConfig::None)),
        other => Err(format!("unsupported mp4 video sample entry: {other:?}")),
    }
}

fn extract_hvcc(hvcc: &shiguredo_mp4::boxes::HvccBox) -> (VideoCodec, CodecConfig) {
    let length_size = hvcc.length_size_minus_one.get() + 1;
    let mut param_nals = Vec::new();
    for arr in &hvcc.nalu_arrays {
        param_nals.extend(arr.nalus.iter().cloned());
    }
    (
        VideoCodec::Hevc,
        CodecConfig::HevcHvcc {
            length_size,
            param_nals,
        },
    )
}

fn demux_matroska(bytes: &[u8]) -> Result<DemuxedVideo, String> {
    let mut mkv =
        MatroskaFile::open(Cursor::new(bytes)).map_err(|e| format!("matroska open: {e}"))?;

    let timestamp_scale_ns = mkv.info().timestamp_scale().get();
    let track = mkv
        .tracks()
        .iter()
        .find(|t| t.track_type() == TrackType::Video)
        .ok_or_else(|| "webm/mkv contains no video track".to_string())?;

    let track_number = track.track_number().get();
    let codec_id = track.codec_id();
    let codec_private = track.codec_private().map(|b| b.to_vec());
    let default_duration_ms = track
        .default_duration()
        .map(|ns| (ns.get() / 1_000_000) as u32)
        .unwrap_or(0);

    let (codec, config) = match codec_id {
        "V_VP9" => (VideoCodec::Vp9, CodecConfig::None),
        "V_AV1" => (VideoCodec::Av1, CodecConfig::None),
        "V_MPEG4/ISO/AVC" => {
            let cfg = match codec_private.as_deref() {
                Some(data) if !data.is_empty() => parse_raw_avcc(data)?,
                _ => CodecConfig::H264AnnexB,
            };
            (VideoCodec::H264, cfg)
        }
        "V_MPEGH/ISO/HEVC" => {
            let cfg = match codec_private.as_deref() {
                Some(data) if !data.is_empty() => parse_raw_hvcc(data)?,
                _ => CodecConfig::HevcAnnexB,
            };
            (VideoCodec::Hevc, cfg)
        }
        other => return Err(format!("unsupported webm/mkv video codec: {other}")),
    };

    let mut samples = Vec::new();
    let mut frame = MkvFrame::default();
    while mkv
        .next_frame(&mut frame)
        .map_err(|e| format!("matroska frame: {e}"))?
    {
        if frame.track != track_number || frame.data.is_empty() {
            continue;
        }
        let pts_ms = ((frame.timestamp as i128) * (timestamp_scale_ns as i128) / 1_000_000) as i64;
        let duration_ms = frame
            .duration
            .map(|d| ((d as u128) * (timestamp_scale_ns as u128) / 1_000_000) as u32)
            .unwrap_or(default_duration_ms);
        samples.push(DemuxedSample {
            data: frame.data.clone(),
            pts_ms,
            duration_ms,
        });
    }

    if samples.is_empty() {
        return Err("webm/mkv video track has no frames".to_string());
    }
    fill_missing_durations(&mut samples);
    Ok(DemuxedVideo {
        codec,
        config,
        samples,
    })
}

/// Parses an ISO/IEC 14496-15 AVCDecoderConfigurationRecord (`avcC` payload).
fn parse_raw_avcc(data: &[u8]) -> Result<CodecConfig, String> {
    if data.len() < 7 {
        return Err("avcC config too short".to_string());
    }
    let length_size = (data[4] & 0x03) as usize + 1;
    let num_sps = (data[5] & 0x1F) as usize;
    let mut offset = 6;
    let mut param_nals = Vec::new();
    for _ in 0..num_sps {
        if offset + 2 > data.len() {
            break;
        }
        let len = u16::from_be_bytes([data[offset], data[offset + 1]]) as usize;
        offset += 2;
        if offset + len > data.len() {
            break;
        }
        param_nals.push(data[offset..offset + len].to_vec());
        offset += len;
    }
    if offset < data.len() {
        let num_pps = data[offset] as usize;
        offset += 1;
        for _ in 0..num_pps {
            if offset + 2 > data.len() {
                break;
            }
            let len = u16::from_be_bytes([data[offset], data[offset + 1]]) as usize;
            offset += 2;
            if offset + len > data.len() {
                break;
            }
            param_nals.push(data[offset..offset + len].to_vec());
            offset += len;
        }
    }
    Ok(CodecConfig::H264Avcc {
        length_size,
        param_nals,
    })
}

/// Parses an ISO/IEC 14496-15 HEVCDecoderConfigurationRecord (`hvcC` payload).
fn parse_raw_hvcc(data: &[u8]) -> Result<CodecConfig, String> {
    if data.len() < 23 {
        return Err("hvcC config too short".to_string());
    }
    let length_size = (data[21] & 0x03) + 1;
    let num_arrays = data[22] as usize;
    let mut offset = 23;
    let mut param_nals = Vec::new();
    for _ in 0..num_arrays {
        if offset + 3 > data.len() {
            break;
        }
        let num_nalus = u16::from_be_bytes([data[offset + 1], data[offset + 2]]) as usize;
        offset += 3;
        for _ in 0..num_nalus {
            if offset + 2 > data.len() {
                break;
            }
            let len = u16::from_be_bytes([data[offset], data[offset + 1]]) as usize;
            offset += 2;
            if offset + len > data.len() {
                break;
            }
            param_nals.push(data[offset..offset + len].to_vec());
            offset += len;
        }
    }
    Ok(CodecConfig::HevcHvcc {
        length_size,
        param_nals,
    })
}

/// Estimates missing sample durations from neighbouring PTS values (fallback: 33 ms / 30 fps).
fn fill_missing_durations(samples: &mut [DemuxedSample]) {
    let mut pts_sorted: Vec<i64> = samples.iter().map(|s| s.pts_ms).collect();
    pts_sorted.sort_unstable();
    let default_ms = pts_sorted
        .windows(2)
        .map(|w| w[1] - w[0])
        .find(|&d| d > 0 && d < 1000)
        .unwrap_or(33) as u32;
    for sample in samples.iter_mut() {
        if sample.duration_ms == 0 {
            sample.duration_ms = default_ms;
        }
    }
}
