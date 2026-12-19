mod metadata;
mod discord_rpc;
mod audio_analysis;
mod audio_engine;

pub use metadata::*;
pub use discord_rpc::*;
pub use audio_analysis::*;
pub use audio_engine::*;

uniffi::setup_scaffolding!();