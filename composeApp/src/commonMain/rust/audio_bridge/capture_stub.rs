use std::sync::Arc;
use std::sync::atomic::AtomicBool;

use super::sender::{PacketTransport, PcmFrameDispatcher, SenderSharedState};
use super::{AudioBridgeError, AudioBridgeSenderConfig, AudioOutputEndpoint};

pub(crate) fn is_supported() -> bool {
    false
}

pub(crate) fn list_output_devices() -> Result<Vec<AudioOutputEndpoint>, AudioBridgeError> {
    Err(AudioBridgeError::UnsupportedPlatform)
}

pub(crate) fn cleanup_orphan_virtual_sinks(
    _state_file_path: &str,
) -> Result<bool, AudioBridgeError> {
    Err(AudioBridgeError::UnsupportedPlatform)
}

pub(crate) struct StubCaptureSession;

pub(crate) fn prepare_capture(
    _config: &AudioBridgeSenderConfig,
    _shared: &Arc<SenderSharedState>,
) -> Result<StubCaptureSession, AudioBridgeError> {
    Err(AudioBridgeError::UnsupportedPlatform)
}

pub(crate) fn run_capture_loop<T: PacketTransport>(
    _session: StubCaptureSession,
    _stop_flag: &AtomicBool,
    _shared: &Arc<SenderSharedState>,
    _dispatcher: &mut PcmFrameDispatcher<T>,
) -> Result<(), AudioBridgeError> {
    Err(AudioBridgeError::UnsupportedPlatform)
}
