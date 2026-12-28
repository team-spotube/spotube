//! Track analysis for loudness normalization and smart transitions: decodes a file once (every
//! format symphonia reads, plus Opus through `symphonia-opus`) and measures its integrated loudness
//! (EBU R128), its sample peak, where the music starts and ends (silence trimmed), and where a
//! fade-out begins.

use std::fs::File;
use std::path::Path;

use ebur128::{EbuR128, Mode};
use symphonia::core::codecs::audio::AudioDecoderOptions;
use symphonia::core::codecs::registry::CodecRegistry;
use symphonia::core::common::Tier;
use symphonia::core::errors::Error as SymphoniaError;
use symphonia::core::formats::probe::Hint;
use symphonia::core::formats::{FormatOptions, TrackType};
use symphonia::core::io::{MediaSource, MediaSourceStream};
use symphonia::core::meta::MetadataOptions;
use std::sync::LazyLock;

/// Length of one energy block, the resolution of the silence and fade detection.
const BLOCK_MS: u64 = 50;
/// A block quieter than this (mean power of the mixdown, dBFS) is silence.
const SILENCE_DB: f32 = -60.0;
/// Music must stay above [SILENCE_DB] this many blocks in a row to count (ignores a lone click).
const MIN_SOUND_BLOCKS: usize = 2;
/// Fade detection works on levels averaged over this many blocks (1 s) ...
const LEVEL_WINDOW_BLOCKS: usize = 20;
/// ... taken every this many blocks (0.5 s).
const LEVEL_HOP_BLOCKS: usize = 10;
/// A fade-out is at least this long ...
const MIN_FADE_MS: u64 = 2_000;
/// ... at most this long ...
const MAX_FADE_MS: u64 = 20_000;
/// ... and ends at least this far below the music before it.
const MIN_FADE_DEPTH_DB: f32 = 18.0;
/// Longer files (DJ mixes, audiobooks) are not analysed: it would take too long on a phone.
const MAX_ANALYSED_MS: u64 = 90 * 60 * 1_000;

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct TrackAnalysis {
    /// Decoded length.
    pub duration_ms: u64,
    /// Integrated loudness (EBU R128, LUFS); null for digital silence.
    pub integrated_lufs: Option<f64>,
    /// Highest sample peak over all channels, in dBFS; null for digital silence.
    pub sample_peak_db: Option<f64>,
    /// Where the music starts: leading silence ends here.
    pub music_start_ms: u64,
    /// Where the music ends: trailing silence starts here.
    pub music_end_ms: u64,
    /// Where the track's own fade-out starts, if it has one (it then ends at [music_end_ms]).
    pub fade_out_start_ms: Option<u64>,
}

#[derive(Debug, uniffi::Error)]
pub enum AudioAnalysisError {
    FileNotFound,
    UnsupportedFormat { reason: String },
    TooLong,
    DecodeError { reason: String },
}

impl std::fmt::Display for AudioAnalysisError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            AudioAnalysisError::FileNotFound => write!(f, "File not found"),
            AudioAnalysisError::UnsupportedFormat { reason } => write!(f, "Unsupported format: {}", reason),
            AudioAnalysisError::TooLong => write!(f, "Too long to analyse"),
            AudioAnalysisError::DecodeError { reason } => write!(f, "Decode error: {}", reason),
        }
    }
}

/// Analyses the audio file at [file_path]. Blocking and CPU-heavy (it decodes the whole file):
/// call it off the main thread.
#[uniffi::export]
pub fn analyze_audio_file(file_path: String) -> Result<TrackAnalysis, AudioAnalysisError> {
    let path = Path::new(&file_path);
    let file = File::open(path).map_err(|e| match e.kind() {
        std::io::ErrorKind::NotFound => AudioAnalysisError::FileNotFound,
        _ => AudioAnalysisError::DecodeError { reason: e.to_string() },
    })?;
    analyze_source(Box::new(file), extension_of(&file_path))
}

/// Like [analyze_audio_file], for a seekable descriptor (Android MediaStore). The caller keeps
/// ownership of [descriptor]; [display_name]'s extension helps guess the format.
#[uniffi::export]
pub fn analyze_audio_descriptor(descriptor: i32, display_name: String) -> Result<TrackAnalysis, AudioAnalysisError> {
    #[cfg(unix)]
    {
        use std::io::Seek;
        let mut file = crate::metadata::duplicate_audio_descriptor(descriptor)
            .map_err(|_| AudioAnalysisError::FileNotFound)?;
        // The duplicate shares the caller's offset.
        file.rewind().map_err(|e| AudioAnalysisError::DecodeError { reason: e.to_string() })?;
        analyze_source(Box::new(file), extension_of(&display_name))
    }
    #[cfg(not(unix))]
    {
        let _ = (descriptor, display_name);
        Err(AudioAnalysisError::UnsupportedFormat { reason: "File descriptors are not supported on this platform".into() })
    }
}

fn extension_of(name: &str) -> Option<String> {
    Path::new(name).extension().and_then(|e| e.to_str()).map(|e| e.to_ascii_lowercase())
}

/// Symphonia's codecs plus the pure-Rust Opus decoder (WebM/Ogg Opus, the default stream format).
static CODECS: LazyLock<CodecRegistry> = LazyLock::new(|| {
    let mut registry = CodecRegistry::new();
    symphonia::default::register_enabled_codecs(&mut registry);
    registry.register_audio_decoder_at_tier::<symphonia_opus::OpusDecoder>(Tier::Fallback);
    registry
});

fn analyze_source(source: Box<dyn MediaSource>, extension: Option<String>) -> Result<TrackAnalysis, AudioAnalysisError> {
    let unsupported = |e: SymphoniaError| AudioAnalysisError::UnsupportedFormat { reason: e.to_string() };
    let (source, _) = crate::mpeg_ts::unwrap_file(source)
        .map_err(|e| AudioAnalysisError::DecodeError { reason: e.to_string() })?;
    let stream = MediaSourceStream::new(source, Default::default());
    let mut hint = Hint::new();
    if let Some(ext) = extension.as_deref() {
        hint.with_extension(ext);
    }
    let format_options = FormatOptions::default();
    let mut format = symphonia::default::get_probe()
        .probe(&hint, stream, format_options, MetadataOptions::default())
        .map_err(unsupported)?;
    let track = format.default_track(TrackType::Audio)
        .ok_or_else(|| AudioAnalysisError::UnsupportedFormat { reason: "no audio track".into() })?;
    let track_id = track.id;
    let params = track.codec_params.as_ref()
        .and_then(|p| p.audio())
        .ok_or_else(|| AudioAnalysisError::UnsupportedFormat { reason: "no audio codec parameters".into() })?
        .clone();
    let mut decoder = CODECS.make_audio_decoder(&params, &AudioDecoderOptions::default()).map_err(unsupported)?;

    let mut meter: Option<Meter> = None;
    let mut samples: Vec<f32> = Vec::new();
    loop {
        let packet = match format.next_packet() {
            Ok(Some(packet)) => packet,
            Ok(None) => break,
            // A truncated download still has its decoded part measured.
            Err(SymphoniaError::IoError(e)) if e.kind() == std::io::ErrorKind::UnexpectedEof => break,
            Err(e @ SymphoniaError::Unsupported(_)) => return Err(unsupported(e)),
            Err(e) => return Err(AudioAnalysisError::DecodeError { reason: e.to_string() }),
        };
        if packet.track_id != track_id {
            continue;
        }
        let decoded = match decoder.decode(&packet) {
            Ok(decoded) => decoded,
            // A damaged packet: skip it like a player would.
            Err(SymphoniaError::DecodeError(_)) | Err(SymphoniaError::IoError(_)) => continue,
            // A codec feature the decoder lacks (AAC Main/LTP prediction) shows up only here.
            Err(e @ SymphoniaError::Unsupported(_)) => return Err(unsupported(e)),
            Err(e) => return Err(AudioAnalysisError::DecodeError { reason: e.to_string() }),
        };
        if decoded.frames() == 0 {
            continue;
        }
        let rate = decoded.spec().rate();
        let channels = decoded.spec().channels().count();
        let meter = match &mut meter {
            Some(m) if m.rate == rate && m.channels == channels => m,
            Some(_) => return Err(AudioAnalysisError::UnsupportedFormat { reason: "the stream changes format".into() }),
            None => meter.insert(Meter::new(rate, channels)?),
        };
        decoded.copy_to_vec_interleaved(&mut samples);
        meter.add(&samples)?;
        if meter.duration_ms() > MAX_ANALYSED_MS {
            return Err(AudioAnalysisError::TooLong);
        }
    }
    let meter = meter.ok_or_else(|| AudioAnalysisError::DecodeError { reason: "no audio decoded".into() })?;
    Ok(meter.finish())
}

/// Accumulates the loudness, the peak and the per-block energy envelope of the decoded audio.
struct Meter {
    rate: u32,
    channels: usize,
    loudness: EbuR128,
    peak: f32,
    frames: u64,
    block_frames: u64,
    block_power: f64,
    block_filled: u64,
    /// Mean power of each finished block, in dBFS.
    blocks_db: Vec<f32>,
}

impl Meter {
    fn new(rate: u32, channels: usize) -> Result<Self, AudioAnalysisError> {
        if rate == 0 || channels == 0 {
            return Err(AudioAnalysisError::UnsupportedFormat { reason: "no audio".into() });
        }
        let loudness = EbuR128::new(channels as u32, rate, Mode::I)
            .map_err(|e| AudioAnalysisError::UnsupportedFormat { reason: e.to_string() })?;
        Ok(Self {
            rate,
            channels,
            loudness,
            peak: 0.0,
            frames: 0,
            block_frames: (rate as u64 * BLOCK_MS / 1_000).max(1),
            block_power: 0.0,
            block_filled: 0,
            blocks_db: Vec::new(),
        })
    }

    fn add(&mut self, interleaved: &[f32]) -> Result<(), AudioAnalysisError> {
        self.loudness.add_frames_f32(interleaved)
            .map_err(|e| AudioAnalysisError::DecodeError { reason: e.to_string() })?;
        for frame in interleaved.chunks_exact(self.channels) {
            let mut power = 0.0f64;
            for &sample in frame {
                let magnitude = sample.abs();
                if magnitude > self.peak && magnitude.is_finite() {
                    self.peak = magnitude;
                }
                power += (sample as f64) * (sample as f64);
            }
            self.block_power += power / self.channels as f64;
            self.block_filled += 1;
            if self.block_filled == self.block_frames {
                self.blocks_db.push(power_db(self.block_power / self.block_frames as f64));
                self.block_power = 0.0;
                self.block_filled = 0;
            }
        }
        self.frames += (interleaved.len() / self.channels) as u64;
        Ok(())
    }

    fn duration_ms(&self) -> u64 {
        self.frames * 1_000 / self.rate as u64
    }

    fn finish(mut self) -> TrackAnalysis {
        if self.block_filled > 0 {
            self.blocks_db.push(power_db(self.block_power / self.block_filled as f64));
        }
        let duration_ms = self.duration_ms();
        let integrated = self.loudness.loudness_global().ok().filter(|l| l.is_finite());
        let peak = (self.peak > 0.0).then(|| 20.0 * (self.peak as f64).log10());
        let (start_block, end_block) = music_bounds(&self.blocks_db).unwrap_or((0, self.blocks_db.len()));
        let music_start_ms = (start_block as u64 * BLOCK_MS).min(duration_ms);
        let music_end_ms = (end_block as u64 * BLOCK_MS).min(duration_ms).max(music_start_ms);
        let fade_out_start_ms = fade_out_start(&self.blocks_db[start_block..end_block])
            .map(|block| music_start_ms + block as u64 * BLOCK_MS);
        TrackAnalysis {
            duration_ms,
            integrated_lufs: integrated,
            sample_peak_db: peak,
            music_start_ms,
            music_end_ms,
            fade_out_start_ms,
        }
    }
}

fn power_db(mean_square: f64) -> f32 {
    if mean_square <= 1e-20 { -200.0 } else { (10.0 * mean_square.log10()) as f32 }
}

/// The first block of music and the block after the last one; None when it is all silence.
fn music_bounds(blocks_db: &[f32]) -> Option<(usize, usize)> {
    let loud = |i: usize| blocks_db[i] >= SILENCE_DB;
    let run = |range: std::ops::Range<usize>| range.end <= blocks_db.len() && range.clone().all(loud);
    let start = (0..blocks_db.len()).find(|&i| run(i..i + MIN_SOUND_BLOCKS))?;
    let end = (start..blocks_db.len()).rev()
        .find(|&i| i + 1 >= MIN_SOUND_BLOCKS && run(i + 1 - MIN_SOUND_BLOCKS..i + 1))?;
    Some((start, end + 1))
}

/// Where a fade-out starts in [music] (the blocks between the music's bounds), as a block index.
///
/// The level of the music before the end (the median over the 45 s to 15 s before it) is the
/// reference; the fade starts after the last moment the music is still about that loud. It counts
/// only if it lasts [MIN_FADE_MS]..[MAX_FADE_MS], ends [MIN_FADE_DEPTH_DB] down and falls
/// gradually (a drop to a quiet outro that stays quiet is not a fade).
fn fade_out_start(music: &[f32]) -> Option<usize> {
    if music.len() < LEVEL_WINDOW_BLOCKS * 4 {
        return None;
    }
    // Levels over 1 s windows, every 0.5 s; each sample is (block where the window starts, dB).
    let levels: Vec<(usize, f32)> = (0..=music.len() - LEVEL_WINDOW_BLOCKS)
        .step_by(LEVEL_HOP_BLOCKS)
        .map(|start| {
            let window = &music[start..start + LEVEL_WINDOW_BLOCKS];
            let mean = window.iter().map(|db| 10f64.powf(*db as f64 / 10.0)).sum::<f64>() / window.len() as f64;
            (start, power_db(mean))
        })
        .collect();
    let blocks_per_s = (1_000 / BLOCK_MS) as usize;
    let end = music.len();
    let in_range = |from_s: usize, to_s: usize| -> Vec<f32> {
        levels.iter()
            .filter(|(start, _)| *start + to_s * blocks_per_s >= end && *start + from_s * blocks_per_s < end)
            .map(|(_, db)| *db)
            .collect()
    };
    let mut body = in_range(15, 45);
    if body.len() < 4 {
        // A short track: the whole of it is the reference.
        body = levels.iter().map(|(_, db)| *db).collect();
    }
    body.sort_by(|a, b| a.total_cmp(b));
    let reference = body[body.len() / 2];

    // The last window still near the reference level; the fade starts where it ends.
    let last_loud = levels.iter().rposition(|(_, db)| *db >= reference - 3.0)?;
    let fade_start = levels[last_loud].0 + LEVEL_WINDOW_BLOCKS;
    if fade_start >= end {
        return None;
    }
    let fade_ms = ((end - fade_start) as u64) * BLOCK_MS;
    if !(MIN_FADE_MS..=MAX_FADE_MS).contains(&fade_ms) {
        return None;
    }
    let tail = &levels[last_loud..];
    let final_level = tail.last()?.1;
    if reference - final_level < MIN_FADE_DEPTH_DB {
        return None;
    }
    // Mostly falling: a step may rise a little (beats), but not often.
    let steps = tail.windows(2).count().max(1);
    let falling = tail.windows(2).filter(|w| w[1].1 <= w[0].1 + 1.5).count();
    if (falling as f32) < steps as f32 * 0.8 {
        return None;
    }
    // Gradual: halfway through, a fade is still on its way down, while a drop to a quiet outro
    // is already at the bottom.
    let depth = reference - final_level;
    let middle = tail[tail.len() / 2].1;
    if middle < final_level + depth * 0.2 || middle > reference - depth * 0.2 {
        return None;
    }
    Some(fade_start)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;

    fn blocks(seconds: f32, db: f32) -> Vec<f32> {
        vec![db; (seconds * 1_000.0 / BLOCK_MS as f32) as usize]
    }

    fn ramp(seconds: f32, from: f32, to: f32) -> Vec<f32> {
        let n = (seconds * 1_000.0 / BLOCK_MS as f32) as usize;
        (0..n).map(|i| from + (to - from) * i as f32 / n as f32).collect()
    }

    #[test]
    fn trims_leading_and_trailing_silence() {
        let envelope = [blocks(2.0, -90.0), blocks(60.0, -15.0), blocks(3.0, -90.0)].concat();
        let (start, end) = music_bounds(&envelope).unwrap();
        assert_eq!(start as u64 * BLOCK_MS, 2_000);
        assert_eq!(end as u64 * BLOCK_MS, 62_000);
    }

    #[test]
    fn a_lone_click_is_not_music() {
        let mut envelope = [blocks(2.0, -90.0), blocks(30.0, -15.0)].concat();
        envelope[5] = -10.0;
        let (start, _) = music_bounds(&envelope).unwrap();
        assert_eq!(start as u64 * BLOCK_MS, 2_000);
        assert!(music_bounds(&blocks(5.0, -90.0)).is_none());
    }

    #[test]
    fn finds_a_fade_out() {
        let envelope = [blocks(120.0, -14.0), ramp(8.0, -14.0, -50.0)].concat();
        let start = fade_out_start(&envelope).expect("fade");
        let start_ms = start as u64 * BLOCK_MS;
        // Within a second of where the ramp starts (1 s windows, 0.5 s hop).
        assert!((119_000..=121_500).contains(&start_ms), "{start_ms}");
    }

    #[test]
    fn a_click_in_the_last_block_does_not_panic() {
        let mut envelope = blocks(5.0, -90.0);
        *envelope.last_mut().unwrap() = -10.0;
        assert!(music_bounds(&envelope).is_none());
        assert!(music_bounds(&[-10.0]).is_none());
    }

    #[test]
    fn the_reference_is_the_music_just_before_the_end() {
        // A long quiet verse, then a loud final chorus that fades out: the whole-track median
        // would be the quiet verse and put the fade start deep inside the ramp.
        let envelope = [blocks(100.0, -30.0), blocks(40.0, -10.0), ramp(8.0, -10.0, -50.0)].concat();
        let start = fade_out_start(&envelope).expect("fade");
        let start_ms = start as u64 * BLOCK_MS;
        assert!((139_000..=141_500).contains(&start_ms), "{start_ms}");
    }

    #[test]
    fn an_abrupt_ending_or_a_quiet_outro_is_not_a_fade() {
        assert_eq!(fade_out_start(&blocks(120.0, -14.0)), None);
        // Drops to a quiet outro and stays there.
        let outro = [blocks(120.0, -14.0), blocks(15.0, -40.0)].concat();
        assert_eq!(fade_out_start(&outro), None);
        // Too shallow to be a fade.
        let dip = [blocks(120.0, -14.0), ramp(6.0, -14.0, -22.0)].concat();
        assert_eq!(fade_out_start(&dip), None);
    }

    /// A 16-bit stereo WAV: [silence_s] of silence, a 1 kHz tone at [amplitude] for [tone_s], silence again.
    fn write_wav(path: &Path, silence_s: f32, tone_s: f32, amplitude: f32) {
        let rate = 44_100u32;
        let lead = (silence_s * rate as f32) as usize;
        let tone = (tone_s * rate as f32) as usize;
        let mut data = Vec::new();
        for i in 0..lead + tone + lead {
            let value = if i >= lead && i < lead + tone {
                (amplitude * (2.0 * std::f32::consts::PI * 1_000.0 * i as f32 / rate as f32).sin() * 32_767.0) as i16
            } else {
                0
            };
            data.extend_from_slice(&value.to_le_bytes());
            data.extend_from_slice(&value.to_le_bytes());
        }
        let mut file = File::create(path).unwrap();
        file.write_all(b"RIFF").unwrap();
        file.write_all(&(36 + data.len() as u32).to_le_bytes()).unwrap();
        file.write_all(b"WAVEfmt ").unwrap();
        file.write_all(&16u32.to_le_bytes()).unwrap();
        file.write_all(&1u16.to_le_bytes()).unwrap();
        file.write_all(&2u16.to_le_bytes()).unwrap();
        file.write_all(&rate.to_le_bytes()).unwrap();
        file.write_all(&(rate * 4).to_le_bytes()).unwrap();
        file.write_all(&4u16.to_le_bytes()).unwrap();
        file.write_all(&16u16.to_le_bytes()).unwrap();
        file.write_all(b"data").unwrap();
        file.write_all(&(data.len() as u32).to_le_bytes()).unwrap();
        file.write_all(&data).unwrap();
    }

    #[test]
    fn analyses_a_wav_file() {
        let path = std::env::temp_dir().join(format!("spotube-analysis-{}.wav", std::process::id()));
        write_wav(&path, 1.0, 10.0, 0.5);
        let analysis = analyze_audio_file(path.to_string_lossy().into_owned()).unwrap();
        std::fs::remove_file(&path).ok();
        assert!((analysis.duration_ms as i64 - 12_000).abs() <= 10, "{analysis:?}");
        assert!((analysis.music_start_ms as i64 - 1_000).abs() <= BLOCK_MS as i64, "{analysis:?}");
        assert!((analysis.music_end_ms as i64 - 11_000).abs() <= BLOCK_MS as i64, "{analysis:?}");
        // A 0.5 (-6 dBFS) sine: peak -6 dB; loudness -9 dB RMS per channel, +3 dB for two, -0.69 offset, about +0.7 K-weighting at 1 kHz.
        let peak = analysis.sample_peak_db.unwrap();
        assert!((peak + 6.02).abs() < 0.1, "{peak}");
        let lufs = analysis.integrated_lufs.unwrap();
        assert!((lufs + 6.3).abs() < 1.0, "{lufs}");
        assert_eq!(analysis.fade_out_start_ms, None);
    }

    /// Opt-in: `ANALYSIS_FILES=a.webm:b.m4a cargo test --release analyses_real_files -- --ignored --nocapture`.
    #[test]
    #[ignore]
    fn analyses_real_files() {
        let files = std::env::var("ANALYSIS_FILES").unwrap_or_default();
        for file in files.split(':').filter(|f| !f.is_empty()) {
            let started = std::time::Instant::now();
            let result = analyze_audio_file(file.to_string());
            println!("{:>6} ms  {file}\n          {result:?}", started.elapsed().as_millis());
            // Formats symphonia can't decode (HE-AAC, WMA...) are skipped by the app, not errors.
            assert!(matches!(result, Ok(_) | Err(AudioAnalysisError::UnsupportedFormat { .. })), "{file}: {result:?}");
        }
    }

    #[test]
    fn missing_and_unknown_files_fail_cleanly() {
        assert!(matches!(analyze_audio_file("/nonexistent/x.mp3".into()), Err(AudioAnalysisError::FileNotFound)));
        let path = std::env::temp_dir().join(format!("spotube-analysis-{}.bin", std::process::id()));
        std::fs::write(&path, b"definitely not audio, just some bytes that no demuxer accepts").unwrap();
        let result = analyze_audio_file(path.to_string_lossy().into_owned());
        std::fs::remove_file(&path).ok();
        assert!(matches!(result, Err(AudioAnalysisError::UnsupportedFormat { .. })), "{result:?}");
    }
}
