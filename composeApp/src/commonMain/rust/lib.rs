mod metadata;
mod discord_rpc;
mod audio_analysis;
mod audio_engine;
mod clipboard;

pub use metadata::*;
pub use discord_rpc::*;
pub use audio_analysis::*;
pub use audio_engine::*;
pub use clipboard::*;

uniffi::setup_scaffolding!();