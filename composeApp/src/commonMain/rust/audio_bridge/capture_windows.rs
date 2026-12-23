use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::thread;
use std::time::Duration;

use wasapi::{
    AudioCaptureClient, AudioClient, Device, DeviceEnumerator, DeviceEventCallbacks,
    DeviceEventRegistration, Direction, Handle, SPEAKER_FRONT_LEFT, SPEAKER_FRONT_RIGHT,
    SampleType, StreamMode, WasapiError, WaveFormat,
};
use windows::Win32::Foundation::{HANDLE, RPC_E_CHANGED_MODE, S_FALSE, S_OK};
use windows::Win32::Media::Audio::{AUDCLNT_E_DEVICE_INVALIDATED, AUDCLNT_E_SERVICE_NOT_RUNNING};
use windows::Win32::System::Threading::{
    AvRevertMmThreadCharacteristics, AvSetMmThreadCharacteristicsW, GetCurrentThread,
    GetThreadPriority, SetThreadPriority, THREAD_PRIORITY, THREAD_PRIORITY_TIME_CRITICAL,
};
use windows::core::w;

use super::packet::SAMPLE_RATE_HZ;
use super::sender::{PacketTransport, PcmFrameDispatcher, SenderSharedState};
use super::{AudioBridgeError, AudioBridgeSenderConfig, AudioOutputEndpoint};

const EVENT_WAIT_TIMEOUT_MS: u32 = 15;
const DEVICE_RECOVERY_DELAY_MS: u64 = 150;
const FALLBACK_BUFFER_DURATION_HNS: i64 = 200_000; // 20 ms

/// RAII guard for COM MTA initialization on a dedicated Rust worker thread.
///
/// MUST be dropped AFTER all WASAPI COM objects on that thread have been dropped.
struct ComMtaGuard {
    should_uninitialize: bool,
}

impl ComMtaGuard {
    fn init() -> Result<Self, AudioBridgeError> {
        let hr = wasapi::initialize_mta();
        if hr == S_OK || hr == S_FALSE {
            Ok(Self {
                should_uninitialize: true,
            })
        } else if hr == RPC_E_CHANGED_MODE {
            // Should never happen on a fresh Rust-spawned worker thread, but avoid double-uninit.
            Ok(Self {
                should_uninitialize: false,
            })
        } else {
            Err(AudioBridgeError::CaptureError(format!(
                "CoInitializeEx(COINIT_MULTITHREADED) failed: {hr:?}"
            )))
        }
    }
}

impl Drop for ComMtaGuard {
    fn drop(&mut self) {
        if self.should_uninitialize {
            unsafe { wasapi::deinitialize() };
        }
    }
}

/// RAII guard elevating the WASAPI capture thread with Windows MMCSS `"Pro Audio"` priority,
/// falling back to `THREAD_PRIORITY_TIME_CRITICAL` if MMCSS is unavailable, and reverting on drop.
struct MmcssProAudioGuard {
    mmcss_handle: Option<HANDLE>,
    prev_thread_priority: Option<i32>,
}

impl MmcssProAudioGuard {
    fn enter() -> Self {
        let mut task_index: u32 = 0;
        match unsafe { AvSetMmThreadCharacteristicsW(w!("Pro Audio"), &mut task_index) } {
            Ok(handle) if !handle.is_invalid() => {
                eprintln!(
                    "[AudioBridge/Rust] MMCSS 'Pro Audio' thread priority active (task_index={task_index})"
                );
                Self {
                    mmcss_handle: Some(handle),
                    prev_thread_priority: None,
                }
            }
            mmcss_res => {
                let reason = match mmcss_res {
                    Err(e) => e.to_string(),
                    Ok(_) => "invalid handle".to_string(),
                };
                let current_thread = unsafe { GetCurrentThread() };
                let prev = unsafe { GetThreadPriority(current_thread) };
                match unsafe { SetThreadPriority(current_thread, THREAD_PRIORITY_TIME_CRITICAL) } {
                    Ok(()) => {
                        eprintln!(
                            "[AudioBridge/Rust] MMCSS 'Pro Audio' unavailable ({reason}); fallback THREAD_PRIORITY_TIME_CRITICAL active"
                        );
                        // THREAD_PRIORITY_ERROR_RETURN is i32::MAX (0x7FFF_FFFF).
                        let prev_priority = (prev != i32::MAX).then_some(prev);
                        Self {
                            mmcss_handle: None,
                            prev_thread_priority: prev_priority,
                        }
                    }
                    Err(fb_err) => {
                        eprintln!(
                            "[AudioBridge/Rust] MMCSS 'Pro Audio' unavailable ({reason}); fallback THREAD_PRIORITY_TIME_CRITICAL failed ({fb_err})"
                        );
                        Self {
                            mmcss_handle: None,
                            prev_thread_priority: None,
                        }
                    }
                }
            }
        }
    }
}

impl Drop for MmcssProAudioGuard {
    fn drop(&mut self) {
        if let Some(handle) = self.mmcss_handle.take() {
            let _ = unsafe { AvRevertMmThreadCharacteristics(handle) };
        } else if let Some(prev) = self.prev_thread_priority.take() {
            let _ = unsafe { SetThreadPriority(GetCurrentThread(), THREAD_PRIORITY(prev)) };
        }
    }
}

pub(crate) fn is_supported() -> bool {
    true
}

/// Detects common Windows virtual audio cable endpoints (VB-Cable, VoiceMeeter, VAC, etc.).
pub(crate) fn is_virtual_cable_name(name: &str) -> bool {
    let lower = name.to_ascii_lowercase();
    const PATTERNS: &[&str] = &[
        "vb-audio",
        "vb-cable",
        "cable input",
        "voicemeeter",
        "virtual audio cable",
        "virtual cable",
        "line 1 (virtual",
        "hi-fi cable",
        "blackhole",
    ];
    PATTERNS.iter().any(|p| lower.contains(p))
}

/// Enumerates active render endpoints on a dedicated Rust-spawned COM MTA worker thread
/// so the caller thread (e.g., Tao/Swing STA UI thread) is never touched by COM initialization.
pub(crate) fn list_output_devices() -> Result<Vec<AudioOutputEndpoint>, AudioBridgeError> {
    let handle = thread::Builder::new()
        .name("audio-bridge-win-enum".into())
        .spawn(enumerate_devices_on_mta_thread)
        .map_err(|e| {
            AudioBridgeError::CaptureError(format!("Failed to spawn device enum thread: {e}"))
        })?;

    handle
        .join()
        .map_err(|_| AudioBridgeError::CaptureError("Device enumeration thread panicked".into()))?
}

fn enumerate_devices_on_mta_thread() -> Result<Vec<AudioOutputEndpoint>, AudioBridgeError> {
    let _com = ComMtaGuard::init()?;
    let enumerator = DeviceEnumerator::new().map_err(map_wasapi_err)?;
    let default_id = enumerator
        .get_default_device(Direction::Render)
        .ok()
        .and_then(|d| d.get_id().ok());
    let collection = enumerator
        .get_device_collection(Direction::Render)
        .map_err(map_wasapi_err)?;

    let mut endpoints = Vec::new();
    for item in &collection {
        let device = match item {
            Ok(d) => d,
            Err(_) => continue,
        };
        let id = match device.get_id() {
            Ok(id) => id,
            Err(_) => continue,
        };
        let name = device
            .get_friendlyname()
            .unwrap_or_else(|_| "Audio Output".into());
        let is_default = default_id.as_deref() == Some(id.as_str());
        let is_virtual_cable = is_virtual_cable_name(&name);
        endpoints.push(AudioOutputEndpoint {
            id,
            name,
            is_default,
            is_virtual_cable,
        });
    }
    Ok(endpoints)
}

pub(crate) fn cleanup_orphan_virtual_sinks(_state_file_path: &str) -> Result<bool, AudioBridgeError> {
    // Windows v1 does not create a persistent daemon null-sink.
    Ok(false)
}

pub(crate) struct WindowsCaptureSession {
    requested_device_id: Option<String>,
}

pub(crate) fn prepare_capture(
    config: &AudioBridgeSenderConfig,
    shared: &Arc<SenderSharedState>,
) -> Result<WindowsCaptureSession, AudioBridgeError> {
    // Validate requested device or default device exists on this dedicated worker thread.
    let _com = ComMtaGuard::init()?;
    let enumerator = DeviceEnumerator::new().map_err(map_wasapi_err)?;
    let device = resolve_render_device(&enumerator, config.output_device_id.as_deref())?;
    let name = device
        .get_friendlyname()
        .unwrap_or_else(|_| "Default Output".into());
    shared.set_active_device_name(Some(name));
    drop(device);
    drop(enumerator);

    Ok(WindowsCaptureSession {
        requested_device_id: config.output_device_id.clone(),
    })
}

enum CaptureFormatMode {
    /// WASAPI autoconverted directly to 48 kHz, 2 ch, S16LE.
    DirectS16Stereo48k,
    /// Fallback when driver rejects autoconversion (e.g. 5.1/7.1 WAVEFORMATEXTENSIBLE):
    /// capture mix format and explicitly downmix (+ resample if needed) to 48 kHz stereo S16LE.
    FallbackConvert {
        channels: usize,
        sample_rate: u32,
        sample_type: SampleType,
        bits_per_sample: u16,
    },
}

struct OpenedStream {
    audio_client: AudioClient,
    capture_client: AudioCaptureClient,
    event_handle: Handle,
    bytes_per_frame: usize,
    mode: CaptureFormatMode,
    format_summary: String,
    device_id: String,
    device_name: String,
    _notification_reg: Option<DeviceEventRegistration>,
}

pub(crate) fn run_capture_loop<T: PacketTransport>(
    session: WindowsCaptureSession,
    stop_flag: &AtomicBool,
    shared: &Arc<SenderSharedState>,
    dispatcher: &mut PcmFrameDispatcher<T>,
) -> Result<(), AudioBridgeError> {
    let _mmcss = MmcssProAudioGuard::enter();
    // Dedicated sender worker thread owns its COM MTA apartment for the full capture lifetime.
    let _com = ComMtaGuard::init()?;
    let enumerator = DeviceEnumerator::new().map_err(map_wasapi_err)?;
    let mut is_reconnect = false;
    let mut raw_buf: Vec<u8> = Vec::with_capacity(65_536);
    let mut converted_buf: Vec<u8> = Vec::with_capacity(32_768);
    let mut resampler_state = FallbackResamplerState::default();

    while !stop_flag.load(Ordering::Acquire) {
        let device_change_flag = Arc::new(AtomicBool::new(false));
        let opened = match open_loopback_stream(
            &enumerator,
            session.requested_device_id.as_deref(),
            &device_change_flag,
        ) {
            Ok(stream) => stream,
            Err(err) => {
                if stop_flag.load(Ordering::Acquire) {
                    break;
                }
                eprintln!("[AudioBridge/Rust] Failed to open WASAPI loopback stream: {err}");
                log::warn!("audio_bridge: failed to open WASAPI loopback stream: {err}");
                shared.set_last_error(err.to_string());
                let _ = dispatcher.on_timeout_no_audio(DEVICE_RECOVERY_DELAY_MS as u32);
                thread::sleep(Duration::from_millis(DEVICE_RECOVERY_DELAY_MS));
                continue;
            }
        };

        shared.set_active_device_name(Some(opened.device_name.clone()));
        shared.set_capture_format_info(Some(opened.format_summary.clone()));
        let mut need_reanchor = is_reconnect;
        is_reconnect = true;
        resampler_state.reset();

        if let Err(err) = opened.audio_client.start_stream() {
            eprintln!("[AudioBridge/Rust] WASAPI start_stream failed: {err}");
            log::warn!("audio_bridge: start_stream failed: {err}");
            shared.set_last_error(err.to_string());
            let _ = dispatcher.on_timeout_no_audio(DEVICE_RECOVERY_DELAY_MS as u32);
            thread::sleep(Duration::from_millis(DEVICE_RECOVERY_DELAY_MS));
            continue;
        }
        shared.clear_last_error();

        let mut invalidated = false;
        while !stop_flag.load(Ordering::Acquire) {
            if device_change_flag.load(Ordering::Acquire) {
                log::info!(
                    "audio_bridge: endpoint notification triggered re-open for {}",
                    opened.device_id
                );
                invalidated = true;
                break;
            }

            match opened.event_handle.wait_for_event(EVENT_WAIT_TIMEOUT_MS) {
                Ok(()) => {}
                Err(WasapiError::EventTimeout) => {
                    shared.capture_timeouts.fetch_add(1, Ordering::Relaxed);
                    // WASAPI loopback fires zero events when nothing is playing; drive silence state machine.
                    if let Err(e) = dispatcher.on_timeout_no_audio(EVENT_WAIT_TIMEOUT_MS) {
                        let _ = opened.audio_client.stop_stream();
                        return Err(e);
                    }
                    continue;
                }
                Err(err) => {
                    if is_device_invalidated(&err) {
                        invalidated = true;
                        break;
                    }
                    let _ = opened.audio_client.stop_stream();
                    return Err(map_wasapi_err(err));
                }
            }

            // Drain all queued WASAPI packets.
            loop {
                if stop_flag.load(Ordering::Acquire) {
                    break;
                }
                let next_frames = match opened.capture_client.get_next_packet_size() {
                    Ok(Some(n)) => n,
                    Ok(None) => 0,
                    Err(err) => {
                        if is_device_invalidated(&err) {
                            invalidated = true;
                            break;
                        }
                        let _ = opened.audio_client.stop_stream();
                        return Err(map_wasapi_err(err));
                    }
                };
                if next_frames == 0 {
                    break;
                }

                let required_bytes = (next_frames as usize) * opened.bytes_per_frame;
                if raw_buf.len() < required_bytes {
                    raw_buf.resize(required_bytes, 0);
                }

                let (frames_read, info) = match opened
                    .capture_client
                    .read_from_device(&mut raw_buf[..required_bytes])
                {
                    Ok(res) => res,
                    Err(err) => {
                        if is_device_invalidated(&err) {
                            invalidated = true;
                            break;
                        }
                        let _ = opened.audio_client.stop_stream();
                        return Err(map_wasapi_err(err));
                    }
                };

                if frames_read == 0 {
                    break;
                }

                shared.capture_callbacks.fetch_add(1, Ordering::Relaxed);
                if info.flags.silent {
                    shared.capture_silent_flags.fetch_add(1, Ordering::Relaxed);
                }

                let discontinuity =
                    need_reanchor || info.flags.data_discontinuity || info.flags.timestamp_error;
                need_reanchor = false;

                let valid_bytes = (frames_read as usize) * opened.bytes_per_frame;
                let pcm_slice: &[u8] = match &opened.mode {
                    CaptureFormatMode::DirectS16Stereo48k => &raw_buf[..valid_bytes],
                    CaptureFormatMode::FallbackConvert {
                        channels,
                        sample_rate,
                        sample_type,
                        bits_per_sample,
                    } => {
                        converted_buf.clear();
                        convert_to_48k_stereo_s16le_stateful(
                            &raw_buf[..valid_bytes],
                            *channels,
                            *sample_rate,
                            *sample_type,
                            *bits_per_sample,
                            &mut resampler_state,
                            &mut converted_buf,
                        );
                        &converted_buf
                    }
                };

                if let Err(e) =
                    dispatcher.on_pcm_48k_s16le(pcm_slice, info.flags.silent, discontinuity)
                {
                    let _ = opened.audio_client.stop_stream();
                    return Err(e);
                }
            }

            if invalidated {
                break;
            }
        }

        let _ = opened.audio_client.stop_stream();
        drop(opened);

        if invalidated && !stop_flag.load(Ordering::Acquire) {
            thread::sleep(Duration::from_millis(DEVICE_RECOVERY_DELAY_MS));
        }
    }

    // Explicitly drop enumerator before ComMtaGuard calls CoUninitialize.
    drop(enumerator);
    Ok(())
}

fn open_loopback_stream(
    enumerator: &DeviceEnumerator,
    requested_device_id: Option<&str>,
    device_change_flag: &Arc<AtomicBool>,
) -> Result<OpenedStream, AudioBridgeError> {
    let device = resolve_render_device(enumerator, requested_device_id)?;
    let device_id = device.get_id().map_err(map_wasapi_err)?;
    let device_name = device
        .get_friendlyname()
        .unwrap_or_else(|_| "Audio Output".into());

    // Register IMMNotificationClient to detect default device switches or endpoint removal.
    let follow_default = requested_device_id.is_none();
    let watched_id = device_id.clone();
    let mut callbacks = DeviceEventCallbacks::new();
    let flag_default = device_change_flag.clone();
    callbacks.set_default_device_callback(move |direction, _role, _new_id| {
        if follow_default && direction == Direction::Render {
            flag_default.store(true, Ordering::Release);
        }
    });
    let flag_removed = device_change_flag.clone();
    let watched_removed = watched_id.clone();
    callbacks.set_device_removed_callback(move |removed_id| {
        if removed_id == watched_removed {
            flag_removed.store(true, Ordering::Release);
        }
    });
    let flag_state = device_change_flag.clone();
    callbacks.set_device_state_callback(move |changed_id, new_state| {
        if changed_id == watched_id && new_state != wasapi::DeviceState::Active {
            flag_state.store(true, Ordering::Release);
        }
    });
    let notification_reg = enumerator.register_notification_callback(callbacks).ok();

    let mut audio_client = device.get_iaudioclient().map_err(map_wasapi_err)?;
    let mix_info = audio_client
        .get_mixformat()
        .ok()
        .map(|f| {
            format!(
                "{}ch_{}Hz_{:?}_{}b_align{}",
                f.get_nchannels(),
                f.get_samplespersec(),
                f.get_subformat().ok(),
                f.get_bitspersample(),
                f.get_blockalign()
            )
        })
        .unwrap_or_else(|| "unknown".into());
    let (def_period, min_period) = audio_client
        .get_device_period()
        .unwrap_or((100_000, 100_000));
    let buffer_duration_hns = def_period.max(FALLBACK_BUFFER_DURATION_HNS);

    // Primary path: IAudioClient::Initialize with
    // LOOPBACK | EVENTCALLBACK | AUTOCONVERTPCM | SRC_DEFAULT_QUALITY targeting 48 kHz stereo S16LE.
    let target_format = WaveFormat::new(
        16,
        16,
        SampleType::Int,
        SAMPLE_RATE_HZ as usize,
        2,
        Some(SPEAKER_FRONT_LEFT | SPEAKER_FRONT_RIGHT),
    );
    let stream_mode = StreamMode::EventsShared {
        autoconvert: true,
        buffer_duration_hns,
    };

    let (audio_client, bytes_per_frame, mode, format_summary) = match audio_client.initialize_client(
        &target_format,
        Direction::Capture,
        stream_mode,
        None,
    ) {
        Ok(()) => (
            audio_client,
            target_format.get_blockalign() as usize,
            CaptureFormatMode::DirectS16Stereo48k,
            "direct_48k_s16_2ch".to_string(),
        ),
        Err(first_err) => {
            // Fallback path: driver rejected autoconversion (common on 5.1/7.1 WAVEFORMATEXTENSIBLE).
            // Re-activate a fresh IAudioClient and capture in mix format (or 48 kHz float mix channels),
            // then downmix explicitly to stereo S16LE.
            eprintln!(
                "[AudioBridge/Rust] WASAPI autoconvert rejected ({first_err}); using fallback mix format"
            );
            log::warn!(
                "audio_bridge: WASAPI autoconvert to 48k stereo S16LE rejected ({first_err}); falling back to mix format + explicit downmix"
            );
            drop(audio_client);
            let mut fallback_client = device.get_iaudioclient().map_err(map_wasapi_err)?;
            let mix_fmt = fallback_client.get_mixformat().map_err(map_wasapi_err)?;
            let fallback_mode = StreamMode::EventsShared {
                autoconvert: false,
                buffer_duration_hns,
            };
            fallback_client
                .initialize_client(&mix_fmt, Direction::Capture, fallback_mode, None)
                .map_err(map_wasapi_err)?;
            let channels = mix_fmt.get_nchannels() as usize;
            let sample_rate = mix_fmt.get_samplespersec();
            let sample_type = mix_fmt.get_subformat().unwrap_or(SampleType::Float);
            let bits_per_sample = mix_fmt.get_bitspersample();
            let block_align = mix_fmt.get_blockalign() as usize;
            let summary = format!(
                "fallback_{channels}ch_{sample_rate}Hz_{sample_type:?}_{bits_per_sample}b"
            );
            (
                fallback_client,
                block_align,
                CaptureFormatMode::FallbackConvert {
                    channels,
                    sample_rate,
                    sample_type,
                    bits_per_sample,
                },
                summary,
            )
        }
    };

    let event_handle = audio_client.set_get_eventhandle().map_err(map_wasapi_err)?;
    let capture_client = audio_client
        .get_audiocaptureclient()
        .map_err(map_wasapi_err)?;

    let def_period_ms = (def_period as f64) / 10_000.0;
    let min_period_ms = (min_period as f64) / 10_000.0;
    let buffer_frames = audio_client
        .get_buffer_size()
        .map(|frames| frames.to_string())
        .unwrap_or_else(|_| "n/a".into());
    let stream_latency_ms = audio_client
        .get_stream_latency()
        .map(|hns| format!("{:.2}ms", (hns as f64) / 10_000.0))
        .unwrap_or_else(|_| "n/a".into());

    eprintln!(
        "[AudioBridge/Rust] WASAPI opened dev='{device_name}' id='{device_id}' mix={mix_info} mode={format_summary} def_period={def_period_ms:.2}ms min_period={min_period_ms:.2}ms buf_frames={buffer_frames} stream_latency={stream_latency_ms}"
    );

    Ok(OpenedStream {
        audio_client,
        capture_client,
        event_handle,
        bytes_per_frame,
        mode,
        format_summary,
        device_id,
        device_name,
        _notification_reg: notification_reg,
    })
}

fn resolve_render_device(
    enumerator: &DeviceEnumerator,
    requested_device_id: Option<&str>,
) -> Result<Device, AudioBridgeError> {
    if let Some(id) = requested_device_id
        && !id.is_empty()
        && let Ok(dev) = enumerator.get_device(id)
        && dev.get_state().ok() == Some(wasapi::DeviceState::Active)
    {
        return Ok(dev);
    }
    enumerator
        .get_default_device(Direction::Render)
        .map_err(map_wasapi_err)
}

fn is_device_invalidated(err: &WasapiError) -> bool {
    match err {
        WasapiError::Windows(win_err) => {
            let code = win_err.code();
            code == AUDCLNT_E_DEVICE_INVALIDATED || code == AUDCLNT_E_SERVICE_NOT_RUNNING
        }
        _ => false,
    }
}

fn map_wasapi_err(err: WasapiError) -> AudioBridgeError {
    AudioBridgeError::CaptureError(err.to_string())
}

#[derive(Default)]
pub(crate) struct FallbackResamplerState {
    pub phase: f64,
    pub last_frame: [f32; 2],
    pub has_last: bool,
}

impl FallbackResamplerState {
    pub fn reset(&mut self) {
        self.phase = 0.0;
        self.last_frame = [0.0, 0.0];
        self.has_last = false;
    }
}

/// Converts arbitrary PCM/Float multichannel capture frames into 48 kHz stereo S16LE.
#[cfg_attr(not(test), allow(dead_code))]
pub(crate) fn convert_to_48k_stereo_s16le(
    input: &[u8],
    channels: usize,
    sample_rate: u32,
    sample_type: SampleType,
    bits_per_sample: u16,
    out: &mut Vec<u8>,
) {
    let mut state = FallbackResamplerState::default();
    convert_to_48k_stereo_s16le_stateful(
        input,
        channels,
        sample_rate,
        sample_type,
        bits_per_sample,
        &mut state,
        out,
    );
}

/// Phase-continuous multichannel-to-48kHz stereo S16LE converter across callback boundaries.
pub(crate) fn convert_to_48k_stereo_s16le_stateful(
    input: &[u8],
    channels: usize,
    sample_rate: u32,
    sample_type: SampleType,
    bits_per_sample: u16,
    state: &mut FallbackResamplerState,
    out: &mut Vec<u8>,
) {
    if channels == 0 || bits_per_sample == 0 {
        return;
    }
    let bytes_per_sample = (bits_per_sample as usize) / 8;
    if bytes_per_sample == 0 {
        return;
    }
    let frame_bytes = channels * bytes_per_sample;
    let frame_count = input.len() / frame_bytes;
    if frame_count == 0 {
        return;
    }

    // Step 1: decode & downmix each frame to normalized stereo f32 [-1.0, 1.0].
    let mut stereo_f32: Vec<[f32; 2]> = Vec::with_capacity(frame_count);
    let mut ch_buf = [0.0f32; 16];
    let used_ch = channels.min(ch_buf.len());

    for f in 0..frame_count {
        let base = f * frame_bytes;
        for c in 0..used_ch {
            let off = base + c * bytes_per_sample;
            ch_buf[c] = decode_sample_f32(&input[off..off + bytes_per_sample], sample_type);
        }
        stereo_f32.push(downmix_frame_to_stereo(&ch_buf[..used_ch]));
    }

    // Step 2: phase-continuous linear resample to 48 kHz if fallback mix format rate differs.
    if sample_rate == SAMPLE_RATE_HZ || sample_rate == 0 {
        out.reserve(stereo_f32.len() * 4);
        for &[l, r] in &stereo_f32 {
            out.extend_from_slice(&f32_to_i16(l).to_le_bytes());
            out.extend_from_slice(&f32_to_i16(r).to_le_bytes());
        }
        state.last_frame = stereo_f32[stereo_f32.len() - 1];
        state.has_last = true;
    } else {
        let step = (sample_rate as f64) / (SAMPLE_RATE_HZ as f64);
        let len = stereo_f32.len();
        let len_f = len as f64;
        let est_out = (((len_f - state.phase) / step).ceil().max(0.0) as usize) + 2;
        out.reserve(est_out * 4);

        let mut pos = state.phase;
        let prev = if state.has_last {
            state.last_frame
        } else {
            stereo_f32[0]
        };

        while pos < len_f {
            let (s0, s1, frac) = if pos < 0.0 {
                (prev, stereo_f32[0], (pos + 1.0).clamp(0.0, 1.0) as f32)
            } else {
                let idx = pos as usize;
                if idx + 1 < len {
                    (stereo_f32[idx], stereo_f32[idx + 1], (pos - idx as f64) as f32)
                } else {
                    (stereo_f32[len - 1], stereo_f32[len - 1], 0.0)
                }
            };
            let l = s0[0] + (s1[0] - s0[0]) * frac;
            let r = s0[1] + (s1[1] - s0[1]) * frac;
            out.extend_from_slice(&f32_to_i16(l).to_le_bytes());
            out.extend_from_slice(&f32_to_i16(r).to_le_bytes());
            pos += step;
        }
        state.phase = pos - len_f;
        state.last_frame = stereo_f32[len - 1];
        state.has_last = true;
    }
}

fn decode_sample_f32(bytes: &[u8], sample_type: SampleType) -> f32 {
    match (sample_type, bytes.len()) {
        (SampleType::Float, 4) => f32::from_le_bytes([bytes[0], bytes[1], bytes[2], bytes[3]]),
        (SampleType::Int, 2) => {
            (i16::from_le_bytes([bytes[0], bytes[1]]) as f32) / (i16::MAX as f32)
        }
        (SampleType::Int, 3) => {
            let sign = if bytes[2] & 0x80 != 0 { 0xFF } else { 0x00 };
            let val = i32::from_le_bytes([bytes[0], bytes[1], bytes[2], sign]);
            (val as f32) / 8_388_608.0
        }
        (SampleType::Int, 4) => {
            (i32::from_le_bytes([bytes[0], bytes[1], bytes[2], bytes[3]]) as f32)
                / (i32::MAX as f32)
        }
        _ => 0.0,
    }
}

/// ITU-R BS.775 stereo downmix for mono, stereo, quad, 5.1, 7.1, and generic multichannel layouts.
pub(crate) fn downmix_frame_to_stereo(ch: &[f32]) -> [f32; 2] {
    const SQRT_HALF: f32 = std::f32::consts::FRAC_1_SQRT_2;
    match ch.len() {
        0 => [0.0, 0.0],
        1 => [ch[0], ch[0]],
        2 => [ch[0], ch[1]],
        // Quad: FL, FR, BL, BR
        4 => [
            (ch[0] + SQRT_HALF * ch[2]).clamp(-1.0, 1.0),
            (ch[1] + SQRT_HALF * ch[3]).clamp(-1.0, 1.0),
        ],
        // 5.1: FL(0), FR(1), FC(2), LFE(3), BL(4), BR(5)
        6 => [
            (ch[0] + SQRT_HALF * ch[2] + SQRT_HALF * ch[4]).clamp(-1.0, 1.0),
            (ch[1] + SQRT_HALF * ch[2] + SQRT_HALF * ch[5]).clamp(-1.0, 1.0),
        ],
        // 7.1: FL(0), FR(1), FC(2), LFE(3), BL(4), BR(5), SL(6), SR(7)
        8 => [
            (ch[0] + SQRT_HALF * ch[2] + SQRT_HALF * ch[4] + SQRT_HALF * ch[6]).clamp(-1.0, 1.0),
            (ch[1] + SQRT_HALF * ch[2] + SQRT_HALF * ch[5] + SQRT_HALF * ch[7]).clamp(-1.0, 1.0),
        ],
        n => {
            let mut l = 0.0f32;
            let mut r = 0.0f32;
            let mut lc = 0.0f32;
            let mut rc = 0.0f32;
            for (i, &s) in ch.iter().enumerate() {
                if i % 2 == 0 {
                    l += s;
                    lc += 1.0;
                } else {
                    r += s;
                    rc += 1.0;
                }
            }
            let _ = n;
            [
                (l / lc.max(1.0)).clamp(-1.0, 1.0),
                (r / rc.max(1.0)).clamp(-1.0, 1.0),
            ]
        }
    }
}

fn f32_to_i16(sample: f32) -> i16 {
    (sample.clamp(-1.0, 1.0) * (i16::MAX as f32)).round() as i16
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn detects_virtual_cable_names() {
        assert!(is_virtual_cable_name("CABLE Input (VB-Audio Virtual Cable)"));
        assert!(is_virtual_cable_name("VoiceMeeter Input (VB-Audio VoiceMeeter VAIO)"));
        assert!(is_virtual_cable_name("Line 1 (Virtual Audio Cable)"));
        assert!(!is_virtual_cable_name("Speakers (Realtek(R) Audio)"));
        assert!(!is_virtual_cable_name("Headphones (Sony WH-1000XM5)"));
    }

    #[test]
    fn downmix_5point1_and_mono_to_stereo() {
        let mono = downmix_frame_to_stereo(&[0.5]);
        assert_eq!(mono, [0.5, 0.5]);

        // 5.1 with center channel only should distribute equally to L and R at -3 dB.
        let center_only = downmix_frame_to_stereo(&[0.0, 0.0, 1.0, 0.0, 0.0, 0.0]);
        assert!((center_only[0] - std::f32::consts::FRAC_1_SQRT_2).abs() < 1e-5);
        assert!((center_only[1] - std::f32::consts::FRAC_1_SQRT_2).abs() < 1e-5);

        // Float32 6ch -> stereo S16LE conversion.
        let mut raw = Vec::new();
        for s in [0.5f32, -0.5, 0.0, 0.0, 0.0, 0.0] {
            raw.extend_from_slice(&s.to_le_bytes());
        }
        let mut out = Vec::new();
        convert_to_48k_stereo_s16le(&raw, 6, 48_000, SampleType::Float, 32, &mut out);
        assert_eq!(out.len(), 4);
        let l = i16::from_le_bytes([out[0], out[1]]);
        let r = i16::from_le_bytes([out[2], out[3]]);
        assert!((l as i32 - 16384).abs() <= 2);
        assert!((r as i32 + 16384).abs() <= 2);
    }

    #[test]
    fn mmcss_pro_audio_guard_enters_and_reverts_cleanly() {
        let handle = thread::spawn(|| {
            let guard = MmcssProAudioGuard::enter();
            drop(guard);
        });
        handle.join().unwrap();
    }
}
