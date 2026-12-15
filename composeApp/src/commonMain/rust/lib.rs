mod metadata;
mod discord_rpc;
mod audio_analysis;

pub use metadata::*;
pub use discord_rpc::*;
pub use audio_analysis::*;

uniffi::setup_scaffolding!();