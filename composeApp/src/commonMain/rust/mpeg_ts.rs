//! MPEG transport streams (`.ts`, the usual segments of HLS), which symphonia has no demuxer for:
//! gives the AAC or MP3 stream in one (found by `mpeg2ts-reader`) to symphonia as if it were a
//! plain `.aac`/`.mp3` file.
#![cfg_attr(any(target_os = "android", target_os = "ios"), allow(dead_code))]

use std::io::{self, Cursor, Read, Seek, SeekFrom};

use mpeg2ts_reader::StreamType;
use mpeg2ts_reader::demultiplex::{
    DemuxContext, Demultiplex, FilterChangeset, FilterRequest, NullPacketFilter, PatPacketFilter, PmtPacketFilter,
};
use mpeg2ts_reader::packet::{Packet, Pid};
use mpeg2ts_reader::packet_filter_switch;
use mpeg2ts_reader::pes::{ElementaryStreamConsumer, PesContents, PesHeader, PesPacketFilter, PtsDts};
use mpeg2ts_reader::psi::pat::PAT_PID;
use symphonia::core::io::MediaSource;

const PACKET: usize = Packet::SIZE;
const SYNC: u8 = Packet::SYNC_BYTE;
/// Bytes read to recognize a stream: three packets.
const PROBE: usize = PACKET * 2 + 1;
/// Tables come at least every few hundred ms; without one after this much, there is none.
const MAX_BEFORE_AUDIO: u64 = 8 * 1024 * 1024;
/// How far before the end of a file its last audio timestamp is looked for.
const TAIL: u64 = 512 * 1024;
/// Timestamps count at 90 kHz and wrap at 33 bits.
const PTS_WRAP: u64 = 1 << 33;

/// Unwraps [source], positioned at its start, if it holds a transport stream; else it is as before.
/// For sources that can't seek back.
pub(crate) fn unwrap_stream(mut source: Box<dyn MediaSource>) -> io::Result<Box<dyn MediaSource>> {
    let mut head = Vec::with_capacity(PROBE);
    (&mut source).take(PROBE as u64).read_to_end(&mut head)?;
    let is_ts = is_transport_stream(&head);
    let whole = Box::new(Prefixed { head: Cursor::new(head), rest: source });
    Ok(if is_ts { Box::new(TsAudio::new(whole)) } else { whole })
}

/// Like [unwrap_stream] for a seekable file, also telling how long the audio is (ms).
pub(crate) fn unwrap_file(mut source: Box<dyn MediaSource>) -> io::Result<(Box<dyn MediaSource>, Option<u64>)> {
    let mut head = Vec::with_capacity(PROBE);
    (&mut source).take(PROBE as u64).read_to_end(&mut head)?;
    source.seek(SeekFrom::Start(0))?;
    if !is_transport_stream(&head) {
        return Ok((source, None));
    }
    // Only a nicety: the audio plays without it.
    let duration_ms = duration_ms(&mut source).unwrap_or(None);
    source.seek(SeekFrom::Start(0))?;
    Ok((Box::new(TsAudio::new(source)), duration_ms))
}

fn is_transport_stream(head: &[u8]) -> bool {
    head.len() == PROBE && head.iter().step_by(PACKET).all(|b| *b == SYNC)
}

fn duration_ms(source: &mut Box<dyn MediaSource>) -> io::Result<Option<u64>> {
    let Some(len) = source.byte_len() else {
        return Ok(None);
    };
    let mut found = Audio::default();
    let mut demuxer = Demultiplex::new(&mut found);
    let mut packet = [0u8; PACKET];
    let mut start = 0;
    while found.last_pts.is_none() && start < len.min(MAX_BEFORE_AUDIO) {
        source.read_exact(&mut packet)?;
        demuxer.push(&mut found, &packet);
        start += PACKET as u64;
    }
    let Some(first) = found.last_pts else {
        return Ok(None);
    };
    let tail = len.saturating_sub(TAIL) / PACKET as u64 * PACKET as u64;
    if tail > start {
        source.seek(SeekFrom::Start(tail))?;
    }
    while source.read_exact(&mut packet).is_ok() {
        demuxer.push(&mut found, &packet);
    }
    let last = found.last_pts.unwrap_or(first);
    let ticks = (last + PTS_WRAP - first) % PTS_WRAP;
    // The last timestamp is where the last run of frames starts.
    Ok(Some(ticks / 90 + adts_duration_ms(&found.data[found.last_pes_at..])))
}

fn adts_duration_ms(data: &[u8]) -> u64 {
    const RATES: [u64; 13] =
        [96_000, 88_200, 64_000, 48_000, 44_100, 32_000, 24_000, 22_050, 16_000, 12_000, 11_025, 8_000, 7_350];
    let mut at = 0;
    let mut frames = 0;
    let mut rate = 0;
    while let Some(header) = data.get(at..at + 7).filter(|h| h[0] == 0xff && h[1] & 0xf6 == 0xf0) {
        rate = RATES.get((header[2] >> 2 & 0xf) as usize).copied().unwrap_or(0);
        let length = (header[3] as usize & 3) << 11 | (header[4] as usize) << 3 | header[5] as usize >> 5;
        if length < 7 {
            break;
        }
        frames += header[6] as u64 % 4 + 1;
        at += length;
    }
    if rate == 0 { 0 } else { frames * 1024 * 1000 / rate }
}

/// [head] was already read off [rest].
struct Prefixed {
    head: Cursor<Vec<u8>>,
    rest: Box<dyn MediaSource>,
}

impl Read for Prefixed {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        match self.head.read(buf)? {
            0 => self.rest.read(buf),
            n => Ok(n),
        }
    }
}

impl Seek for Prefixed {
    fn seek(&mut self, _: SeekFrom) -> io::Result<u64> {
        Err(io::ErrorKind::Unsupported.into())
    }
}

impl MediaSource for Prefixed {
    fn is_seekable(&self) -> bool {
        false
    }

    fn byte_len(&self) -> Option<u64> {
        None
    }
}

/// The audio of a transport stream. Forward only: that is all the demuxers of raw AAC and MP3
/// need to skip to a later time exactly, and seekable they would guess the duration instead.
struct TsAudio {
    source: Box<dyn MediaSource>,
    demuxer: Demultiplex<Audio>,
    audio: Audio,
    read_at: usize,
    packet: [u8; PACKET],
    consumed: u64,
}

impl TsAudio {
    fn new(source: Box<dyn MediaSource>) -> Self {
        let mut audio = Audio::default();
        Self { source, demuxer: Demultiplex::new(&mut audio), audio, read_at: 0, packet: [0; PACKET], consumed: 0 }
    }

    /// Reads the next packet, skipping to one if the stream lost its rhythm. False at the end.
    fn next_packet(&mut self) -> io::Result<bool> {
        let mut filled = 0;
        loop {
            while filled < PACKET {
                match self.source.read(&mut self.packet[filled..]) {
                    Ok(0) => return Ok(false),
                    Ok(n) => {
                        filled += n;
                        self.consumed += n as u64;
                    }
                    Err(e) if e.kind() == io::ErrorKind::Interrupted => {}
                    Err(e) => return Err(e),
                }
            }
            if self.packet[0] == SYNC {
                return Ok(true);
            }
            let next = self.packet.iter().position(|b| *b == SYNC).unwrap_or(PACKET);
            self.packet.copy_within(next.., 0);
            filled = PACKET - next;
        }
    }
}

impl Read for TsAudio {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        if buf.is_empty() {
            return Ok(0);
        }
        while self.read_at == self.audio.data.len() {
            self.audio.data.clear();
            self.read_at = 0;
            let more = self.next_packet()?;
            if more {
                self.demuxer.push(&mut self.audio, &self.packet);
            }
            // Encrypted packets are dropped by the demuxer, so those streams end up here too.
            if !self.audio.any && (!more || self.consumed > MAX_BEFORE_AUDIO) {
                return Err(io::Error::new(io::ErrorKind::Unsupported, "MPEG-TS stream has no readable AAC or MP3 audio"));
            }
            if !more {
                return Ok(0);
            }
        }
        let available = &self.audio.data[self.read_at..];
        let count = available.len().min(buf.len());
        buf[..count].copy_from_slice(&available[..count]);
        self.read_at += count;
        Ok(count)
    }
}

impl Seek for TsAudio {
    fn seek(&mut self, _: SeekFrom) -> io::Result<u64> {
        Err(io::ErrorKind::Unsupported.into())
    }
}

impl MediaSource for TsAudio {
    fn is_seekable(&self) -> bool {
        false
    }

    fn byte_len(&self) -> Option<u64> {
        None
    }
}

packet_filter_switch! {
    Filter<Audio> {
        Pat: PatPacketFilter<Audio>,
        Pmt: PmtPacketFilter<Audio>,
        Pes: PesPacketFilter<Audio, AudioStream>,
        Ignored: NullPacketFilter<Audio>,
    }
}

/// What came out of the demuxer: the bytes of one audio stream.
#[derive(Default)]
pub struct Audio {
    changes: FilterChangeset<Filter>,
    /// The program being read, by the pid of its map; others are ignored.
    program: Option<Pid>,
    data: Vec<u8>,
    any: bool,
    last_pts: Option<u64>,
    /// Where in [data] the bytes that [last_pts] belongs to start.
    last_pes_at: usize,
}

impl DemuxContext for Audio {
    type F = Filter;

    fn filter_changeset(&mut self) -> &mut FilterChangeset<Filter> {
        &mut self.changes
    }

    fn construct(&mut self, request: FilterRequest<'_, '_>) -> Filter {
        match request {
            FilterRequest::ByPid(PAT_PID) => Filter::Pat(PatPacketFilter::default()),
            FilterRequest::Pmt { pid, program_number } => Filter::Pmt(PmtPacketFilter::new(pid, program_number)),
            FilterRequest::ByStream { program_pid, pmt, stream_info, .. } => {
                let first = pmt.streams().find(|s| {
                    matches!(s.stream_type(), StreamType::ADTS | StreamType::ISO_11172_AUDIO | StreamType::ISO_138183_AUDIO)
                });
                let wanted = first.is_some_and(|s| s.elementary_pid() == stream_info.elementary_pid());
                if wanted && *self.program.get_or_insert(program_pid) == program_pid {
                    Filter::Pes(PesPacketFilter::new(AudioStream))
                } else {
                    Filter::Ignored(NullPacketFilter::default())
                }
            }
            _ => Filter::Ignored(NullPacketFilter::default()),
        }
    }
}

pub struct AudioStream;

impl ElementaryStreamConsumer<Audio> for AudioStream {
    fn start_stream(&mut self, _: &mut Audio) {}

    fn begin_packet(&mut self, audio: &mut Audio, header: PesHeader<'_>) {
        let payload = match header.contents() {
            PesContents::Parsed(Some(parsed)) => {
                if let Ok(PtsDts::PtsOnly(Ok(pts)) | PtsDts::Both { pts: Ok(pts), .. }) = parsed.pts_dts() {
                    audio.last_pts = Some(pts.value());
                    audio.last_pes_at = audio.data.len();
                }
                parsed.payload()
            }
            PesContents::Payload(payload) => payload,
            PesContents::Parsed(None) => return,
        };
        self.continue_packet(audio, payload);
    }

    fn continue_packet(&mut self, audio: &mut Audio, data: &[u8]) {
        audio.data.extend_from_slice(data);
        audio.any |= !data.is_empty();
    }

    fn end_packet(&mut self, _: &mut Audio) {}

    fn continuity_error(&mut self, _: &mut Audio) {}
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;

    fn packet(pid: u16, starts: bool, count: usize, payload: &[u8]) -> Vec<u8> {
        let stuffing = PACKET - 4 - payload.len();
        let mut out = vec![SYNC, (starts as u8) << 6 | (pid >> 8) as u8, pid as u8, (if stuffing > 0 { 0x30 } else { 0x10 }) | (count % 16) as u8];
        if stuffing > 0 {
            out.push(stuffing as u8 - 1);
            out.extend(std::iter::repeat_n(0xff, stuffing - 1));
            if stuffing > 1 {
                out[5] = 0;
            }
        }
        out.extend_from_slice(payload);
        assert_eq!(out.len(), PACKET);
        out
    }

    fn table(id: u8, body: &[u8]) -> Vec<u8> {
        let length = 5 + body.len() + 4;
        let mut out = vec![0, id, 0xb0, length as u8, 0, 1, 0xc1, 0, 0];
        out.extend_from_slice(body);
        let crc = out[1..].iter().fold(u32::MAX, |crc, byte| {
            (0..8).fold(crc ^ (*byte as u32) << 24, |c, _| if c >> 31 == 1 { c << 1 ^ 0x04c1_1db7 } else { c << 1 })
        });
        out.extend_from_slice(&crc.to_be_bytes());
        out
    }

    /// Video on 0x100, [stream_type] on 0x101; each run of audio bytes is a PES at its timestamp.
    fn stream(stream_type: u8, runs: &[(u64, &[u8])]) -> Vec<u8> {
        let pmt = [0xe1, 0x01, 0xf0, 2, 9, 9, 0x1b, 0xe1, 0x00, 0xf0, 1, 7, stream_type, 0xe1, 0x01, 0xf0, 0];
        let mut out = packet(0, true, 0, &table(0, &[0, 0, 0xe0, 0x10, 0, 1, 0xe0, 0x20]));
        out.extend(packet(0x20, true, 0, &table(2, &pmt)));
        let mut count = 0;
        for (index, (pts, data)) in runs.iter().enumerate() {
            out.extend(packet(0x100, true, index, b"\0\0\x01\xe0video"));
            let p = *pts;
            let mut pes = vec![0, 0, 1, 0xc0, 0, 0, 0x80, 0x80, 6];
            pes.extend([(p >> 29) as u8 & 0xe | 0x21, (p >> 22) as u8, (p >> 14) as u8 | 1, (p >> 7) as u8, (p << 1) as u8 | 1, 0xff]);
            pes.extend_from_slice(data);
            for (index, chunk) in pes.chunks(150).enumerate() {
                out.extend(packet(0x101, index == 0, count, chunk));
                count += 1;
            }
        }
        out
    }

    fn read(data: Vec<u8>) -> io::Result<Vec<u8>> {
        let mut out = Vec::new();
        unwrap_stream(Box::new(Cursor::new(data)))?.read_to_end(&mut out).map(|_| out)
    }

    #[test]
    fn reads_the_audio_out_of_a_stream_with_video() {
        let (a, b) = (vec![1u8; 400], vec![SYNC; 333]);
        let expected = [a.clone(), b.clone()].concat();
        let ts = stream(0x0f, &[(0, &a), (9_000, &b)]);
        assert_eq!(read(ts.clone()).unwrap(), expected);
        // The next HLS segment starts over with its tables; junk in between is skipped.
        assert_eq!(read([ts.clone(), vec![5; 20], ts].concat()).unwrap(), [expected.clone(), expected].concat());
    }

    #[test]
    fn other_streams_pass_through_and_unknown_audio_is_refused() {
        assert_eq!(read(vec![SYNC; 10]).unwrap(), vec![SYNC; 10]);
        assert_eq!(read(vec![3; 5_000]).unwrap(), vec![3; 5_000]);
        assert_eq!(read(stream(0x81, &[(0, &[1])])).unwrap_err().kind(), io::ErrorKind::Unsupported);
    }

    #[test]
    fn a_file_knows_its_duration() {
        // One 48 kHz ADTS frame of 107 bytes: 21 ms.
        let mut frame = vec![0xff, 0xf1, 0x4c, 0x80, 107 >> 3, (107 & 7) << 5, 0];
        frame.resize(107, 0);
        // The timestamp wraps on the way.
        let ts = stream(0x0f, &[(PTS_WRAP - 90_000, &frame), (180_000, &frame.repeat(2))]);
        let (mut source, duration) = unwrap_file(Box::new(Cursor::new(ts))).unwrap();
        assert_eq!(duration, Some(3_042));
        let mut audio = Vec::new();
        source.read_to_end(&mut audio).unwrap();
        assert_eq!(audio, frame.repeat(3));
    }
}
