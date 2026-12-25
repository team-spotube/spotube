mod metadata;
mod discord_rpc;
mod audio_analysis;
mod audio_engine;
mod dash_manifest;
mod mpeg_ts;
mod clipboard;
mod rust_logs;

pub use metadata::*;
pub use discord_rpc::*;
pub use audio_analysis::*;
pub use audio_engine::*;
pub use dash_manifest::*;
pub use clipboard::*;
pub use rust_logs::*;

uniffi::setup_scaffolding!();