//! Desktop audio engine exposed to Kotlin through UniFFI.
//!
//! The real implementation (cpal + symphonia + HTTP sources) is only compiled for desktop
//! targets. Mobile targets compile a stub with the same UniFFI surface so generated bindings
//! still link; only the desktop player uses it.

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
