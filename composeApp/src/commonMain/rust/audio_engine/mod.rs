//! Desktop audio engine exposed to Kotlin through UniFFI.
//!
//! The real implementation (cpal + symphonia + HTTP sources) is only compiled for desktop
//! targets. Mobile targets compile a stub with the same UniFFI surface so generated bindings
//! still link; only the desktop player uses it.

/// Logs to stderr and the app's diagnostics log. Not for the audio callback: it locks and allocates.
#[cfg(any(target_os = "windows", target_os = "macos", target_os = "linux"))]
macro_rules! engine_log {
    ($level:ident, $($message:tt)+) => {
        crate::rust_logs::emit(crate::rust_logs::RustLogLevel::$level, "audio-engine", format_args!($($message)+))
    };
}

#[cfg(any(target_os = "windows", target_os = "macos", target_os = "linux"))]
mod dash;
#[cfg(any(target_os = "windows", target_os = "macos", target_os = "linux"))]
mod dsp;
#[cfg(any(target_os = "windows", target_os = "macos", target_os = "linux"))]
mod engine;
#[cfg(any(target_os = "windows", target_os = "macos", target_os = "linux"))]
mod output;
#[cfg(any(target_os = "windows", target_os = "macos", target_os = "linux"))]
mod source;

#[cfg(any(target_os = "windows", target_os = "macos", target_os = "linux"))]
pub use engine::*;

#[cfg(not(any(target_os = "windows", target_os = "macos", target_os = "linux")))]
mod stub;
#[cfg(not(any(target_os = "windows", target_os = "macos", target_os = "linux")))]
pub use stub::*;
