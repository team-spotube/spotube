//! Mobile stub for the desktop video engine: same UniFFI surface, every operation is a no-op.
//! Android and iOS use native Media3 / AVPlayer instead.

#[derive(uniffi::Record, Clone, Debug)]
pub struct VideoFrame {
    pub sequence: u64,
    pub width: u32,
    pub height: u32,
    pub bgra: Vec<u8>,
}

#[derive(uniffi::Object)]
pub struct RustCanvasVideoPlayer;

#[uniffi::export]
#[allow(unused_variables)]
impl RustCanvasVideoPlayer {
    #[uniffi::constructor]
    pub fn new(url: String) -> Self {
        RustCanvasVideoPlayer
    }

    pub fn next_frame(&self, last_sequence: u64) -> Option<VideoFrame> {
        None
    }

    pub fn error(&self) -> Option<String> {
        Some("RustCanvasVideoPlayer is desktop-only".to_string())
    }

    pub fn set_paused(&self, paused: bool) {}

    pub fn release(&self) {}
}
