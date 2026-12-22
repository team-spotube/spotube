//! Mobile stub for the desktop audio engine: same UniFFI surface, every operation fails/does
//! nothing. Android uses Media3 ExoPlayer and iOS uses MobileVLCKit for now.

#[derive(Debug, uniffi::Error, thiserror::Error)]
pub enum AudioEngineError {
    #[error("{reason}")]
    Failure { reason: String },
}

#[derive(uniffi::Record, Clone, Debug)]
pub struct AudioEngineSnapshot {
    pub playing: bool,
    pub paused: bool,
    pub buffering: bool,
    pub completed: bool,
    pub position_ms: i64,
    pub duration_ms: i64,
    pub error: Option<String>,
    pub output_disconnect_count: u64,
}

#[derive(uniffi::Record, Clone, Debug)]
pub struct AudioOutputDevice {
    pub id: String,
    pub name: String,
    pub kind: String,
}

#[derive(uniffi::Object)]
pub struct RustAudioEngine;

#[uniffi::export]
#[allow(unused_variables)]
impl RustAudioEngine {
    #[uniffi::constructor]
    pub fn new() -> Self {
        RustAudioEngine
    }

    pub fn load(&self, url: String, protocol: String, start_ms: i64, autoplay: bool) {}
    pub fn play(&self) {}
    pub fn pause(&self) {}
    pub fn stop(&self) {}
    pub fn seek_ms(&self, position_ms: i64) {}
    pub fn set_volume(&self, volume: f32) {}
    pub fn set_playback_speed(&self, speed: f32) {}
    pub fn set_fade_gain(&self, gain: f32) {}
    pub fn set_track_gain(&self, gain: f32) {}
    pub fn set_equalizer(&self, band_gains_db: Vec<f32>, preamp_db: f32, enabled: bool) {}
    pub fn snapshot(&self) -> AudioEngineSnapshot {
        AudioEngineSnapshot {
            playing: false,
            paused: false,
            buffering: false,
            completed: false,
            position_ms: 0,
            duration_ms: 0,
            error: None,
            output_disconnect_count: 0,
        }
    }
    pub fn tail_start(
        &self,
        url: String,
        protocol: String,
        start_ms: i64,
        speed: f32,
        track_gain: f32,
    ) {
    }
    pub fn tail_pause(&self) {}
    pub fn tail_resume(&self) {}
    pub fn tail_seek_ms(&self, position_ms: i64) {}
    pub fn tail_set_gain(&self, gain: f32) {}
    pub fn tail_release(&self) {}
    pub fn tail_is_playing(&self) -> bool {
        false
    }
    pub fn tail_is_finished(&self) -> bool {
        true
    }
    pub fn tail_position_ms(&self) -> i64 {
        0
    }
    pub fn output_devices(&self) -> Vec<AudioOutputDevice> {
        Vec::new()
    }
    pub fn current_output_id(&self) -> Option<String> {
        None
    }
    pub fn select_output(&self, id: Option<String>) -> Result<(), AudioEngineError> {
        Err(AudioEngineError::Failure {
            reason: "The Rust desktop audio engine is not available on this platform".into(),
        })
    }
}


