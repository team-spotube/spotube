mod metadata;
mod discord_rpc;
mod audio_analysis;
mod audio_bridge;

pub use metadata::*;
pub use discord_rpc::*;
pub use audio_analysis::*;
pub use audio_bridge::*;

uniffi::setup_scaffolding!();