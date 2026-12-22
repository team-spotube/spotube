pub mod crypto;
pub mod packet;
pub mod sender;

#[cfg(windows)]
pub(crate) mod capture_windows;
#[cfg(windows)]
pub(crate) use capture_windows as platform_capture;

#[cfg(target_os = "linux")]
pub(crate) mod capture_linux;
#[cfg(target_os = "linux")]
pub(crate) use capture_linux as platform_capture;

#[cfg(not(any(windows, target_os = "linux")))]
pub(crate) mod capture_stub;
#[cfg(not(any(windows, target_os = "linux")))]
pub(crate) use capture_stub as platform_capture;

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct AudioOutputEndpoint {
    pub id: String,
    pub name: String,
    pub is_default: bool,
    pub is_virtual_cable: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct AudioBridgeSenderConfig {
    pub target_ip: String,
    pub target_port: u16,
    pub udp_port_range_start: u16,
    pub udp_port_range_end: u16,
    pub session_id: u32,
    pub s2r_key: Vec<u8>,
    pub frame_duration_ms: u8,
    pub output_device_id: Option<String>,
    pub use_virtual_sink: bool,
    pub virtual_sink_state_path: Option<String>,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, uniffi::Record)]
pub struct AudioBridgeSenderStats {
    pub is_running: bool,
    pub packets_sent: u64,
    pub keepalives_sent: u64,
    pub active_device_name: Option<String>,
    pub bound_udp_port: u16,
    pub last_error: Option<String>,
    pub diagnostics: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct AudioBridgeKeyPair {
    pub public_b64: String,
    pub private_b64: String,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct AudioBridgeDerivedKeys {
    pub s2r_key: Vec<u8>,
    pub control_key: Vec<u8>,
    pub auth_key: Vec<u8>,
    pub sas_code: String,
}

#[derive(Debug, thiserror::Error, uniffi::Error)]
#[uniffi(flat_error)]
pub enum AudioBridgeError {
    #[error("Audio bridge capture is not supported on this platform")]
    UnsupportedPlatform,
    #[error("Invalid cryptographic key: {0}")]
    InvalidKey(String),
    #[error("Weak or non-contributory X25519 shared secret rejected")]
    WeakSharedSecret,
    #[error("Invalid input: {0}")]
    InvalidInput(String),
    #[error("Audio capture error: {0}")]
    CaptureError(String),
    #[error("Virtual audio sink denied by host audio server: {0}")]
    VirtualSinkDenied(String),
    #[error("Network error: {0}")]
    NetworkError(String),
    #[error("Audio bridge sender is already running")]
    AlreadyRunning,
}

#[uniffi::export]
pub fn audio_bridge_random_bytes(length: u32) -> Result<Vec<u8>, AudioBridgeError> {
    crypto::random_bytes(length)
}

#[uniffi::export]
pub fn audio_bridge_generate_ed25519_keypair() -> Result<AudioBridgeKeyPair, AudioBridgeError> {
    crypto::generate_ed25519_keypair()
}

#[uniffi::export]
pub fn audio_bridge_generate_x25519_keypair() -> Result<AudioBridgeKeyPair, AudioBridgeError> {
    crypto::generate_x25519_keypair()
}

#[uniffi::export]
pub fn audio_bridge_derive_session_keys(
    my_private_b64: String,
    peer_public_b64: String,
    transcript: Vec<u8>,
) -> Result<AudioBridgeDerivedKeys, AudioBridgeError> {
    crypto::derive_session_keys(&my_private_b64, &peer_public_b64, &transcript)
}

#[uniffi::export]
pub fn audio_bridge_sign_ed25519(
    private_b64: String,
    message: Vec<u8>,
) -> Result<String, AudioBridgeError> {
    crypto::sign_ed25519(&private_b64, &message)
}

#[uniffi::export]
pub fn audio_bridge_verify_ed25519(
    public_b64: String,
    message: Vec<u8>,
    signature_b64: String,
) -> Result<bool, AudioBridgeError> {
    crypto::verify_ed25519(&public_b64, &message, &signature_b64)
}

#[uniffi::export]
pub fn audio_bridge_hmac_sha256(
    key: Vec<u8>,
    message: Vec<u8>,
) -> Result<Vec<u8>, AudioBridgeError> {
    crypto::hmac_sha256(&key, &message)
}

#[uniffi::export]
pub fn audio_bridge_constant_time_eq(a: Vec<u8>, b: Vec<u8>) -> bool {
    crypto::constant_time_eq(&a, &b)
}

#[uniffi::export]
pub fn audio_bridge_list_output_devices() -> Result<Vec<AudioOutputEndpoint>, AudioBridgeError> {
    platform_capture::list_output_devices()
}

#[uniffi::export]
pub fn audio_bridge_start_sender(config: AudioBridgeSenderConfig) -> Result<u16, AudioBridgeError> {
    sender::start_sender(config)
}

#[uniffi::export]
pub fn audio_bridge_stop_sender() {
    sender::stop_sender();
}

#[uniffi::export]
pub fn audio_bridge_sender_stats() -> AudioBridgeSenderStats {
    sender::sender_stats()
}

#[uniffi::export]
pub fn audio_bridge_cleanup_orphan_virtual_sinks(
    state_file_path: String,
) -> Result<bool, AudioBridgeError> {
    platform_capture::cleanup_orphan_virtual_sinks(&state_file_path)
}
