//! Looping canvas video player exposed to Kotlin via UniFFI.

use std::io::Read;
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::thread;
use std::time::{Duration, Instant};

use parking_lot::{Condvar, Mutex};

use super::decode::{DecodedBgra, VideoDecoder};
use super::demux::demux_video;

/// Maximum canvas video download size (32 MiB; typical canvases are 0.5–5 MiB).
const MAX_VIDEO_BYTES: u64 = 32 * 1024 * 1024;
const HTTP_TIMEOUT: Duration = Duration::from_secs(15);

#[derive(uniffi::Record, Clone, Debug)]
pub struct VideoFrame {
    pub sequence: u64,
    pub width: u32,
    pub height: u32,
    pub bgra: Vec<u8>,
}

struct SharedState {
    latest: Option<VideoFrame>,
    error: Option<String>,
    paused: bool,
    stopped: bool,
}

#[derive(uniffi::Object)]
pub struct RustCanvasVideoPlayer {
    state: Arc<(Mutex<SharedState>, Condvar)>,
    released: AtomicBool,
}

#[uniffi::export]
impl RustCanvasVideoPlayer {
    #[uniffi::constructor]
    pub fn new(url: String) -> Self {
        let state = Arc::new((
            Mutex::new(SharedState {
                latest: None,
                error: None,
                paused: false,
                stopped: false,
            }),
            Condvar::new(),
        ));
        let worker_state = Arc::clone(&state);
        let _ = thread::Builder::new()
            .name("canvas-video".to_string())
            .spawn(move || run_player(url, worker_state));
        Self {
            state,
            released: AtomicBool::new(false),
        }
    }

    pub fn next_frame(&self, last_sequence: u64) -> Option<VideoFrame> {
        let guard = self.state.0.lock();
        guard
            .latest
            .as_ref()
            .filter(|f| f.sequence > last_sequence)
            .cloned()
    }

    pub fn error(&self) -> Option<String> {
        self.state.0.lock().error.clone()
    }

    pub fn set_paused(&self, paused: bool) {
        let (lock, cvar) = &*self.state;
        let mut guard = lock.lock();
        guard.paused = paused;
        cvar.notify_all();
    }

    pub fn release(&self) {
        if self.released.swap(true, Ordering::AcqRel) {
            return;
        }
        let (lock, cvar) = &*self.state;
        let mut guard = lock.lock();
        guard.stopped = true;
        guard.latest = None;
        cvar.notify_all();
    }
}

impl Drop for RustCanvasVideoPlayer {
    fn drop(&mut self) {
        self.release();
    }
}

fn run_player(url: String, state: Arc<(Mutex<SharedState>, Condvar)>) {
    let bytes = match fetch_video_bytes(&url) {
        Ok(b) => b,
        Err(e) => {
            video_log!(Warn, "canvas fetch failed: {e}");
            state.0.lock().error = Some(e);
            return;
        }
    };

    if state.0.lock().stopped {
        return;
    }

    let demuxed = match demux_video(&bytes) {
        Ok(d) => d,
        Err(e) => {
            video_log!(Warn, "canvas demux failed: {e}");
            state.0.lock().error = Some(e);
            return;
        }
    };

    video_log!(
        Info,
        "canvas ready: {:?}, {} samples ({} bytes)",
        demuxed.codec,
        demuxed.samples.len(),
        bytes.len()
    );

    let mut sequence: u64 = 0;

    loop {
        if wait_if_paused_or_stopped(&state) {
            return;
        }
        let mut decoder = match VideoDecoder::new(demuxed.codec, &demuxed.config) {
            Ok(d) => d,
            Err(e) => {
                video_log!(Warn, "canvas decoder init failed: {e}");
                state.0.lock().error = Some(e);
                return;
            }
        };

        let mut next_deadline = Instant::now();
        let mut decoded_any = false;

        for sample in &demuxed.samples {
            if wait_if_paused_or_stopped(&state) {
                return;
            }
            let frames = match decoder.decode_packet(&sample.data, sample.pts_ms) {
                Ok(f) => f,
                Err(e) => {
                    video_log!(Warn, "canvas decode error: {e}");
                    state.0.lock().error = Some(e);
                    return;
                }
            };
            let step = Duration::from_millis(sample.duration_ms.clamp(10, 500) as u64);
            for frame in frames {
                decoded_any = true;
                if publish_and_pace(&state, frame, &mut sequence, &mut next_deadline, step) {
                    return;
                }
            }
        }

        if let Ok(tail) = decoder.flush() {
            let step = Duration::from_millis(33);
            for frame in tail {
                decoded_any = true;
                if publish_and_pace(&state, frame, &mut sequence, &mut next_deadline, step) {
                    return;
                }
            }
        }

        if !decoded_any {
            state.0.lock().error = Some("video produced no frames".to_string());
            return;
        }
    }
}

fn publish_and_pace(
    state: &(Mutex<SharedState>, Condvar),
    frame: DecodedBgra,
    sequence: &mut u64,
    next_deadline: &mut Instant,
    step: Duration,
) -> bool {
    let now = Instant::now();
    if *next_deadline > now {
        let mut guard = state.0.lock();
        while !guard.stopped && !guard.paused {
            let remaining = next_deadline.saturating_duration_since(Instant::now());
            if remaining.is_zero() {
                break;
            }
            let _ = state.1.wait_for(&mut guard, remaining);
        }
        if guard.stopped {
            return true;
        }
    }
    if wait_if_paused_or_stopped(state) {
        return true;
    }
    *sequence += 1;
    let mut guard = state.0.lock();
    if guard.stopped {
        return true;
    }
    guard.latest = Some(VideoFrame {
        sequence: *sequence,
        width: frame.width,
        height: frame.height,
        bgra: frame.bgra,
    });
    drop(guard);

    let after = Instant::now();
    *next_deadline = if *next_deadline + step > after {
        *next_deadline + step
    } else {
        after + step
    };
    false
}

/// Blocks while paused; returns `true` when stopped.
fn wait_if_paused_or_stopped(state: &(Mutex<SharedState>, Condvar)) -> bool {
    let mut guard = state.0.lock();
    while guard.paused && !guard.stopped {
        state.1.wait(&mut guard);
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
