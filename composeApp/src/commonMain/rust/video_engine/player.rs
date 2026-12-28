//! Looping canvas video player exposed to Kotlin via UniFFI.
//!
//! A background decode thread decodes frames ahead into a small bounded channel (absorbing
//! B-frame bursts and loop wrap-around), and `next_frame` pops frames lock-free on the UI's
//! vsync clock without cloning the pixel buffer.

use std::io::Read;
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::thread;
use std::time::{Duration, Instant};

use crossbeam_channel::{Receiver, Sender, TryRecvError, bounded};
use parking_lot::{Condvar, Mutex};

use super::decode::{DecodedBgra, VideoDecoder};
use super::demux::demux_video;

/// Maximum canvas video download size (32 MiB; typical canvases are 0.5–5 MiB).
const MAX_VIDEO_BYTES: u64 = 32 * 1024 * 1024;
const HTTP_TIMEOUT: Duration = Duration::from_secs(15);
/// Pre-decoded frame queue depth: absorbs B-frame bursts and loop wrap-around.
const FRAME_QUEUE_CAPACITY: usize = 4;

#[derive(uniffi::Record, Clone, Debug)]
pub struct VideoFrame {
    pub sequence: u64,
    pub width: u32,
    pub height: u32,
    pub bgra: Vec<u8>,
}

struct QueuedFrame {
    frame: DecodedBgra,
    duration_ms: u32,
}

struct ControlState {
    error: Option<String>,
    paused: bool,
    stopped: bool,
}

struct PacerState {
    sequence: u64,
    next_deadline: Option<Instant>,
}

#[derive(uniffi::Object)]
pub struct RustCanvasVideoPlayer {
    control: Arc<(Mutex<ControlState>, Condvar)>,
    rx: Receiver<QueuedFrame>,
    pacer: Mutex<PacerState>,
    released: AtomicBool,
}

#[uniffi::export]
impl RustCanvasVideoPlayer {
    #[uniffi::constructor]
    pub fn new(url: String) -> Self {
        let control = Arc::new((
            Mutex::new(ControlState {
                error: None,
                paused: false,
                stopped: false,
            }),
            Condvar::new(),
        ));
        let (tx, rx) = bounded(FRAME_QUEUE_CAPACITY);
        let worker_control = Arc::clone(&control);
        let _ = thread::Builder::new()
            .name("canvas-video".to_string())
            .spawn(move || run_decoder(url, tx, worker_control));
        Self {
            control,
            rx,
            pacer: Mutex::new(PacerState {
                sequence: 0,
                next_deadline: None,
            }),
            released: AtomicBool::new(false),
        }
    }

    pub fn next_frame(&self, last_sequence: u64) -> Option<VideoFrame> {
        let _ = last_sequence;
        if self.released.load(Ordering::Acquire) {
            return None;
        }
        if self.control.0.lock().paused {
            return None;
        }
        let mut pacer = self.pacer.lock();
        let now = Instant::now();
        if let Some(deadline) = pacer.next_deadline
            && now < deadline
        {
            return None;
        }
        let queued = match self.rx.try_recv() {
            Ok(q) => q,
            Err(TryRecvError::Empty | TryRecvError::Disconnected) => return None,
        };
        let step = Duration::from_millis(queued.duration_ms.clamp(10, 500) as u64);
        // Advance from the previous deadline when on time so fps stays rock-steady without drift;
        // if we fell behind by more than one frame, resync to `now` instead of bursting.
        pacer.next_deadline = Some(match pacer.next_deadline {
            Some(prev) if prev + step > now => prev + step,
            _ => now + step,
        });
        pacer.sequence += 1;
        let sequence = pacer.sequence;
        drop(pacer);

        Some(VideoFrame {
            sequence,
            width: queued.frame.width,
            height: queued.frame.height,
            bgra: queued.frame.bgra,
        })
    }

    pub fn error(&self) -> Option<String> {
        self.control.0.lock().error.clone()
    }

    pub fn set_paused(&self, paused: bool) {
        let (lock, cvar) = &*self.control;
        let mut guard = lock.lock();
        guard.paused = paused;
        if !paused {
            // Reset pacer deadline on resume so we don't burst stale frames.
            self.pacer.lock().next_deadline = None;
        }
        cvar.notify_all();
    }

    pub fn release(&self) {
        if self.released.swap(true, Ordering::AcqRel) {
            return;
        }
        let (lock, cvar) = &*self.control;
        let mut guard = lock.lock();
        guard.stopped = true;
        cvar.notify_all();
        drop(guard);
        // Drain channel so the worker thread can't stay blocked on `send`.
        while self.rx.try_recv().is_ok() {}
    }
}

impl Drop for RustCanvasVideoPlayer {
    fn drop(&mut self) {
        self.release();
    }
}

fn run_decoder(url: String, tx: Sender<QueuedFrame>, control: Arc<(Mutex<ControlState>, Condvar)>) {
    let bytes = match fetch_video_bytes(&url) {
        Ok(b) => b,
        Err(e) => {
            video_log!(Warn, "canvas fetch failed: {e}");
            control.0.lock().error = Some(e);
            return;
        }
    };

    if control.0.lock().stopped {
        return;
    }

    let demuxed = match demux_video(&bytes) {
        Ok(d) => d,
        Err(e) => {
            video_log!(Warn, "canvas demux failed: {e}");
            control.0.lock().error = Some(e);
            return;
        }
    };

    let fallback_duration_ms = demuxed.samples.first().map(|s| s.duration_ms).unwrap_or(33);

    video_log!(
        Info,
        "canvas ready: {:?}, {} samples ({} bytes)",
        demuxed.codec,
        demuxed.samples.len(),
        bytes.len()
    );

    loop {
        if wait_if_paused_or_stopped(&control) {
            return;
        }
        let mut decoder = match VideoDecoder::new(demuxed.codec, &demuxed.config) {
            Ok(d) => d,
            Err(e) => {
                video_log!(Warn, "canvas decoder init failed: {e}");
                control.0.lock().error = Some(e);
                return;
            }
        };

        let mut decoded_any = false;

        for sample in &demuxed.samples {
            if wait_if_paused_or_stopped(&control) {
                return;
            }
            let frames = match decoder.decode_packet(&sample.data, sample.pts_ms) {
                Ok(f) => f,
                Err(e) => {
                    video_log!(Warn, "canvas decode error: {e}");
                    control.0.lock().error = Some(e);
                    return;
                }
            };
            for frame in frames {
                decoded_any = true;
                if !send_frame(&tx, &control, frame, sample.duration_ms) {
                    return;
                }
            }
        }

        if let Ok(tail) = decoder.flush() {
            for frame in tail {
                decoded_any = true;
                if !send_frame(&tx, &control, frame, fallback_duration_ms) {
                    return;
                }
            }
        }

        if !decoded_any {
            control.0.lock().error = Some("video produced no frames".to_string());
            return;
        }
    }
}

/// Pushes a decoded frame into the bounded queue while remaining responsive to `stop`/`pause`.
fn send_frame(
    tx: &Sender<QueuedFrame>,
    control: &(Mutex<ControlState>, Condvar),
    frame: DecodedBgra,
    duration_ms: u32,
) -> bool {
    let mut item = QueuedFrame { frame, duration_ms };
    loop {
        if wait_if_paused_or_stopped(control) {
            return false;
        }
        match tx.send_timeout(item, Duration::from_millis(50)) {
            Ok(()) => return true,
            Err(crossbeam_channel::SendTimeoutError::Timeout(returned)) => {
                item = returned;
            }
            Err(crossbeam_channel::SendTimeoutError::Disconnected(_)) => return false,
        }
    }
}

/// Blocks while paused; returns `true` when stopped.
fn wait_if_paused_or_stopped(control: &(Mutex<ControlState>, Condvar)) -> bool {
    let mut guard = control.0.lock();
    while guard.paused && !guard.stopped {
        control.1.wait(&mut guard);
    }
    guard.stopped
}

fn fetch_video_bytes(url: &str) -> Result<Vec<u8>, String> {
    if let Some(path) = url.strip_prefix("file://") {
        let meta = std::fs::metadata(path).map_err(|e| format!("file stat: {e}"))?;
        if meta.len() > MAX_VIDEO_BYTES {
            return Err("video file exceeds size limit".to_string());
        }
        return std::fs::read(path).map_err(|e| format!("file read: {e}"));
    }
    let agent = ureq::Agent::config_builder()
        .timeout_global(Some(HTTP_TIMEOUT))
        .build()
        .new_agent();
    let mut response = agent
        .get(url)
        .call()
        .map_err(|e| format!("http get: {e}"))?;
    let mut buf = Vec::new();
    response
        .body_mut()
        .as_reader()
        .take(MAX_VIDEO_BYTES + 1)
        .read_to_end(&mut buf)
        .map_err(|e| format!("http read: {e}"))?;
    if buf.len() as u64 > MAX_VIDEO_BYTES {
        return Err("video download exceeds size limit".to_string());
    }
    Ok(buf)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::process::Command;

    fn ffmpeg_available() -> bool {
        Command::new("ffmpeg")
            .arg("-version")
            .output()
            .map(|o| o.status.success())
            .unwrap_or(false)
    }

    /// Encodes a 0.4 s 160x120 solid-red clip with `ffmpeg` and verifies full demux + decode.
    fn verify_format(name: &str, ext: &str, extra_args: &[&str]) {
        if !ffmpeg_available() {
            return;
        }
        let path = std::env::temp_dir().join(format!("spotube_video_test_{name}.{ext}"));
        let _ = std::fs::remove_file(&path);
        let status = Command::new("ffmpeg")
            .args([
                "-y",
                "-f",
                "lavfi",
                "-i",
                "color=c=red:s=160x120:r=24:d=0.4",
                "-pix_fmt",
                "yuv420p",
            ])
            .args(extra_args)
            .arg(&path)
            .output()
            .expect("ffmpeg invocation failed");
        if !status.status.success() {
            let stderr = String::from_utf8_lossy(&status.stderr);
            panic!("ffmpeg failed for {name}: {stderr}");
        }

        let bytes = std::fs::read(&path).expect("read generated video");
        let _ = std::fs::remove_file(&path);

        let demuxed = demux_video(&bytes).unwrap_or_else(|e| panic!("{name} demux failed: {e}"));
        let mut decoder = VideoDecoder::new(demuxed.codec, &demuxed.config)
            .unwrap_or_else(|e| panic!("{name} decoder init failed: {e}"));

        let mut frames = Vec::new();
        for s in &demuxed.samples {
            frames.extend(
                decoder
                    .decode_packet(&s.data, s.pts_ms)
                    .unwrap_or_else(|e| panic!("{name} decode failed: {e}")),
            );
        }
        frames.extend(
            decoder
                .flush()
                .unwrap_or_else(|e| panic!("{name} flush failed: {e}")),
        );

        assert!(
            frames.len() >= 5,
            "{name}: expected at least 5 decoded frames, got {}",
            frames.len()
        );
        let f = &frames[frames.len() / 2];
        assert_eq!((f.width, f.height), (160, 120), "{name}: dimensions");
        assert_eq!(f.bgra.len(), 160 * 120 * 4, "{name}: bgra length");
        // Center pixel should be strongly red (BGRA: B low, G low, R high, A = 255).
        let center = (60 * 160 + 80) * 4;
        let (b, g, r, a) = (
            f.bgra[center],
            f.bgra[center + 1],
            f.bgra[center + 2],
            f.bgra[center + 3],
        );
        assert!(
            r > 180 && g < 60 && b < 60 && a == 255,
            "{name}: expected red pixel, got BGRA=({b},{g},{r},{a})"
        );
    }

    #[test]
    fn decodes_mp4_h264() {
        verify_format(
            "mp4_h264",
            "mp4",
            &["-c:v", "libx264", "-preset", "ultrafast"],
        );
    }

    #[test]
    fn decodes_mp4_hevc() {
        verify_format(
            "mp4_hevc",
            "mp4",
            &["-c:v", "libx265", "-tag:v", "hvc1", "-preset", "ultrafast"],
        );
    }

    #[test]
    fn decodes_mp4_vp9() {
        verify_format(
            "mp4_vp9",
            "mp4",
            &[
                "-c:v",
                "libvpx-vp9",
                "-deadline",
                "realtime",
                "-cpu-used",
                "8",
            ],
        );
    }

    #[test]
    fn decodes_mp4_av1() {
        verify_format("mp4_av1", "mp4", &["-c:v", "libsvtav1", "-preset", "12"]);
    }

    #[test]
    fn decodes_webm_vp9() {
        verify_format(
            "webm_vp9",
            "webm",
            &[
                "-c:v",
                "libvpx-vp9",
                "-deadline",
                "realtime",
                "-cpu-used",
                "8",
            ],
        );
    }

    #[test]
    fn decodes_webm_av1() {
        verify_format("webm_av1", "webm", &["-c:v", "libsvtav1", "-preset", "12"]);
    }
}
