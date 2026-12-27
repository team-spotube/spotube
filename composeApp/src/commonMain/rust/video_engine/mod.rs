//! Desktop video engine exposed to Kotlin through UniFFI.
//!
//! Pure-Rust MP4/WebM demuxing and H.264/HEVC/VP9/AV1 decoding for looping canvas videos.
//! Compiled only for desktop targets; mobile targets compile a stub with the same UniFFI surface
//! so generated bindings still link (mobile uses native Media3/AVPlayer via Nucleus).

#[cfg(any(target_os = "windows", target_os = "macos", target_os = "linux"))]
macro_rules! video_log {
    ($level:ident, $($message:tt)+) => {
        crate::rust_logs::emit(crate::rust_logs::RustLogLevel::$level, "video-engine", format_args!($($message)+))
    };
}

#[cfg(any(target_os = "windows", target_os = "macos", target_os = "linux"))]
mod decode;
#[cfg(any(target_os = "windows", target_os = "macos", target_os = "linux"))]
mod demux;
#[cfg(any(target_os = "windows", target_os = "macos", target_os = "linux"))]
mod player;
#[cfg(any(target_os = "windows", target_os = "macos", target_os = "linux"))]
mod yuv;

#[cfg(any(target_os = "windows", target_os = "macos", target_os = "linux"))]
pub use player::*;

#[cfg(not(any(target_os = "windows", target_os = "macos", target_os = "linux")))]
mod stub;
#[cfg(not(any(target_os = "windows", target_os = "macos", target_os = "linux")))]
pub use stub::*;
