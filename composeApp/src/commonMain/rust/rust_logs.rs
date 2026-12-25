//! Hands log records and panics from Rust to the app's diagnostics log.
//!
//! Records wait in a bounded buffer that Kotlin empties from its own thread
//! (`wait_for_rust_logs`), so Rust never calls into the JVM. Everything still goes to stderr too.
//!
//! Emitting locks and allocates: never do it on the audio callback thread. The engine passes
//! stream errors to its output thread instead, and the audio backends' own records, which they
//! write on that thread, are left out (`AUDIO_BACKENDS`).

use std::collections::VecDeque;
use std::fmt::Arguments;
use std::io::Write;
use std::sync::Once;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, Instant};

use parking_lot::{Condvar, Mutex};

const CAPACITY: usize = 512;
const MAX_MESSAGE_BYTES: usize = 4 * 1024;
/// A damaged file can make a decoder warn thousands of times.
const RATE_WINDOW: Duration = Duration::from_secs(10);
const OWN_RECORDS_PER_WINDOW: u32 = 200;
const LIBRARY_RECORDS_PER_WINDOW: u32 = 50;
/// They log on the thread that runs the audio callback.
const AUDIO_BACKENDS: [&str; 2] = ["cpal", "pulseaudio"];

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum RustLogLevel {
    Error,
    Warn,
    Info,
    Debug,
}

/// A log record or panic from native code.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct RustLogRecord {
    pub level: RustLogLevel,
    pub target: String,
    pub message: String,
}

struct Window {
    started: Option<Instant>,
    count: u32,
}

impl Window {
    const fn new() -> Self {
        Self { started: None, count: 0 }
    }

    fn admit(&mut self, limit: u32, now: Instant) -> bool {
        if self.started.is_none_or(|started| now.duration_since(started) >= RATE_WINDOW) {
            self.started = Some(now);
            self.count = 0;
        }
        self.count += 1;
        self.count <= limit
    }
}

struct Pending {
    records: VecDeque<RustLogRecord>,
    skipped: u64,
    own: Window,
    libraries: Window,
}

struct LogBuffer {
    pending: Mutex<Pending>,
    arrived: Condvar,
}

impl LogBuffer {
    const fn new() -> Self {
        Self {
            pending: Mutex::new(Pending {
                records: VecDeque::new(),
                skipped: 0,
                own: Window::new(),
                libraries: Window::new(),
            }),
            arrived: Condvar::new(),
        }
    }

    fn push(&self, level: RustLogLevel, target: &str, message: String, own: bool) {
        // Gives up instead of hanging a thread that panics.
        let Some(mut pending) = self.pending.try_lock_for(Duration::from_millis(50)) else {
            return;
        };
        let now = Instant::now();
        let admitted = if own {
            pending.own.admit(OWN_RECORDS_PER_WINDOW, now)
        } else {
            pending.libraries.admit(LIBRARY_RECORDS_PER_WINDOW, now)
        };
        if !admitted || pending.records.len() >= CAPACITY {
            pending.skipped += 1;
            return;
        }
        pending.records.push_back(RustLogRecord {
            level,
            target: target.to_string(),
            message: clip(message),
        });
        drop(pending);
        self.arrived.notify_one();
    }

    fn take(&self, timeout: Duration) -> Vec<RustLogRecord> {
        let mut pending = self.pending.lock();
        if pending.records.is_empty() {
            self.arrived
                .wait_while_for(&mut pending, |pending| pending.records.is_empty(), timeout);
        }
        let mut records: Vec<_> = pending.records.drain(..).collect();
        let skipped = std::mem::take(&mut pending.skipped);
        if skipped > 0 {
            records.push(RustLogRecord {
                level: RustLogLevel::Warn,
                target: "rust".into(),
                message: format!("{skipped} native log records were skipped because too many arrived at once"),
            });
        }
        records
    }
}

fn clip(mut message: String) -> String {
    if message.len() > MAX_MESSAGE_BYTES {
        let end = (0..=MAX_MESSAGE_BYTES).rev().find(|&i| message.is_char_boundary(i)).unwrap_or(0);
        message.truncate(end);
        message.push_str("...");
    }
    message
}

static BUFFER: LogBuffer = LogBuffer::new();
/// Nothing is buffered until Kotlin listens.
static LISTENING: AtomicBool = AtomicBool::new(false);

fn write_stderr(line: Arguments) {
    // Unlike eprintln!, a closed stderr must not panic.
    let _ = writeln!(std::io::stderr(), "{line}");
}

/// Logs a message of our own code; see `engine_log!`. Not for the audio callback thread.
#[cfg_attr(any(target_os = "android", target_os = "ios"), allow(dead_code))] // only the engine uses it
pub(crate) fn emit(level: RustLogLevel, target: &str, message: Arguments) {
    write_stderr(format_args!("[{target}] {message}"));
    if LISTENING.load(Ordering::Relaxed) {
        BUFFER.push(level, target, message.to_string(), true);
    }
}

struct DiagnosticsLogger;

fn is_own(target: &str) -> bool {
    target.split("::").next() == Some(env!("CARGO_CRATE_NAME"))
}

impl log::Log for DiagnosticsLogger {
    fn enabled(&self, metadata: &log::Metadata) -> bool {
        let root = metadata.target().split("::").next().unwrap_or_default();
        if AUDIO_BACKENDS.contains(&root) {
            return false;
        }
        let max = if is_own(metadata.target()) { log::Level::Info } else { log::Level::Warn };
        metadata.level() <= max
    }

    fn log(&self, record: &log::Record) {
        if !self.enabled(record.metadata()) {
            return;
        }
        let level = match record.level() {
            log::Level::Error => RustLogLevel::Error,
            log::Level::Warn => RustLogLevel::Warn,
            log::Level::Info => RustLogLevel::Info,
            log::Level::Debug | log::Level::Trace => RustLogLevel::Debug,
        };
        write_stderr(format_args!("[{}] {}", record.target(), record.args()));
        BUFFER.push(level, record.target(), record.args().to_string(), is_own(record.target()));
    }

    fn flush(&self) {}
}

fn record_panics() {
    let previous = std::panic::take_hook();
    std::panic::set_hook(Box::new(move |info| {
        let payload = info.payload();
        let message = payload
            .downcast_ref::<&str>()
            .copied()
            .or_else(|| payload.downcast_ref::<String>().map(String::as_str))
            .unwrap_or("unknown reason");
        let thread = std::thread::current();
        let location = info.location().map(|at| at.to_string()).unwrap_or_else(|| "unknown location".into());
        BUFFER.push(
            RustLogLevel::Error,
            "panic",
            format!("Thread '{}' panicked at {location}: {message}", thread.name().unwrap_or("unnamed")),
            true,
        );
        // The previous hook is what prints to stderr.
        previous(info);
    }));
}

/// Starts collecting log records and panics for `wait_for_rust_logs`. Only the first call has an
/// effect.
#[uniffi::export]
pub fn start_rust_logs() {
    static START: Once = Once::new();
    START.call_once(|| {
        LISTENING.store(true, Ordering::Relaxed);
        if log::set_logger(&DiagnosticsLogger).is_ok() {
            log::set_max_level(log::LevelFilter::Info);
        }
        record_panics();
    });
}

/// Blocks the calling thread until there are records, for `timeout_ms` at most, and takes them.
#[uniffi::export]
pub fn wait_for_rust_logs(timeout_ms: u32) -> Vec<RustLogRecord> {
    BUFFER.take(Duration::from_millis(timeout_ms.into()))
}

#[cfg(test)]
mod tests {
    use super::*;

    const NO_WAIT: Duration = Duration::ZERO;

    #[test]
    fn a_waiting_reader_is_woken_by_a_record() {
        static LOGS: LogBuffer = LogBuffer::new();
        let reader = std::thread::spawn(|| LOGS.take(Duration::from_secs(20)));
        std::thread::sleep(Duration::from_millis(50));
        LOGS.push(RustLogLevel::Warn, "test", "hello".into(), true);
        let records = reader.join().unwrap();
        assert_eq!(records.len(), 1);
        assert_eq!(records[0].message, "hello");
        assert!(LOGS.take(NO_WAIT).is_empty());
    }

    #[test]
    fn a_flood_from_a_library_leaves_room_for_our_own_records() {
        let logs = LogBuffer::new();
        for i in 0..1_000 {
            logs.push(RustLogLevel::Warn, "symphonia", format!("skipping junk {i}"), false);
        }
        logs.push(RustLogLevel::Error, "audio-engine", "playback error".into(), true);
        let records = logs.take(NO_WAIT);
        assert_eq!(records.len(), LIBRARY_RECORDS_PER_WINDOW as usize + 2);
        assert_eq!(records[records.len() - 2].message, "playback error");
        assert!(records.last().unwrap().message.starts_with("950 "));
        assert!(logs.take(NO_WAIT).is_empty());
    }

    #[test]
    fn long_messages_are_cut_at_a_character() {
        let clipped = clip("ü".repeat(MAX_MESSAGE_BYTES));
        assert!(clipped.len() <= MAX_MESSAGE_BYTES + 3);
        assert!(clipped.ends_with("ü..."));
    }

    #[test]
    fn audio_backends_are_never_logged() {
        use log::Log;
        let enabled = |target: &str, level| {
            DiagnosticsLogger.enabled(&log::Metadata::builder().target(target).level(level).build())
        };
        assert!(!enabled("pulseaudio::client::reactor", log::Level::Error));
        assert!(!enabled("cpal::host::alsa", log::Level::Error));
        assert!(enabled("symphonia_bundle_mp3::demuxer", log::Level::Warn));
        assert!(!enabled("symphonia_bundle_mp3::demuxer", log::Level::Info));
        assert!(enabled("compose_app::clipboard", log::Level::Info));
    }

    /// The only test on the global buffer, which other tests may write to as well.
    #[test]
    fn records_and_panics_reach_kotlin() {
        start_rust_logs();
        start_rust_logs();
        log::warn!("clipboard is busy");
        emit(RustLogLevel::Info, "audio-engine", format_args!("output stream ready"));
        let panicked = std::thread::Builder::new()
            .name("doomed".into())
            .spawn(|| panic!("number {}", 7))
            .unwrap()
            .join();
        assert!(panicked.is_err());

        let records = wait_for_rust_logs(1_000);
        let has = |target: &str, text: &str| {
            records.iter().any(|r| r.target.starts_with(target) && r.message.contains(text))
        };
        assert!(has("compose_app", "clipboard is busy"));
        assert!(has("audio-engine", "output stream ready"));
        assert!(has("panic", "Thread 'doomed' panicked at"));
        assert!(has("panic", "rust_logs.rs"));
        assert!(has("panic", "number 7"));
    }
}
