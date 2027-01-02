//! Desktop audio engine (Rust): one cpal output stream mixing the main track and an optional
//! crossfade tail, with per-track decoding/resampling on worker threads.
//!
//! Exposed to Kotlin through UniFFI (`RustAudioEngine`). All audio buffers stay in Rust; Kotlin
//! only sends coarse commands and polls a snapshot.

use crate::audio_engine::output;
use crate::audio_engine::source;

use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, Ordering};
use std::sync::{Arc, LazyLock};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

use crossbeam_channel::{bounded, select, unbounded, Receiver, RecvTimeoutError, Sender, TryRecvError};
use parking_lot::Mutex;
use symphonia::core::codecs::audio::AudioDecoderOptions;
use symphonia::core::codecs::registry::CodecRegistry;
use symphonia::core::common::Tier;
use symphonia::core::errors::{Error as SymphoniaError, SeekErrorKind};
use symphonia::core::formats::probe::Hint;
use symphonia::core::formats::{FormatOptions, SeekMode, SeekTo, TrackType};
use symphonia::core::io::MediaSourceStream;
use symphonia::core::meta::MetadataOptions;
use symphonia::core::units::Time;

use crate::audio_engine::dsp::{Equalizer, Resampler};
use crate::audio_engine::output::OutputDeviceInfo;
use crate::audio_engine::source::OpenedSource;

const DEFAULT_OUTPUT_RATE: u32 = 48_000;
const DECODE_CHUNK_SAMPLES: usize = 2048 * 2;
const GAIN_SMOOTHING_SECONDS: f32 = 0.005;
const MIN_SPEED: f32 = 0.25;
const MAX_SPEED: f32 = 4.0;

#[derive(Debug, uniffi::Error, thiserror::Error)]
pub enum AudioEngineError {
    #[error("{reason}")]
    Failure { reason: String },
}

#[derive(uniffi::Record, Clone, Debug)]
pub struct AudioEngineSnapshot {
    pub playing: bool,
    pub paused: bool,
    pub buffering: bool,
    pub completed: bool,
    pub position_ms: i64,
    pub duration_ms: i64,
    pub error: Option<String>,
    pub output_disconnect_count: u64,
}

#[derive(uniffi::Record, Clone, Debug)]
pub struct AudioOutputDevice {
    pub id: String,
    pub name: String,
    pub kind: String,
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Intent {
    Idle,
    Playing,
    Paused,
}

/// Cancellation token for a decoder thread: an atomic flag plus a wake-up channel so a
/// decoder blocked on a full chunk queue wakes immediately instead of polling.
pub(crate) struct CancelToken {
    cancelled: AtomicBool,
    tx: Sender<()>,
    rx: Receiver<()>,
}

impl CancelToken {
    pub(crate) fn new() -> Arc<Self> {
        let (tx, rx) = unbounded();
        Arc::new(Self {
            cancelled: AtomicBool::new(false),
            tx,
            rx,
        })
    }

    pub(crate) fn cancel(&self) {
        self.cancelled.store(true, Ordering::SeqCst);
        let _ = self.tx.try_send(());
    }

    pub(crate) fn is_cancelled(&self) -> bool {
        self.cancelled.load(Ordering::Relaxed)
    }
}

/// Raw decoded stereo frames at the source sample rate. Speed/resampling is applied at render
/// time so speed or output-rate changes take effect immediately and don't desync position.
struct AudioChunk {
    samples: Vec<f32>,
    sample_rate: u32,
}

struct EngineStatus {
    intent: Intent,
    main_error: Option<String>,
    tail_error: Option<String>,
}

#[derive(Clone)]
struct SourceSpec {
    url: String,
    protocol: String,
}

struct Deck {
    rx: Option<Receiver<AudioChunk>>,
    /// Resampled output frames for the current render rate/speed.
    buf: Vec<f32>,
    pos: usize,
    /// Output sample rate `buf` was resampled for.
    buf_rate: u32,
    /// Speed `buf` was resampled at (so buffered frames advance position accurately).
    buf_speed: f32,
    resampler: Resampler,
    position_ms: f64,
    duration_ms: u64,
    buffering: bool,
    exhausted: bool,
    /// True only when the decoder reached the natural end of the stream (not after clear/stop).
    completed: bool,
}

impl Deck {
    fn empty() -> Self {
        Self {
            rx: None,
            buf: Vec::new(),
            pos: 0,
            buf_rate: 0,
            buf_speed: 1.0,
            resampler: Resampler::new(DEFAULT_OUTPUT_RATE, DEFAULT_OUTPUT_RATE),
            position_ms: 0.0,
            duration_ms: 0,
            buffering: false,
            exhausted: true,
            completed: false,
        }
    }

    fn reset(&mut self, rx: Receiver<AudioChunk>, start_ms: f64) {
        self.rx = Some(rx);
        self.buf.clear();
        self.pos = 0;
        self.buf_rate = 0;
        self.buf_speed = 1.0;
        self.resampler.reset();
        self.position_ms = start_ms.max(0.0);
        self.duration_ms = 0;
        self.buffering = true;
        self.exhausted = false;
        self.completed = false;
    }

    fn clear(&mut self) {
        self.rx = None;
        self.buf.clear();
        self.pos = 0;
        self.buf_rate = 0;
        self.resampler.reset();
        self.buffering = false;
        self.exhausted = true;
        self.completed = false;
    }

    /// Returns the next output frame and the playback speed that frame was resampled at.
    fn try_frame(&mut self, speed: f32, output_rate: u32) -> Option<((f32, f32), f32)> {
        loop {
            if self.buf_rate != 0 && self.buf_rate != output_rate {
                // Output device/rate changed while output frames were buffered: drop that short
                // stale-rate chunk and resample subsequent raw source chunks at the new rate.
                self.buf.clear();
                self.pos = 0;
                self.buf_rate = 0;
                self.resampler.reset();
            }
            if self.pos + 1 < self.buf.len() {
                let l = self.buf[self.pos];
                let r = self.buf[self.pos + 1];
                self.pos += 2;
                return Some(((l, r), self.buf_speed));
            }
            self.buf.clear();
            self.pos = 0;
            let Some(rx) = self.rx.as_ref() else {
                return None;
            };
            match rx.try_recv() {
                Ok(chunk) => {
                    if chunk.samples.len() < 2 {
                        continue;
                    }
                    self.buf_rate = output_rate;
                    self.buf_speed = speed;
                    self.resampler.set_rates(chunk.sample_rate, output_rate);
                    self.resampler
                        .process(&chunk.samples, speed, output_rate, &mut self.buf);
                }
                Err(TryRecvError::Empty) => return None,
                Err(TryRecvError::Disconnected) => {
                    self.rx = None;
                    self.exhausted = true;
                    self.completed = true;
                    return None;
                }
            }
        }
    }
}

struct MixerState {
    main: Deck,
    tail: Deck,
    eq: Equalizer,
    sample_rate: u32,
    smooth_main: f32,
    smooth_tail: f32,
}

impl MixerState {
    fn new() -> Self {
        Self {
            main: Deck::empty(),
            tail: Deck::empty(),
            eq: Equalizer::new(DEFAULT_OUTPUT_RATE),
            sample_rate: DEFAULT_OUTPUT_RATE,
            smooth_main: 0.0,
            smooth_tail: 0.0,
        }
    }
}

pub(crate) struct Shared {
    mixer: Mutex<MixerState>,
    status: Mutex<EngineStatus>,
    playing: AtomicBool,
    tail_playing: AtomicBool,
    user_volume: AtomicU32,
    main_fade_gain: AtomicU32,
    main_track_gain: AtomicU32,
    tail_gain: AtomicU32,
    tail_track_gain: AtomicU32,
    main_speed: AtomicU32,
    tail_speed: AtomicU32,
    output_rate: AtomicU32,
    /// Incremented under the mixer lock for each new deck; stale decoder threads can't write
    /// their duration/error over a newer track.
    main_generation: AtomicU64,
    tail_generation: AtomicU64,
    current_output: Mutex<Option<String>>,
    next_stream_id: AtomicU64,
    failed_stream_id: AtomicU64,
    output_disconnect_count: AtomicU64,
    /// From the stream's error callback, which may run on the audio thread, to the output thread,
    /// which logs them.
    stream_errors_tx: Sender<cpal::Error>,
    stream_errors_rx: Receiver<cpal::Error>,
}

fn store_f32(atomic: &AtomicU32, value: f32) {
    atomic.store(value.to_bits(), Ordering::Relaxed);
}

fn load_f32(atomic: &AtomicU32) -> f32 {
    f32::from_bits(atomic.load(Ordering::Relaxed))
}

impl Shared {
    fn new() -> Self {
        let (stream_errors_tx, stream_errors_rx) = bounded(8);
        Self {
            mixer: Mutex::new(MixerState::new()),
            status: Mutex::new(EngineStatus {
                intent: Intent::Idle,
                main_error: None,
                tail_error: None,
            }),
            playing: AtomicBool::new(false),
            tail_playing: AtomicBool::new(false),
            user_volume: AtomicU32::new(1.0f32.to_bits()),
            main_fade_gain: AtomicU32::new(1.0f32.to_bits()),
            main_track_gain: AtomicU32::new(1.0f32.to_bits()),
            tail_gain: AtomicU32::new(0.0f32.to_bits()),
            tail_track_gain: AtomicU32::new(1.0f32.to_bits()),
            main_speed: AtomicU32::new(1.0f32.to_bits()),
            tail_speed: AtomicU32::new(1.0f32.to_bits()),
            output_rate: AtomicU32::new(DEFAULT_OUTPUT_RATE),
            main_generation: AtomicU64::new(0),
            tail_generation: AtomicU64::new(0),
            current_output: Mutex::new(None),
            next_stream_id: AtomicU64::new(1),
            failed_stream_id: AtomicU64::new(0),
            output_disconnect_count: AtomicU64::new(0),
            stream_errors_tx,
            stream_errors_rx,
        }
    }

    pub(crate) fn set_output_sample_rate(&self, rate: u32) {
        let rate = rate.max(1);
        self.output_rate.store(rate, Ordering::Relaxed);
        let mut mixer = self.mixer.lock();
        mixer.sample_rate = rate;
        mixer.eq.set_sample_rate(rate);
    }

    fn output_sample_rate(&self) -> u32 {
        self.output_rate.load(Ordering::Relaxed).max(1)
    }

    pub(crate) fn alloc_stream_id(&self) -> u64 {
        self.next_stream_id.fetch_add(1, Ordering::SeqCst)
    }

    /// Called on the audio thread by some backends: neither locks nor allocates.
    pub(crate) fn report_stream_error(&self, stream_id: u64, error: cpal::Error) {
        let _ = self.stream_errors_tx.try_send(error);
        if self.failed_stream_id.swap(stream_id, Ordering::AcqRel) != stream_id {
            self.output_disconnect_count.fetch_add(1, Ordering::Relaxed);
        }
    }

    pub(crate) fn has_stream_failed(&self, stream_id: u64) -> bool {
        self.failed_stream_id.load(Ordering::Acquire) == stream_id
    }

    fn log_stream_errors(&self) {
        for error in self.stream_errors_rx.try_iter() {
            engine_log!(Warn, "output stream error: {error}");
        }
    }

    fn set_current_output(&self, id: Option<String>) {
        *self.current_output.lock() = id;
    }

    fn set_intent(&self, intent: Intent) {
        self.status.lock().intent = intent;
        self.playing
            .store(intent == Intent::Playing, Ordering::Release);
    }

    fn deck_generation(&self, is_tail: bool) -> &AtomicU64 {
        if is_tail {
            &self.tail_generation
        } else {
            &self.main_generation
        }
    }

    fn set_duration(&self, is_tail: bool, generation: u64, duration_ms: u64) {
        if duration_ms == 0 {
            return;
        }
        let mut mixer = self.mixer.lock();
        // Generations are bumped under this same lock, so this closes the race with a new load.
        if self.deck_generation(is_tail).load(Ordering::SeqCst) != generation {
            return;
        }
        if is_tail {
            mixer.tail.duration_ms = duration_ms;
        } else {
            mixer.main.duration_ms = duration_ms;
        }
    }

    fn set_error(&self, is_tail: bool, generation: u64, message: String) {
        {
            let mut status = self.status.lock();
            // Checked under the status lock: callers bump the generation before clearing the stored
            // error, so this closes the race with a decoder that was winding down across a new load.
            if self.deck_generation(is_tail).load(Ordering::SeqCst) != generation {
                return;
            }
            if is_tail {
                status.tail_error = Some(message);
            } else {
                status.main_error = Some(message);
            }
        }
        // A fatal decoder error must silence buffered audio immediately: clear the deck under the
        // mixer lock (keeping position_ms so a retry resumes from the failed position).
        let mut mixer = self.mixer.lock();
        if self.deck_generation(is_tail).load(Ordering::SeqCst) == generation {
            if is_tail {
                mixer.tail.clear();
                self.tail_playing.store(false, Ordering::Release);
            } else {
                mixer.main.clear();
            }
        }
    }

    /// Called from the audio callback. Renders [frames] stereo frames to interleaved [out].
    /// Locking the mixer for a short render keeps audio continuous; previous `try_lock` dropped
    /// whole blocks to silence whenever a UI path was briefly inside the mixer.
    pub(crate) fn render_stereo(&self, out: &mut [f32], frames: usize) {
        let out_len = frames * 2;
        if !self.playing.load(Ordering::Acquire) {
            out[..out_len].fill(0.0);
            let mut mixer = self.mixer.lock();
            mixer.smooth_main = 0.0;
            mixer.smooth_tail = 0.0;
            return;
        }
        let mut mixer = self.mixer.lock();
        let rate_u32 = mixer.sample_rate.max(1);
        let rate = rate_u32 as f32;
        let speed_main = load_f32(&self.main_speed);
        let speed_tail = load_f32(&self.tail_speed);
        let target_main = load_f32(&self.user_volume)
            * load_f32(&self.main_fade_gain)
            * load_f32(&self.main_track_gain);
        let target_tail = load_f32(&self.user_volume)
            * load_f32(&self.tail_gain)
            * load_f32(&self.tail_track_gain);
        let tail_active = self.tail_playing.load(Ordering::Acquire);
        let alpha = 1.0 - (-1.0 / (GAIN_SMOOTHING_SECONDS * rate)).exp();

        let mut main_advance = 0.0f64;
        let mut tail_advance = 0.0f64;
        let mut main_heard = false;
        let mut tail_heard = false;
        let mut index = 0usize;
        for _ in 0..frames {
            mixer.smooth_main += (target_main - mixer.smooth_main) * alpha;
            if tail_active {
                mixer.smooth_tail += (target_tail - mixer.smooth_tail) * alpha;
            } else {
                mixer.smooth_tail = 0.0;
            }

            let main_frame = mixer.main.try_frame(speed_main, rate_u32);
            let tail_frame = if tail_active {
                mixer.tail.try_frame(speed_tail, rate_u32)
            } else {
                None
            };
            let (ml, mr) = if let Some(((l, r), speed)) = main_frame {
                main_heard = true;
                main_advance += speed as f64;
                (l, r)
            } else {
                (0.0, 0.0)
            };
            let (tl, tr) = if let Some(((l, r), speed)) = tail_frame {
                tail_heard = true;
                tail_advance += speed as f64;
                (l, r)
            } else {
                (0.0, 0.0)
            };
            let left = ml * mixer.smooth_main + tl * mixer.smooth_tail;
            let right = mr * mixer.smooth_main + tr * mixer.smooth_tail;
            let (left, right) = mixer.eq.process(left, right);
            out[index] = left;
            out[index + 1] = right;
            index += 2;
        }

        mixer.main.position_ms += main_advance * 1000.0 / rate as f64;
        mixer.tail.position_ms += tail_advance * 1000.0 / rate as f64;

        if mixer.main.exhausted {
            mixer.main.buffering = false;
        } else if main_heard {
            mixer.main.buffering = false;
        } else {
            mixer.main.buffering = true;
        }
        if tail_active {
            if mixer.tail.exhausted {
                mixer.tail.buffering = false;
                self.tail_playing.store(false, Ordering::Release);
            } else if tail_heard {
                mixer.tail.buffering = false;
            } else {
                // The tail is "playing" but hasn't decoded/produced a frame yet.
                mixer.tail.buffering = true;
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Decoding
// ---------------------------------------------------------------------------------------------

static CODECS: LazyLock<CodecRegistry> = LazyLock::new(|| {
    let mut registry = CodecRegistry::new();
    symphonia::default::register_enabled_codecs(&mut registry);
    registry.register_audio_decoder_at_tier::<symphonia_opus::OpusDecoder>(Tier::Fallback);
    // Pure-Rust AAC-LC / HE-AAC / HE-AAC v2 decoder (symphonia's own AAC lacks SBR).
    registry.register_audio_decoder_at_tier::<aac_decoder_symphonia::AacDecoder>(Tier::Preferred);
    registry
});

fn extension_hint(url: &str) -> Option<String> {
    let path = url.split(['?', '#']).next().unwrap_or(url);
    let name = path.rsplit('/').next()?;
    let (_, ext) = name.rsplit_once('.')?;
    if ext.len() <= 5 && ext.chars().all(|c| c.is_ascii_alphanumeric()) {
        Some(ext.to_ascii_lowercase())
    } else {
        None
    }
}

/// How far past the requested time a seek may land (packets last 20-120 ms).
const SEEK_TOLERANCE_MS: u64 = 120;

/// Starts a decoder thread. Returns whether the thread was spawned.
fn spawn_decoder(
    shared: Arc<Shared>,
    url: String,
    protocol: String,
    start_ms: u64,
    is_tail: bool,
    generation: u64,
    tx: Sender<AudioChunk>,
    cancel: Arc<CancelToken>,
) -> bool {
    let name = if is_tail { "audio-tail-decode" } else { "audio-main-decode" };
    let thread_shared = Arc::clone(&shared);
    let spawn_result = thread::Builder::new().name(name.to_string()).spawn(move || {
        if let Err(message) = run_decoder(
            &thread_shared,
            &url,
            &protocol,
            start_ms,
            is_tail,
            generation,
            &tx,
            &cancel,
        ) {
            if !cancel.is_cancelled() {
                engine_log!(Error, "playback error ({}): {message}", if is_tail { "tail" } else { "main" });
                thread_shared.set_error(is_tail, generation, message);
                if is_tail {
                    thread_shared.tail_playing.store(false, Ordering::Release);
                }
            }
        }
    });
    match spawn_result {
        Ok(_) => true,
        Err(e) => {
            // Could not create the worker thread: surface it like a decode error (the dropped tx
            // alone would look like a normal track completion).
            engine_log!(Error, "cannot spawn decoder thread: {e}");
            shared.set_error(is_tail, generation, format!("Cannot start decoder thread: {e}"));
            if is_tail {
                shared.tail_playing.store(false, Ordering::Release);
            }
            false
        }
    }
}

fn run_decoder(
    shared: &Arc<Shared>,
    url: &str,
    protocol: &str,
    start_ms: u64,
    is_tail: bool,
    generation: u64,
    tx: &Sender<AudioChunk>,
    cancel: &Arc<CancelToken>,
) -> Result<(), String> {
    let opened = source::open_source(url, protocol, start_ms, cancel)?;
    if cancel.is_cancelled() {
        return Ok(());
    }
    if let Some(duration) = opened.duration_ms {
        shared.set_duration(is_tail, generation, duration);
    }
    let OpenedSource {
        source,
        skip_ms,
        duration_ms,
        start_handled,
    } = opened;

    let stream = MediaSourceStream::new(source, Default::default());
    let mut hint = Hint::new();
    if let Some(ext) = extension_hint(url) {
        hint.with_extension(&ext);
    }
    let probe = symphonia::default::get_probe().probe(
        &hint,
        stream,
        FormatOptions::default(),
        MetadataOptions::default(),
    );
    let mut format = probe.map_err(|e| match e {
        SymphoniaError::Unsupported(msg) => format!("Unsupported stream: {msg}"),
        other => format!("Cannot open stream: {other}"),
    })?;
    if cancel.is_cancelled() {
        return Ok(());
    }

    let (track_id, params, time_base, track_duration_ms, track_frames) = {
        let track = format
            .default_track(TrackType::Audio)
            .ok_or_else(|| "The stream has no audio track".to_string())?;
        let params = track
            .codec_params
            .as_ref()
            .and_then(|p| p.audio())
            .ok_or_else(|| "No audio codec parameters".to_string())?
            .clone();
        let time_base = track.time_base;
        let track_duration_ms = match (track.duration, time_base) {
            (Some(dur), Some(tb)) => tb.calc_duration(dur).map(|t| t.as_millis() as u64),
            _ => None,
        };
        (
            track.id,
            params,
            time_base,
            track_duration_ms,
            track.num_frames,
        )
    };
    if cancel.is_cancelled() {
        return Ok(());
    }
    if duration_ms.is_none() {
        if let Some(ms) = track_duration_ms {
            shared.set_duration(is_tail, generation, ms);
        } else if let (Some(frames), Some(rate)) = (track_frames, params.sample_rate) {
            if rate > 0 {
                shared.set_duration(is_tail, generation, frames.saturating_mul(1000) / rate as u64);
            }
        } else if let Some(ms) = {
            // WebM only states the duration of the whole file.
            let info = format.media_info();
            info.time_base.zip(info.duration).and_then(|(tb, dur)| tb.calc_duration(dur))
        } {
            shared.set_duration(is_tail, generation, ms.as_millis() as u64);
        }
    }

    let mut decoder = CODECS
        .make_audio_decoder(&params, &AudioDecoderOptions::default())
        .map_err(|e| format!("Unsupported audio codec: {e}"))?;

    // Seek to the requested start, or decode-and-discard when the source can't seek.
    let mut skip_ms = skip_ms;
    if start_ms > 0 && !start_handled {
        // A demuxer may land after the target, or find nothing there: symphonia skips to the next
        // cluster in WebM files whose cues carry a relative position (ffmpeg's do). Audio before the
        // landing point would be lost, so aim earlier until it lands at or before the target, and
        // discard the rest.
        let mut aim_ms = start_ms;
        let mut step_ms = 2_000;
        let landed_ms = loop {
            let target = SeekTo::Time {
                time: Time::from_millis(aim_ms as i64),
                track_id: Some(track_id),
            };
            let landed = match format.seek(SeekMode::Accurate, target) {
                Ok(seeked) => time_base
                    .and_then(|tb| tb.calc_time(seeked.actual_ts))
                    .map(|t| t.as_millis().max(0) as u64)
                    .unwrap_or(aim_ms),
                Err(SymphoniaError::SeekError(SeekErrorKind::OutOfRange)) => u64::MAX,
                // Non-seekable stream: decode from the beginning and drop what precedes start_ms.
                Err(_) => break 0,
            };
            // Landing on the packet right after the target is as close as it gets.
            if landed <= start_ms.saturating_add(SEEK_TOLERANCE_MS) || aim_ms == 0 {
                break landed;
            }
            if cancel.is_cancelled() {
                return Ok(());
            }
            // The demuxer keeps the packet it stopped at, and would answer the next seek with it.
            let _ = format.next_packet();
            aim_ms = aim_ms.saturating_sub(step_ms);
            step_ms *= 2;
        };
        if landed_ms == u64::MAX {
            return Ok(());
        }
        skip_ms += start_ms.saturating_sub(landed_ms);
    }

    // Track the discard in nanoseconds rather than whole milliseconds: truncating each packet's
    // duration would drift on long seeks and can loop forever on sub-millisecond frames.
    let mut skip_ns_remaining: u128 = skip_ms as u128 * 1_000_000;
    // Raw stereo source frames batched for the render thread; the render thread applies
    // speed/resampling so speed and output-rate edits take effect immediately.
    let mut pending: Vec<f32> = Vec::new();
    let mut pending_rate: u32 = 0;
    let mut stereo: Vec<f32> = Vec::new();
    let mut interleaved: Vec<f32> = Vec::new();

    loop {
        if cancel.is_cancelled() {
            return Ok(());
        }
        let packet = match format.next_packet() {
            Ok(Some(packet)) => packet,
            Ok(None) => break,
            Err(SymphoniaError::IoError(e)) if e.kind() == std::io::ErrorKind::UnexpectedEof => break,
            Err(SymphoniaError::ResetRequired) => {
                return Err("Stream format changed unexpectedly".into());
            }
            Err(e) => return Err(format!("Stream read failed: {e}")),
        };
        if packet.track_id != track_id {
            continue;
        }
        let decoded = match decoder.decode(&packet) {
            Ok(decoded) => decoded,
            Err(SymphoniaError::DecodeError(_)) | Err(SymphoniaError::IoError(_)) => continue,
            Err(e) => return Err(format!("Decode failed: {e}")),
        };
        if decoded.frames() == 0 {
            continue;
        }
        let spec = decoded.spec();
        let rate = spec.rate().max(1);
        let channels = spec.channels().count();
        if channels == 0 {
            continue;
        }
        interleaved.clear();
        decoded.copy_to_vec_interleaved(&mut interleaved);
        let frames = interleaved.len() / channels;
        if frames == 0 {
            continue;
        }
        stereo.clear();
        stereo.reserve(frames * 2);
        let clean = |sample: f32| if sample.is_finite() { sample } else { 0.0 };
        match channels {
            1 => {
                for &sample in &interleaved[..frames] {
                    let sample = clean(sample);
                    stereo.push(sample);
                    stereo.push(sample);
                }
            }
            2 => {
                for &sample in &interleaved[..frames * 2] {
                    stereo.push(clean(sample));
                }
            }
            c => {
                for i in 0..frames {
                    stereo.push(clean(interleaved[i * c]));
                    stereo.push(clean(interleaved[i * c + 1]));
                }
            }
        }
        if skip_ns_remaining > 0 {
            let rate_u128 = rate as u128;
            let skip_frames =
                ((skip_ns_remaining * rate_u128 + 999_999_999) / 1_000_000_000) as usize;
            if skip_frames >= frames {
                let chunk_ns = (frames as u128 * 1_000_000_000 / rate_u128).max(1);
                skip_ns_remaining = skip_ns_remaining.saturating_sub(chunk_ns);
                continue;
            }
            let drop_samples = skip_frames * 2;
            stereo.drain(..drop_samples);
            skip_ns_remaining = 0;
        }

        if pending_rate != 0 && pending_rate != rate && !pending.is_empty() {
            let chunk = std::mem::take(&mut pending);
            if !send_chunk_wait(tx, AudioChunk { samples: chunk, sample_rate: pending_rate }, cancel) {
                return Ok(());
            }
        }
        pending_rate = rate;
        pending.extend_from_slice(&stereo);
        if pending.len() >= DECODE_CHUNK_SAMPLES {
            let chunk = std::mem::take(&mut pending);
            if !send_chunk_wait(tx, AudioChunk { samples: chunk, sample_rate: pending_rate }, cancel) {
                return Ok(());
            }
        }
    }

    if !pending.is_empty() {
        let _ = send_chunk_wait(tx, AudioChunk { samples: pending, sample_rate: pending_rate }, cancel);
    }
    Ok(())
}

/// Sends a decoded chunk, sleeping without polling while the audio callback is paused or the
/// queue is full, and waking immediately on cancellation.
fn send_chunk_wait(tx: &Sender<AudioChunk>, chunk: AudioChunk, cancel: &Arc<CancelToken>) -> bool {
    if cancel.is_cancelled() {
        return false;
    }
    select! {
        recv(cancel.rx) -> _ => false,
        send(tx, chunk) -> result => result.is_ok(),
    }
}

// ---------------------------------------------------------------------------------------------
// Output manager
// ---------------------------------------------------------------------------------------------

enum OutputCmd {
    Select {
        device_id: Option<String>,
        reply: Sender<Result<u32, String>>,
    },
    List {
        reply: Sender<Vec<OutputDeviceInfo>>,
    },
    Shutdown,
}

/// For the log. Device ids can hold people's names and network addresses.
fn output_label(id: Option<&str>) -> &'static str {
    id.map_or("default", |id| output::output_kind(id, ""))
}

/// Opens and starts the stream for [device_id]. Keeps the previous stream until the new one is
/// built; if a build fails on an exclusive device (or same-device reselect), releases the old
/// stream and retries. Once a new stream is ready the old one is dropped before play so both
/// never render simultaneously. Falls back to the default device if the requested one fails to
/// start, and reports success when fallback playback actually started.
fn switch_output(
    host: &cpal::Host,
    shared: &Arc<Shared>,
    device_id: Option<String>,
    stream: &mut Option<output::OutputStream>,
    current_id: &mut Option<String>,
    current_stream_id: &mut u64,
) -> Result<u32, String> {
    let requested = device_id.clone();
    let mut built_result = output::build_output_stream(host, requested.as_deref(), shared);
    if built_result.is_err() && stream.is_some() {
        // Exclusive backends (e.g. ALSA hw:) or same-device reselect cannot open a second stream
        // while the old one is alive; release it and retry once.
        drop(stream.take());
        *current_id = None;
        shared.set_current_output(None);
        built_result = output::build_output_stream(host, requested.as_deref(), shared);
    }

    let built = match built_result {
        Ok(built) => built,
        Err(requested_err) => {
            // Requested device could not even be built: release anything left and try default.
            drop(stream.take());
            match output::build_output_stream(host, None, shared) {
                Ok(fallback) => {
                    let sample_rate = fallback.sample_rate;
                    *current_stream_id = fallback.stream_id;
                    shared.set_output_sample_rate(sample_rate);
                    match fallback.stream.play() {
                        Ok(()) => {
                            *current_id = fallback.device_id.clone();
                            shared.set_current_output(current_id.clone());
                            *stream = Some(fallback.stream);
                            engine_log!(Warn,
                                "requested output failed ({requested_err}); using default {} ({} Hz)",
                                output_label(current_id.as_deref()),
                                sample_rate
                            );
                            return Ok(sample_rate);
                        }
                        Err(start_err) => {
                            engine_log!(Warn, "Cannot start fallback audio stream: {start_err}");
                        }
                    }
                }
                Err(fallback_err) => {
                    engine_log!(Warn, "no fallback output available: {fallback_err}");
                }
            }
            *current_id = None;
            shared.set_current_output(None);
            *stream = None;
            return Err(requested_err);
        }
    };

    // The new stream is built; stop the old one before starting the new one so we never mix into
    // two devices at once.
    drop(stream.take());
    let sample_rate = built.sample_rate;
    let new_stream_id = built.stream_id;
    shared.set_output_sample_rate(sample_rate);
    if let Err(err) = built.stream.play() {
        // Starting the requested stream failed: release it before trying the fallback so
        // exclusive devices are available.
        drop(built.stream);
        if let Ok(fallback) = output::build_output_stream(host, None, shared) {
            let fallback_rate = fallback.sample_rate;
            *current_stream_id = fallback.stream_id;
            shared.set_output_sample_rate(fallback_rate);
            if fallback.stream.play().is_ok() {
                *current_id = fallback.device_id.clone();
                shared.set_current_output(current_id.clone());
                *stream = Some(fallback.stream);
                engine_log!(Warn,
                    "cannot start requested output ({err}); using default {} ({} Hz)",
                    output_label(current_id.as_deref()),
                    fallback_rate
                );
                return Ok(fallback_rate);
            }
        }
        *current_id = None;
        shared.set_current_output(None);
        *stream = None;
        return Err(format!("Cannot start audio stream: {err}"));
    }
    *current_stream_id = new_stream_id;
    *current_id = built.device_id.clone();
    engine_log!(Info,
        "output stream ready: {} ({} Hz)",
        output_label(current_id.as_deref()),
        sample_rate
    );
    shared.set_current_output(current_id.clone());
    *stream = Some(built.stream);
    Ok(sample_rate)
}

fn output_thread_main(
    shared: Arc<Shared>,
    rx: Receiver<OutputCmd>,
    ready_tx: Sender<Option<String>>,
    done_tx: Sender<()>,
) {
    // One host for the thread's lifetime: creating one per call spawns a fresh PulseAudio
    // client/reactor (and thread) on Linux.
    let host = cpal::default_host();
    let mut stream: Option<output::OutputStream> = None;
    let mut current_id: Option<String> = None;
    let mut current_stream_id: u64 = 0;
    let mut follow_default = true;

    match output::build_output_stream(&host, None, &shared) {
        Ok(built) => {
            let sample_rate = built.sample_rate;
            shared.set_output_sample_rate(sample_rate);
            match built.stream.play() {
                Ok(()) => {
                    current_id = built.device_id.clone();
                    current_stream_id = built.stream_id;
                    engine_log!(Info,
                        "output stream ready: {} ({} Hz)",
                        output_label(current_id.as_deref()),
                        sample_rate
                    );
                    shared.set_current_output(current_id.clone());
                    stream = Some(built.stream);
                }
                Err(err) => {
                    engine_log!(Warn, "cannot start output stream ({err}); using silent clock");
                    shared.set_current_output(None);
                }
            }
        }
        Err(err) => {
            engine_log!(Warn, "no audio output available ({err}); using silent clock");
            shared.set_output_sample_rate(DEFAULT_OUTPUT_RATE);
            shared.set_current_output(None);
        }
    }
    let _ = ready_tx.send(current_id.clone());

    // Silent-clock scratch: rendered in <=480-frame chunks so high sample rates still advance
    // exactly rate/100 frames per 10 ms tick.
    let mut null_scratch = vec![0.0f32; 480 * 2];
    let mut last_reconnect = Instant::now() - Duration::from_secs(10);
    loop {
        shared.log_stream_errors();
        if stream.is_some() {
            match rx.recv_timeout(Duration::from_millis(100)) {
                Ok(OutputCmd::Select { device_id, reply }) => {
                    let was_following = follow_default;
                    follow_default = device_id.is_none();
                    let result = if was_following && follow_default {
                        // Already on an unpinned system-default stream; keep it running.
                        Ok(shared.output_sample_rate())
                    } else {
                        switch_output(
                            &host,
                            &shared,
                            device_id,
                            &mut stream,
                            &mut current_id,
                            &mut current_stream_id,
                        )
                    };
                    let _ = reply.send(result);
                }
                Ok(OutputCmd::List { reply }) => {
                    // Audio itself follows the OS default natively on all desktop backends
                    // (PulseAudio/PipeWire unpinned stream, WASAPI, CoreAudio); just keep the
                    // reported current device id in sync for the UI icon and per-output EQ.
                    if follow_default
                        && let Some(default_id) = output::default_output_device_id(&host)
                        && current_id.as_deref() != Some(default_id.as_str())
                    {
                        current_id = Some(default_id);
                        shared.set_current_output(current_id.clone());
                    }
                    let _ = reply.send(output::list_output_devices(&host));
                }
                Ok(OutputCmd::Shutdown) | Err(RecvTimeoutError::Disconnected) => break,
                Err(RecvTimeoutError::Timeout) => {
                    if shared.has_stream_failed(current_stream_id) {
                        engine_log!(Warn, "output stream error; dropping stream");
                        drop(stream.take());
                        current_id = None;
                        current_stream_id = 0;
                        shared.set_current_output(None);
                        last_reconnect = Instant::now() - Duration::from_secs(10);
                    }
                }
            }
        } else {
            match rx.recv_timeout(Duration::from_millis(10)) {
                Ok(OutputCmd::Select { device_id, reply }) => {
                    follow_default = device_id.is_none();
                    let result = switch_output(
                        &host,
                        &shared,
                        device_id,
                        &mut stream,
                        &mut current_id,
                        &mut current_stream_id,
                    );
                    let _ = reply.send(result);
                }
                Ok(OutputCmd::List { reply }) => {
                    let _ = reply.send(output::list_output_devices(&host));
                }
                Ok(OutputCmd::Shutdown) | Err(RecvTimeoutError::Disconnected) => break,
                Err(RecvTimeoutError::Timeout) => {
                    let rate = shared.output_sample_rate() as usize;
                    let mut remaining = (rate / 100).max(64);
                    while remaining > 0 {
                        let n = remaining.min(480);
                        let slice = &mut null_scratch[..n * 2];
                        shared.render_stereo(slice, n);
                        remaining -= n;
                    }
                    // Periodically retry the default device after unplug/restart or a failed
                    // initial open, so playback recovers without a manual action.
                    if last_reconnect.elapsed() >= Duration::from_secs(2) {
                        last_reconnect = Instant::now();
                        if let Ok(built) = output::build_output_stream(&host, None, &shared) {
                            let sample_rate = built.sample_rate;
                            shared.set_output_sample_rate(sample_rate);
                            if built.stream.play().is_ok() {
                                current_id = built.device_id.clone();
                                current_stream_id = built.stream_id;
                                shared.set_current_output(current_id.clone());
                                engine_log!(Info,
                                    "output stream recovered: {} ({} Hz)",
                                    output_label(current_id.as_deref()),
                                    sample_rate
                                );
                                stream = Some(built.stream);
                            }
                        }
                    }
                }
            }
        }
    }
    let _ = done_tx.send(());
}

// ---------------------------------------------------------------------------------------------
// UniFFI API
// ---------------------------------------------------------------------------------------------

#[derive(uniffi::Object)]
pub struct RustAudioEngine {
    shared: Arc<Shared>,
    output_tx: Sender<OutputCmd>,
    output_thread: Mutex<Option<JoinHandle<()>>>,
    output_done: Mutex<Option<Receiver<()>>>,
    main_cancel: Mutex<Option<Arc<CancelToken>>>,
    tail_cancel: Mutex<Option<Arc<CancelToken>>>,
    main_source: Mutex<Option<SourceSpec>>,
    tail_source: Mutex<Option<SourceSpec>>,
    /// Position to start the next main decoder at when the deck is opened lazily (paused load/seek).
    main_pending_start_ms: Mutex<u64>,
}

#[uniffi::export]
impl RustAudioEngine {
    #[uniffi::constructor]
    pub fn new() -> Self {
        let shared = Arc::new(Shared::new());
        let (cmd_tx, cmd_rx) = unbounded();
        let (ready_tx, ready_rx) = bounded(1);
        let (done_tx, done_rx) = bounded(1);
        let thread_shared = Arc::clone(&shared);
        let handle = thread::Builder::new()
            .name("audio-output".to_string())
            .spawn(move || output_thread_main(thread_shared, cmd_rx, ready_tx, done_tx))
            .ok();
        if handle.is_some() {
            let _ = ready_rx.recv_timeout(Duration::from_secs(3));
        }
        Self {
            shared,
            output_tx: cmd_tx,
            output_thread: Mutex::new(handle),
            output_done: Mutex::new(Some(done_rx)),
            main_cancel: Mutex::new(None),
            tail_cancel: Mutex::new(None),
            main_source: Mutex::new(None),
            tail_source: Mutex::new(None),
            main_pending_start_ms: Mutex::new(0),
        }
    }

    pub fn load(&self, url: String, protocol: String, start_ms: i64, autoplay: bool) {
        let start_ms = start_ms.max(0) as u64;
        self.cancel_main();
        let spec = SourceSpec { url, protocol };
        *self.main_source.lock() = Some(spec.clone());
        *self.main_pending_start_ms.lock() = start_ms;
        // A paused load must not spawn the decoder: for streaming sources that would fetch the
        // track (and race the local stream proxy) while nothing is playing, and a paused deck is
        // only useful once the user presses play. Remember the requested start instead.
        {
            let mut mixer = self.shared.mixer.lock();
            mixer.main.clear();
            mixer.main.position_ms = start_ms as f64;
            mixer.main.duration_ms = 0;
            if !self.shared.tail_playing.load(Ordering::Acquire) {
                mixer.eq.reset();
            }
            // Invalidate any decoder from the previous track still winding down before clearing
            // the error, so a stale decoder can't publish its error over the new track.
            self.shared.main_generation.fetch_add(1, Ordering::SeqCst);
        }
        {
            let mut status = self.shared.status.lock();
            status.main_error = None;
        }
        if autoplay {
            self.spawn_main(&spec, start_ms);
        }
        self.shared.set_intent(if autoplay { Intent::Playing } else { Intent::Paused });
    }

    pub fn play(&self) {
        // Reopen the stored source when there is no live deck, or when the previous attempt
        // failed (a network hiccup, the local proxy not up yet): a clicking play must retry
        // instead of staying silent behind a stale error.
        let spec = self.main_source.lock().clone();
        let pending_start = *self.main_pending_start_ms.lock();
        let (needs_restart, start_ms) = {
            let status = self.shared.status.lock();
            let mixer = self.shared.mixer.lock();
            let error = status.main_error.is_some();
            // `completed` is tracked on the deck itself, independently of play intent, so
            // pausing after natural completion followed by play restarts from 0.
            let completed = mixer.main.completed;
            let no_deck = mixer.main.rx.is_none() || mixer.main.exhausted;
            if error || no_deck {
                let start_ms = if error {
                    mixer.main.position_ms.max(0.0) as u64
                } else if completed {
                    0
                } else {
                    pending_start
                };
                (true, start_ms)
            } else {
                (false, 0)
            }
        };
        if needs_restart {
            if let Some(spec) = spec {
                self.cancel_main();
                // Bump the generation before clearing the stored error (like load/seek) so a
                // stale decoder that was winding down can't re-publish its error over this retry.
                {
                    let _mixer = self.shared.mixer.lock();
                    self.shared.main_generation.fetch_add(1, Ordering::SeqCst);
                }
                {
                    let mut status = self.shared.status.lock();
                    status.main_error = None;
                }
                *self.main_pending_start_ms.lock() = start_ms;
                self.spawn_main(&spec, start_ms);
            }
        }
        self.shared.set_intent(Intent::Playing);
    }

    pub fn pause(&self) {
        self.shared.set_intent(Intent::Paused);
    }

    pub fn stop(&self) {
        self.cancel_main();
        self.cancel_tail();
        *self.main_pending_start_ms.lock() = 0;
        *self.main_source.lock() = None;
        *self.tail_source.lock() = None;
        {
            let mut mixer = self.shared.mixer.lock();
            mixer.main.clear();
            mixer.main.position_ms = 0.0;
            mixer.main.duration_ms = 0;
            self.shared.main_generation.fetch_add(1, Ordering::SeqCst);
            // Stop/release the crossfade tail too; otherwise a quick new load can overlap an old
            // tail decoder and skip the EQ reset.
            mixer.tail.clear();
            self.shared.tail_generation.fetch_add(1, Ordering::SeqCst);
        }
        self.shared.tail_playing.store(false, Ordering::Release);
        {
            let mut status = self.shared.status.lock();
            status.main_error = None;
            status.tail_error = None;
        }
        self.shared.set_intent(Intent::Idle);
    }

    pub fn seek_ms(&self, position_ms: i64) {
        let position_ms = position_ms.max(0) as u64;
        *self.main_pending_start_ms.lock() = position_ms;
        let spec = self.main_source.lock().clone();
        let Some(spec) = spec else { return };
        self.cancel_main();
        {
            let _mixer = self.shared.mixer.lock();
            self.shared.main_generation.fetch_add(1, Ordering::SeqCst);
        }
        let playing = {
            let mut status = self.shared.status.lock();
            status.main_error = None;
            status.intent == Intent::Playing
        };
        if playing {
            self.spawn_main(&spec, position_ms);
        } else {
            // While paused, just move the deck's clock; the decoder starts on play().
            let mut mixer = self.shared.mixer.lock();
            mixer.main.clear();
            mixer.main.position_ms = position_ms as f64;
        }
    }

    pub fn set_volume(&self, volume: f32) {
        store_f32(&self.shared.user_volume, volume.clamp(0.0, 1.0));
    }

    pub fn set_playback_speed(&self, speed: f32) {
        store_f32(&self.shared.main_speed, speed.clamp(MIN_SPEED, MAX_SPEED));
    }

    pub fn set_fade_gain(&self, gain: f32) {
        store_f32(&self.shared.main_fade_gain, gain.clamp(0.0, 1.0));
    }

    pub fn set_track_gain(&self, gain: f32) {
        store_f32(&self.shared.main_track_gain, gain.clamp(0.0, 4.0));
    }

    pub fn set_equalizer(&self, band_gains_db: Vec<f32>, preamp_db: f32, enabled: bool) {
        let mut mixer = self.shared.mixer.lock();
        mixer.eq.set_curve(&band_gains_db, preamp_db, enabled);
    }

    pub fn snapshot(&self) -> AudioEngineSnapshot {
        let status = self.shared.status.lock();
        let mixer = self.shared.mixer.lock();
        let playing_intent = status.intent == Intent::Playing;
        let completed = status.intent != Intent::Idle
            && (mixer.main.completed || (mixer.main.exhausted && status.main_error.is_some()));
        let paused = status.intent == Intent::Paused && !completed;
        let playing = playing_intent && !completed;
        let buffering = playing && mixer.main.buffering;
        AudioEngineSnapshot {
            playing,
            paused,
            buffering,
            completed,
            position_ms: mixer.main.position_ms.max(0.0).round() as i64,
            duration_ms: mixer.main.duration_ms as i64,
            error: status.main_error.clone(),
            output_disconnect_count: self.shared.output_disconnect_count.load(Ordering::Relaxed),
        }
    }

    // --- Crossfade tail deck -----------------------------------------------------------------

    pub fn tail_start(
        &self,
        url: String,
        protocol: String,
        start_ms: i64,
        speed: f32,
        track_gain: f32,
    ) {
        self.cancel_tail();
        store_f32(&self.shared.tail_speed, speed.clamp(MIN_SPEED, MAX_SPEED));
        store_f32(&self.shared.tail_track_gain, track_gain.clamp(0.0, 4.0));
        store_f32(&self.shared.tail_gain, 0.0);
        let spec = SourceSpec { url, protocol };
        *self.tail_source.lock() = Some(spec.clone());
        self.reset_tail_error();
        self.spawn_tail(&spec, start_ms.max(0) as u64);
    }

    pub fn tail_pause(&self) {
        self.shared.tail_playing.store(false, Ordering::Release);
    }

    pub fn tail_resume(&self) {
        // Only meaningful while a tail deck exists and hasn't finished.
        let has_deck = {
            let mixer = self.shared.mixer.lock();
            mixer.tail.rx.is_some() && !mixer.tail.exhausted
        };
        if has_deck {
            self.shared.tail_playing.store(true, Ordering::Release);
        }
    }

    pub fn tail_seek_ms(&self, position_ms: i64) {
        let spec = self.tail_source.lock().clone();
        if let Some(spec) = spec {
            self.cancel_tail();
            self.reset_tail_error();
            self.spawn_tail(&spec, position_ms.max(0) as u64);
        }
    }

    pub fn tail_set_gain(&self, gain: f32) {
        store_f32(&self.shared.tail_gain, gain.clamp(0.0, 1.0));
    }

    pub fn tail_release(&self) {
        self.cancel_tail();
        {
            let mut mixer = self.shared.mixer.lock();
            mixer.tail.clear();
            self.shared.tail_generation.fetch_add(1, Ordering::SeqCst);
        }
        self.shared.tail_playing.store(false, Ordering::Release);
        *self.tail_source.lock() = None;
        let mut status = self.shared.status.lock();
        status.tail_error = None;
    }

    pub fn tail_is_playing(&self) -> bool {
        if !self.shared.tail_playing.load(Ordering::Acquire) {
            return false;
        }
        let mixer = self.shared.mixer.lock();
        // "Playing" means audio is actually flowing: the decoder opened the stream and produced
        // its first chunk. A stalled/failed tail stays not-playing so CrossfadeService backs out.
        mixer.tail.rx.is_some() && !mixer.tail.exhausted && !mixer.tail.buffering
    }

    pub fn tail_is_finished(&self) -> bool {
        let exhausted = self.shared.mixer.lock().tail.exhausted;
        if exhausted {
            return true;
        }
        self.shared.status.lock().tail_error.is_some()
    }

    pub fn tail_position_ms(&self) -> i64 {
        let mixer = self.shared.mixer.lock();
        mixer.tail.position_ms.max(0.0).round() as i64
    }

    // --- Output routing ----------------------------------------------------------------------

    pub fn output_devices(&self) -> Vec<AudioOutputDevice> {
        let (reply_tx, reply_rx) = bounded(1);
        if self.output_tx.send(OutputCmd::List { reply: reply_tx }).is_err() {
            return Vec::new();
        }
        let Ok(devices) = reply_rx.recv_timeout(Duration::from_secs(2)) else {
            return Vec::new();
        };
        devices
            .into_iter()
            .map(|OutputDeviceInfo { id, name }| {
                let kind = output::output_kind(&id, &name).to_string();
                AudioOutputDevice { id, name, kind }
            })
            .collect()
    }

    pub fn current_output_id(&self) -> Option<String> {
        self.shared.current_output.lock().clone()
    }

    pub fn select_output(&self, id: Option<String>) -> Result<(), AudioEngineError> {
        let (reply_tx, reply_rx) = bounded(1);
        self.output_tx
            .send(OutputCmd::Select {
                device_id: id,
                reply: reply_tx,
            })
            .map_err(|_| AudioEngineError::Failure {
                reason: "Audio output thread is not running".to_string(),
            })?;
        match reply_rx.recv_timeout(Duration::from_secs(5)) {
            Ok(Ok(_rate)) => Ok(()),
            Ok(Err(reason)) => Err(AudioEngineError::Failure { reason }),
            Err(_) => Err(AudioEngineError::Failure {
                reason: "Selecting the audio output timed out".to_string(),
            }),
        }
    }
}

impl RustAudioEngine {
    fn cancel_main(&self) {
        if let Some(cancel) = self.main_cancel.lock().take() {
            cancel.cancel();
        }
    }

    fn cancel_tail(&self) {
        if let Some(cancel) = self.tail_cancel.lock().take() {
            cancel.cancel();
        }
    }

    /// Invalidates any tail decoder still winding down, then clears its stale error. The
    /// generation bump must happen before the clear so an old decoder can't publish its error
    /// afterwards (and a failure of the new tail isn't erased).
    fn reset_tail_error(&self) {
        {
            let _mixer = self.shared.mixer.lock();
            self.shared.tail_generation.fetch_add(1, Ordering::SeqCst);
        }
        let mut status = self.shared.status.lock();
        status.tail_error = None;
    }

    fn spawn_main(&self, spec: &SourceSpec, start_ms: u64) {
        let (tx, rx) = bounded::<AudioChunk>(8);
        let generation = {
            let mut mixer = self.shared.mixer.lock();
            mixer.main.reset(rx, start_ms as f64);
            // During a crossfade the tail deck is playing through the same Equalizer; zeroing
            // its filter state mid-waveform would click, and old state converges anyway.
            if !self.shared.tail_playing.load(Ordering::Acquire) {
                mixer.eq.reset();
            }
            self.shared.main_generation.fetch_add(1, Ordering::SeqCst) + 1
        };
        let cancel = CancelToken::new();
        *self.main_cancel.lock() = Some(Arc::clone(&cancel));
        spawn_decoder(
            Arc::clone(&self.shared),
            spec.url.clone(),
            spec.protocol.clone(),
            start_ms,
            false,
            generation,
            tx,
            cancel,
        );
    }

    fn spawn_tail(&self, spec: &SourceSpec, start_ms: u64) {
        let (tx, rx) = bounded::<AudioChunk>(8);
        let generation = {
            let mut mixer = self.shared.mixer.lock();
            mixer.tail.reset(rx, start_ms as f64);
            self.shared.tail_generation.fetch_add(1, Ordering::SeqCst) + 1
        };
        let cancel = CancelToken::new();
        *self.tail_cancel.lock() = Some(Arc::clone(&cancel));
        // Set playing before spawning so an immediately-failing decoder's false store wins.
        self.shared.tail_playing.store(true, Ordering::Release);
        if !spawn_decoder(
            Arc::clone(&self.shared),
            spec.url.clone(),
            spec.protocol.clone(),
            start_ms,
            true,
            generation,
            tx,
            cancel,
        ) {
            self.shared.tail_playing.store(false, Ordering::Release);
        }
    }
}

impl Drop for RustAudioEngine {
    fn drop(&mut self) {
        self.cancel_main();
        self.cancel_tail();
        let _ = self.output_tx.send(OutputCmd::Shutdown);
        if let Some(handle) = self.output_thread.lock().take() {
            let finished = self
                .output_done
                .lock()
                .take()
                .map(|rx| rx.recv_timeout(Duration::from_secs(2)).is_ok())
                .unwrap_or(true);
            if finished {
                let _ = handle.join();
            }
            // Otherwise leave the handle detached rather than risk blocking disposal forever on
            // a stuck cpal/PulseAudio call.
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;

    fn write_wav(path: &std::path::Path, sample_rate: u32, frames: usize) {
        let mut data = Vec::with_capacity(frames * 4);
        for i in 0..frames {
            let t = i as f32 / sample_rate as f32;
            let sample = (2.0 * std::f32::consts::PI * 440.0 * t).sin() * 0.5;
            let value = (sample * i16::MAX as f32) as i16;
            data.extend_from_slice(&value.to_le_bytes());
            data.extend_from_slice(&value.to_le_bytes());
        }
        let mut file = std::fs::File::create(path).unwrap();
        let data_len = data.len() as u32;
        file.write_all(b"RIFF").unwrap();
        file.write_all(&(36 + data_len).to_le_bytes()).unwrap();
        file.write_all(b"WAVEfmt ").unwrap();
        file.write_all(&16u32.to_le_bytes()).unwrap();
        file.write_all(&1u16.to_le_bytes()).unwrap();
        file.write_all(&2u16.to_le_bytes()).unwrap();
        file.write_all(&sample_rate.to_le_bytes()).unwrap();
        file.write_all(&(sample_rate * 4).to_le_bytes()).unwrap();
        file.write_all(&4u16.to_le_bytes()).unwrap();
        file.write_all(&16u16.to_le_bytes()).unwrap();
        file.write_all(b"data").unwrap();
        file.write_all(&data_len.to_le_bytes()).unwrap();
        file.write_all(&data).unwrap();
    }

    #[test]
    fn decodes_and_plays_wav_file() {
        let path = std::env::temp_dir().join(format!("spotube-engine-test-{}.wav", std::process::id()));
        write_wav(&path, 48_000, 24_000);
        let shared = Arc::new(Shared::new());
        shared.set_output_sample_rate(48_000);
        shared.set_intent(Intent::Playing);
        let (tx, rx) = bounded(8);
        {
            let mut mixer = shared.mixer.lock();
            mixer.main.reset(rx, 0.0);
            shared.main_generation.store(1, Ordering::SeqCst);
        }
        let cancel = CancelToken::new();
        spawn_decoder(
            Arc::clone(&shared),
            path.to_string_lossy().to_string(),
            "PROGRESSIVE".to_string(),
            0,
            false,
            1,
            tx,
            cancel,
        );
        let mut out = vec![0.0f32; 480 * 2];
        let mut iterations = 0;
        let mut heard_audio = false;
        loop {
            shared.render_stereo(&mut out, 480);
            if out.iter().any(|s| s.abs() > 0.01) {
                heard_audio = true;
            }
            let exhausted = shared.mixer.lock().main.exhausted;
            if exhausted {
                break;
            }
            iterations += 1;
            assert!(iterations < 500, "playback did not finish");
            thread::sleep(Duration::from_millis(1));
        }
        let position = shared.mixer.lock().main.position_ms;
        let _ = std::fs::remove_file(&path);
        assert!(heard_audio, "expected audible samples");
        assert!(position > 450.0 && position < 700.0, "position was {position}");
    }

    /// Decodes [url] from [start_ms] to the end; returns the reported duration and stereo samples.
    fn decode_all(url: &str, protocol: &str, start_ms: u64) -> Result<(u64, Vec<f32>), String> {
        let shared = Arc::new(Shared::new());
        shared.main_generation.store(1, Ordering::SeqCst);
        let (tx, rx) = bounded(8);
        let decoder = {
            let (shared, url, protocol) = (Arc::clone(&shared), url.to_string(), protocol.to_string());
            thread::spawn(move || {
                run_decoder(&shared, &url, &protocol, start_ms, false, 1, &tx, &CancelToken::new())
            })
        };
        let samples = rx.iter().flat_map(|chunk| chunk.samples).collect();
        decoder.join().unwrap()?;
        let duration = shared.mixer.lock().main.duration_ms;
        Ok((duration, samples))
    }

    /// Serves [files] by path (with byte ranges) until the test process ends. A file whose content
    /// type is "redirect" sends the client to the path in its body.
    fn serve(files: Vec<(&'static str, &'static str, Vec<u8>)>) -> String {
        use std::io::{BufRead, BufReader};
        let listener = std::net::TcpListener::bind(("127.0.0.1", 0)).unwrap();
        let base = format!("http://{}", listener.local_addr().unwrap());
        thread::spawn(move || {
            for stream in listener.incoming() {
                let mut stream = stream.unwrap();
                let lines: Vec<String> = BufReader::new(stream.try_clone().unwrap())
                    .lines()
                    .map_while(Result::ok)
                    .take_while(|line| !line.is_empty())
                    .collect();
                let path = lines[0].split(' ').nth(1).unwrap();
                let range = lines.iter().find_map(|line| {
                    let line = line.to_ascii_lowercase();
                    let (first, last) = line.strip_prefix("range: bytes=")?.split_once('-')?;
                    Some((first.parse::<usize>().ok()?, last.parse::<usize>().ok()))
                });
                let (head, body) = match files.iter().find(|(p, _, _)| *p == path) {
                    None => ("404 Not Found\r\n".to_string(), Vec::new()),
                    Some((_, "redirect", to)) => {
                        (format!("302 Found\r\nLocation: {}\r\n", String::from_utf8_lossy(to)), Vec::new())
                    }
                    Some((_, mime, data)) => {
                        let (first, last) = range.unwrap_or((0, None));
                        let last = last.unwrap_or(data.len() - 1).min(data.len() - 1);
                        let head = format!(
                            "206 Partial Content\r\nContent-Type: {mime}\r\nContent-Range: bytes {first}-{last}/{}\r\n",
                            data.len()
                        );
                        (head, data[first..=last].to_vec())
                    }
                };
                let head = format!("HTTP/1.1 {head}Content-Length: {}\r\nConnection: close\r\n\r\n", body.len());
                let _ = stream.write_all(head.as_bytes()).and_then(|_| stream.write_all(&body));
            }
        });
        base
    }

    /// The queue says PROGRESSIVE for every track; the proxy then redirects `/stream` to a manifest.
    #[test]
    fn plays_and_seeks_a_dash_manifest_behind_a_progressive_url() {
        let path = std::env::temp_dir().join(format!("spotube-engine-dash-{}.wav", std::process::id()));
        write_wav(&path, 48_000, 48_000 * 3);
        let wav = std::fs::read(&path).unwrap();
        let _ = std::fs::remove_file(&path);
        // One-second segments (192 000 bytes each) after the 44-byte header.
        let mpd = r#"<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" mediaPresentationDuration="PT3S"><Period>
            <AdaptationSet mimeType="audio/wav"><Representation id="1" bandwidth="1"><BaseURL>a.wav</BaseURL>
            <SegmentList duration="1"><Initialization range="0-43"/><SegmentURL mediaRange="44-192043"/>
            <SegmentURL mediaRange="192044-384043"/><SegmentURL mediaRange="384044-576043"/></SegmentList>
            </Representation></AdaptationSet></Period></MPD>"#;
        let base = serve(vec![
            ("/stream/1", "redirect", b"/media/manifest".to_vec()),
            ("/media/manifest", "application/dash+xml", mpd.as_bytes().to_vec()),
            ("/media/a.wav", "audio/wav", wav),
        ]);
        let url = format!("{base}/stream/1");

        let (duration, whole) = decode_all(&url, "PROGRESSIVE", 0).unwrap();
        assert_eq!(duration, 3000);
        assert_eq!(whole.len(), 48_000 * 3 * 2);
        // A seek into the middle of the second segment continues exactly where it should.
        let (_, tail) = decode_all(&url, "PROGRESSIVE", 1500).unwrap();
        assert_eq!(tail[..], whole[48_000 * 3..]);
    }

    /// `MANIFEST_URLS="http://a/x.mpd http://b/y.m3u8" MANIFEST_SECONDS=30 cargo test real_manifests -- --ignored --nocapture`
    #[test]
    #[ignore = "needs MANIFEST_URLS"]
    fn plays_real_manifests() {
        let urls = std::env::var("MANIFEST_URLS").expect("MANIFEST_URLS");
        let seconds: f64 = std::env::var("MANIFEST_SECONDS").expect("MANIFEST_SECONDS").parse().unwrap();
        let cases = urls.split_whitespace().flat_map(|url| {
            [0.0, 0.31, 0.5, 0.95].map(|part| (url.to_string(), (seconds * part * 1000.0) as u64))
        });
        let runs: Vec<_> = cases
            .map(|(url, start)| {
                thread::spawn(move || {
                    let summary = decode_all(&url, "PROGRESSIVE", start).map(|(duration, samples)| {
                        let peak = samples.iter().fold(0.0f32, |m, s| m.max(s.abs()));
                        (duration, samples.len() as f64 / 2.0 / 48_000.0, peak)
                    });
                    let expected = seconds - start as f64 / 1000.0;
                    let ok = summary.as_ref().is_ok_and(|(duration, decoded, peak)| {
                        (*duration as f64 / 1000.0 - seconds).abs() < 0.2
                            && (decoded - expected).abs() < 0.2
                            && *peak > 0.01
                    });
                    (ok, format!("{url} from {start} ms: {summary:?}"))
                })
            })
            .collect();
        let mut failures = Vec::new();
        for run in runs {
            let (ok, line) = run.join().unwrap();
            println!("{} {line}", if ok { "ok  " } else { "FAIL" });
            if !ok {
                failures.push(line);
            }
        }
        assert!(failures.is_empty(), "{failures:#?}");
    }

    #[test]
    fn play_retries_mid_track_error_from_failed_position() {
        let path = std::env::temp_dir().join(format!("spotube-engine-midfail-{}.wav", std::process::id()));
        write_wav(&path, 48_000, 48_000 * 4);
        let engine = RustAudioEngine::new();
        engine.load(path.to_string_lossy().to_string(), "PROGRESSIVE".to_string(), 0, true);
        let deadline = std::time::Instant::now() + Duration::from_secs(2);
        let mut failed_pos = 0i64;
        while failed_pos < 300 && std::time::Instant::now() < deadline {
            thread::sleep(Duration::from_millis(20));
            failed_pos = engine.snapshot().position_ms;
        }
        assert!(failed_pos >= 300, "playback didn't advance: {failed_pos}");

        // Simulate the decoder dying mid-track: error set, receiver drained, deck exhausted while
        // the paused/failed position stays where playback stopped.
        {
            let mut status = engine.shared.status.lock();
            status.main_error = Some("simulated mid-track network drop".to_string());
            let mut mixer = engine.shared.mixer.lock();
            mixer.main.rx = None;
            mixer.main.buf.clear();
            mixer.main.pos = 0;
            mixer.main.exhausted = true;
            mixer.main.buffering = false;
            mixer.main.position_ms = failed_pos as f64;
        }
        let failed = engine.snapshot();
        assert!(failed.error.is_some() && failed.completed, "expected failed+completed: {failed:?}");

        engine.play();
        let retried = engine.snapshot();
        let _ = std::fs::remove_file(&path);
        assert!(retried.error.is_none(), "retry kept stale error: {retried:?}");
        assert!(
            retried.position_ms >= failed_pos,
            "retry restarted at {} instead of failed position {failed_pos}: {retried:?}",
            retried.position_ms
        );
    }

    #[test]
    fn paused_completed_deck_still_reports_completion() {
        let engine = RustAudioEngine::new();
        let (_tx, rx) = bounded::<AudioChunk>(8);
        {
            let mut mixer = engine.shared.mixer.lock();
            mixer.main.reset(rx, 0.0);
            mixer.main.completed = true;
            mixer.main.exhausted = true;
            mixer.main.position_ms = 1000.0;
        }
        engine.shared.set_intent(Intent::Playing);
        engine.shared.set_intent(Intent::Paused);
        let snap = engine.snapshot();
        assert!(snap.completed, "completed deck lost after pause: {snap:?}");
        assert!(!snap.paused, "paused reported after completion: {snap:?}");
        assert!(!snap.playing);
    }

    #[test]
    fn paused_load_is_lazy_and_plays_on_first_play() {
        let path = std::env::temp_dir().join(format!("spotube-engine-lazy-{}.wav", std::process::id()));
        write_wav(&path, 48_000, 48_000 * 4);
        let engine = RustAudioEngine::new();
        engine.load(path.to_string_lossy().to_string(), "PROGRESSIVE".to_string(), 0, false);
        thread::sleep(Duration::from_millis(200));
        let before = engine.snapshot();
        assert!(before.paused, "expected paused: {before:?}");
        assert_eq!(before.position_ms, 0);

        engine.play();
        thread::sleep(Duration::from_millis(500));
        let after = engine.snapshot();
        let _ = std::fs::remove_file(&path);
        assert!(after.playing, "expected playing on first play: {after:?}");
        assert!(after.error.is_none(), "unexpected error: {after:?}");
        assert!(after.position_ms > 100, "position did not advance: {after:?}");
    }

    #[test]
    fn paused_load_does_not_touch_the_source() {
        let missing = std::env::temp_dir().join(format!("spotube-engine-missing-{}.wav", std::process::id()));
        let _ = std::fs::remove_file(&missing);
        let engine = RustAudioEngine::new();
        engine.load(missing.to_string_lossy().to_string(), "PROGRESSIVE".to_string(), 0, false);
        thread::sleep(Duration::from_millis(300));
        let snap = engine.snapshot();
        assert!(snap.paused && snap.error.is_none(), "paused load opened source: {snap:?}");
    }

    #[test]
    fn play_retries_after_a_decoder_error() {
        let path = std::env::temp_dir().join(format!("spotube-engine-retry-{}.wav", std::process::id()));
        let _ = std::fs::remove_file(&path);
        let engine = RustAudioEngine::new();
        engine.load(path.to_string_lossy().to_string(), "PROGRESSIVE".to_string(), 0, false);
        engine.play();
        let deadline = std::time::Instant::now() + Duration::from_secs(2);
        let mut failed = engine.snapshot();
        while failed.error.is_none() && std::time::Instant::now() < deadline {
            thread::sleep(Duration::from_millis(20));
            failed = engine.snapshot();
        }
        assert!(failed.error.is_some(), "expected the missing file to fail: {failed:?}");

        write_wav(&path, 48_000, 48_000 * 2);
        engine.play();
        thread::sleep(Duration::from_millis(500));
        let retried = engine.snapshot();
        let _ = std::fs::remove_file(&path);
        assert!(retried.error.is_none(), "retry kept stale error: {retried:?}");
        assert!(retried.playing, "expected playback after retry: {retried:?}");
        assert!(retried.position_ms > 100, "position did not advance after retry: {retried:?}");
    }
}


