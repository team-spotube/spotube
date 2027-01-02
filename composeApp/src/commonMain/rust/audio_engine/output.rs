//! cpal output devices and stream construction for the desktop audio engine.

use std::sync::Arc;

use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};
use cpal::{BufferSize, FromSample, SampleFormat, SizedSample, Stream, StreamConfig, I24, U24};

use super::engine::Shared;

pub struct OutputDeviceInfo {
    pub id: String,
    pub name: String,
}

/// Active desktop output stream. On Linux PulseAudio/PipeWire, the "System default" stream is
/// opened directly with `sink_index = None` / `sink_name = None` so the sound server routes and
/// migrates it automatically whenever the user changes the OS default output (cpal's PulseAudio
/// backend pins streams to a fixed `sink_index`). WASAPI and CoreAudio already follow the OS
/// default natively inside cpal.
pub enum OutputStream {
    Cpal(Stream),
    #[cfg(target_os = "linux")]
    PulseDefault(PulseDefaultStream),
}

impl OutputStream {
    pub fn play(&self) -> Result<(), String> {
        match self {
            Self::Cpal(stream) => stream.play().map_err(|e| e.to_string()),
            #[cfg(target_os = "linux")]
            Self::PulseDefault(stream) => stream.play(),
        }
    }
}

pub struct BuiltStream {
    pub stream: OutputStream,
    pub sample_rate: u32,
    pub device_id: Option<String>,
    pub stream_id: u64,
}

fn device_stable_id(device: &cpal::Device) -> Option<String> {
    device.id().ok().map(|id| id.id().to_string())
}

/// Stable id of [host]'s current default output device, if any.
pub fn default_output_device_id(host: &cpal::Host) -> Option<String> {
    host.default_output_device()
        .as_ref()
        .and_then(device_stable_id)
}

/// All output devices on [host] (PulseAudio/PipeWire when available on Linux, otherwise ALSA;
/// WASAPI on Windows, Core Audio on macOS), with stable ids for settings/EQ profiles.
pub fn list_output_devices(host: &cpal::Host) -> Vec<OutputDeviceInfo> {
    let Ok(devices) = host.output_devices() else {
        return Vec::new();
    };
    let mut result: Vec<OutputDeviceInfo> = Vec::new();
    for device in devices {
        let Some(id) = device_stable_id(&device) else {
            continue;
        };
        let name = device
            .description()
            .map(|desc| desc.name().to_string())
            .ok()
            .filter(|name| !name.trim().is_empty())
            .unwrap_or_else(|| id.clone());
        if !result.iter().any(|d| d.id == id) {
            result.push(OutputDeviceInfo { id, name });
        }
    }
    result
}

fn find_device(
    host: &cpal::Host,
    device_id: Option<&str>,
) -> Result<(cpal::Device, Option<String>), String> {
    if let Some(wanted) = device_id {
        let Ok(devices) = host.output_devices() else {
            return Err("Cannot enumerate audio output devices".to_string());
        };
        for device in devices {
            let Ok(id) = device.id() else {
                continue;
            };
            if id.id() == wanted || id.to_string() == wanted {
                return Ok((device, Some(id.id().to_string())));
            }
        }
        return Err("Audio output device not found".to_string());
    }
    let device = host
        .default_output_device()
        .ok_or_else(|| "No default audio output device".to_string())?;
    let resolved_id = device_stable_id(&device);
    Ok((device, resolved_id))
}

fn supported_format(format: SampleFormat) -> bool {
    matches!(
        format,
        SampleFormat::F32
            | SampleFormat::F64
            | SampleFormat::I8
            | SampleFormat::U8
            | SampleFormat::I16
            | SampleFormat::U16
            | SampleFormat::I24
            | SampleFormat::U24
            | SampleFormat::I32
            | SampleFormat::U32
            | SampleFormat::I64
            | SampleFormat::U64
    )
}

fn prepare_config(host: &cpal::Host, mut config: StreamConfig) -> StreamConfig {
    // cpal's default is BufferSize::Default, which leaves PulseAudio/PipeWire using its ~2 s
    // default playback buffer: play/pause/seek changes queue behind roughly two seconds of
    // already-submitted audio/silence. A fixed 1024-frame period (~21 ms at 48 kHz) makes control
    // changes audible promptly while giving the mixer a reasonable callback size. Other hosts
    // already use short defaults, so leave them untouched.
    if host.id().name() == "PulseAudio" {
        config.buffer_size = BufferSize::Fixed(1024);
    }
    config
}

fn build_with_format(
    device: &cpal::Device,
    config: &StreamConfig,
    format: SampleFormat,
    shared: &Arc<Shared>,
    stream_id: u64,
) -> Result<Stream, String> {
    match format {
        SampleFormat::F32 => build_typed::<f32>(device, config, Arc::clone(shared), stream_id),
        SampleFormat::I16 => build_typed::<i16>(device, config, Arc::clone(shared), stream_id),
        SampleFormat::U16 => build_typed::<u16>(device, config, Arc::clone(shared), stream_id),
        SampleFormat::I32 => build_typed::<i32>(device, config, Arc::clone(shared), stream_id),
        SampleFormat::I24 => build_typed::<I24>(device, config, Arc::clone(shared), stream_id),
        SampleFormat::U24 => build_typed::<U24>(device, config, Arc::clone(shared), stream_id),
        SampleFormat::F64 => build_typed::<f64>(device, config, Arc::clone(shared), stream_id),
        SampleFormat::I8 => build_typed::<i8>(device, config, Arc::clone(shared), stream_id),
        SampleFormat::U8 => build_typed::<u8>(device, config, Arc::clone(shared), stream_id),
        SampleFormat::U32 => build_typed::<u32>(device, config, Arc::clone(shared), stream_id),
        SampleFormat::I64 => build_typed::<i64>(device, config, Arc::clone(shared), stream_id),
        SampleFormat::U64 => build_typed::<u64>(device, config, Arc::clone(shared), stream_id),
        other => Err(format!("Unsupported output sample format: {other:?}")),
    }
}

/// Builds and starts a stream on [device_id] (or the system default for `None`).
/// The stream callback renders through [Shared::render_stereo].
pub fn build_output_stream(
    host: &cpal::Host,
    device_id: Option<&str>,
    shared: &Arc<Shared>,
) -> Result<BuiltStream, String> {
    #[cfg(target_os = "linux")]
    if device_id.is_none()
        && host.id().name() == "PulseAudio"
        && let Ok(built) = build_pulse_default_stream(host, shared)
    {
        return Ok(built);
    }

    let (device, resolved_id) = find_device(host, device_id)?;
    let mut candidates: Vec<(SampleFormat, StreamConfig)> = Vec::new();
    let mut last_err = "No default output config".to_string();
    match device.default_output_config() {
        Ok(default) => {
            let default_format = default.sample_format();
            let default_config = prepare_config(host, default.config());
            if supported_format(default_format) && default_config.channels > 0 {
                candidates.push((default_format, default_config));
            }
        }
        Err(err) => last_err = format!("No default output config: {err}"),
    }

    // Try the device's default config first when we can encode its format; otherwise (or if the
    // build fails) fall back through supported configs so a 24-bit-only sink doesn't end up on
    // the silent clock.
    if let Ok(ranges) = device.supported_output_configs() {
        let mut extras: Vec<(u8, u64, SampleFormat, StreamConfig)> = Vec::new();
        for range in ranges {
            let format = range.sample_format();
            if !supported_format(format) || range.channels() == 0 {
                continue;
            }
            let supported = range.with_max_sample_rate();
            let config = prepare_config(host, supported.config());
            let channels = config.channels as usize;
            let rank = match format {
                SampleFormat::F32 => 0,
                SampleFormat::I16 => 1,
                SampleFormat::I24 | SampleFormat::U24 => 2,
                SampleFormat::I32 | SampleFormat::U32 => 3,
                SampleFormat::F64 => 4,
                _ => 5,
            };
            let key_dupe = candidates.iter().any(|(f, c)| {
                *f == format && c.sample_rate == config.sample_rate && c.channels == config.channels
            }) || extras.iter().any(|(_, _, f, c)| {
                *f == format && c.sample_rate == config.sample_rate && c.channels == config.channels
            });
            if key_dupe {
                continue;
            }
            // Prefer stereo/multichannel over mono, and higher rates slightly.
            let layout_rank = if channels >= 2 { 0u8 } else { 1u8 };
            extras.push((
                rank + layout_rank * 8,
                config.sample_rate as u64,
                format,
                config,
            ));
        }
        extras.sort_by(|a, b| a.0.cmp(&b.0).then(b.1.cmp(&a.1)));
        for (_, _, format, config) in extras {
            candidates.push((format, config));
        }
    }

    let stream_id = shared.alloc_stream_id();
    if candidates.is_empty() && last_err == "No default output config" {
        last_err = "No supported output configuration".to_string();
    }
    for (format, config) in candidates {
        match build_with_format(&device, &config, format, shared, stream_id) {
            Ok(stream) => {
                return Ok(BuiltStream {
                    stream: OutputStream::Cpal(stream),
                    sample_rate: config.sample_rate,
                    device_id: resolved_id,
                    stream_id,
                });
            }
            Err(err) => last_err = err,
        }
    }
    Err(last_err)
}

#[cfg(target_os = "linux")]
pub struct PulseDefaultStream {
    stream: Option<pulseaudio::PlaybackStream>,
    cancelled: Arc<std::sync::atomic::AtomicBool>,
    watcher: Option<std::thread::JoinHandle<()>>,
}

#[cfg(target_os = "linux")]
impl PulseDefaultStream {
    fn play(&self) -> Result<(), String> {
        let Some(stream) = self.stream.as_ref() else {
            return Err("PulseAudio stream is closed".to_string());
        };
        block_on(stream.uncork()).map_err(|e| format!("Cannot start PulseAudio stream: {e}"))
    }
}

#[cfg(target_os = "linux")]
impl Drop for PulseDefaultStream {
    fn drop(&mut self) {
        self.cancelled
            .store(true, std::sync::atomic::Ordering::Relaxed);
        // Explicitly delete the stream on the server (the watcher thread holds an Arc clone, so
        // simply dropping `self.stream` wouldn't trigger InnerPlaybackStream::drop). Deleting it
        // causes the reactor to drop eof_tx, which wakes `source_eof` on the watcher thread.
        if let Some(stream) = self.stream.take() {
            let _ = block_on(stream.delete());
        }
        if let Some(handle) = self.watcher.take()
            && handle.thread().id() != std::thread::current().id()
        {
            let _ = handle.join();
        }
    }
}

#[cfg(target_os = "linux")]
fn block_on<F: std::future::Future>(future: F) -> F::Output {
    use std::pin::pin;
    use std::task::{Context, Poll, Wake, Waker};

    struct ThreadWaker(std::thread::Thread);
    impl Wake for ThreadWaker {
        fn wake(self: Arc<Self>) {
            self.0.unpark();
        }
        fn wake_by_ref(self: &Arc<Self>) {
            self.0.unpark();
        }
    }

    let waker = Waker::from(Arc::new(ThreadWaker(std::thread::current())));
    let mut cx = Context::from_waker(&waker);
    let mut fut = pin!(future);
    loop {
        match fut.as_mut().poll(&mut cx) {
            Poll::Ready(out) => return out,
            Poll::Pending => std::thread::park(),
        }
    }
}

#[cfg(target_os = "linux")]
fn build_pulse_default_stream(
    host: &cpal::Host,
    shared: &Arc<Shared>,
) -> Result<BuiltStream, String> {
    use pulseaudio::{protocol, AsPlaybackSource};
    use std::sync::atomic::{AtomicBool, Ordering};

    let client = pulseaudio::Client::from_env(c"Spotube")
        .map_err(|e| format!("Cannot connect to PulseAudio: {e}"))?;

    let sample_rate = host
        .default_output_device()
        .and_then(|d| d.default_output_config().ok())
        .map(|c| c.sample_rate())
        .filter(|&r| r > 0)
        .unwrap_or(48_000);

    let frame_count = 1024u32;
    let bytes_per_frame = 2u32 * 4u32;
    let period_bytes = frame_count * bytes_per_frame;
    let double_bytes = period_bytes * 2;

    let mut props = protocol::Props::new();
    props.set(protocol::Prop::MediaRole, c"music");
    props.set(protocol::Prop::ApplicationName, c"Spotube");

    let params = protocol::PlaybackStreamParams {
        sample_spec: protocol::SampleSpec {
            format: protocol::SampleFormat::Float32Le,
            channels: 2,
            sample_rate,
        },
        channel_map: protocol::ChannelMap::new([
            protocol::ChannelPosition::FrontLeft,
            protocol::ChannelPosition::FrontRight,
        ]),
        // Leaving both None tells PulseAudio / PipeWire-Pulse to route to the system default
        // sink and move this stream automatically whenever the default sink changes.
        sink_index: None,
        sink_name: None,
        buffer_attr: protocol::stream::BufferAttr {
            max_length: double_bytes,
            target_length: double_bytes,
            minimum_request_length: period_bytes,
            ..Default::default()
        },
        flags: protocol::stream::StreamFlags {
            start_corked: true,
            adjust_latency: true,
            ..Default::default()
        },
        props,
        ..Default::default()
    };

    let render_shared = Arc::clone(shared);
    let callback = move |buf: &mut [u8]| {
        let frames = buf.len() / 8;
        let mut scratch = [0.0f32; 512 * 2];
        let mut done = 0usize;
        while done < frames {
            let n = (frames - done).min(512);
            render_shared.render_stereo(&mut scratch[..n * 2], n);
            let out = &mut buf[done * 8..(done + n) * 8];
            for (i, sample) in scratch[..n * 2].iter().enumerate() {
                out[i * 4..(i + 1) * 4].copy_from_slice(&sample.to_le_bytes());
            }
            done += n;
        }
        frames * 8
    };

    let stream = block_on(client.create_playback_stream(params, callback.as_playback_source()))
        .map_err(|e| format!("Cannot create PulseAudio stream: {e}"))?;

    let actual_rate = stream.sample_spec().sample_rate;
    let stream_id = shared.alloc_stream_id();
    let cancelled = Arc::new(AtomicBool::new(false));
    let watch_cancelled = Arc::clone(&cancelled);
    let watch_shared = Arc::clone(shared);
    let watch_stream = stream.clone();
    let watcher = std::thread::Builder::new()
        .name("audio-pulse-watch".to_string())
        .spawn(move || {
            let _ = block_on(watch_stream.source_eof());
            if !watch_cancelled.load(Ordering::Relaxed) {
                watch_shared.report_stream_error(
                    stream_id,
                    cpal::Error::with_message(
                        cpal::ErrorKind::DeviceNotAvailable,
                        "PulseAudio stream disconnected",
                    ),
                );
            }
        })
        .ok();

    Ok(BuiltStream {
        stream: OutputStream::PulseDefault(PulseDefaultStream {
            stream: Some(stream),
            cancelled,
            watcher,
        }),
        sample_rate: if actual_rate > 0 {
            actual_rate
        } else {
            sample_rate
        },
        device_id: default_output_device_id(host),
        stream_id,
    })
}

fn build_typed<T>(
    device: &cpal::Device,
    config: &StreamConfig,
    shared: Arc<Shared>,
    stream_id: u64,
) -> Result<Stream, String>
where
    T: SizedSample + FromSample<f32>,
{
    let channels = config.channels as usize;
    let error_shared = Arc::clone(&shared);
    let err_fn = move |err| {
        error_shared.report_stream_error(stream_id, err);
    };
    let stream = device
        .build_output_stream(
            *config,
            move |data: &mut [T], _| {
                let frames = data.len() / channels;
                // Stack scratch: blocks are processed in 512-frame slices; no heap allocation.
                let mut scratch = [0.0f32; 512 * 2];
                let mut done = 0usize;
                while done < frames {
                    let n = (frames - done).min(512);
                    shared.render_stereo(&mut scratch[..n * 2], n);
                    match channels {
                        1 => {
                            for i in 0..n {
                                let mono = (scratch[i * 2] + scratch[i * 2 + 1]) * 0.5;
                                data[done + i] = T::from_sample(mono);
                            }
                        }
                        2 => {
                            for i in 0..n {
                                let base = (done + i) * 2;
                                data[base] = T::from_sample(scratch[i * 2]);
                                data[base + 1] = T::from_sample(scratch[i * 2 + 1]);
                            }
                        }
                        c => {
                            for i in 0..n {
                                let base = (done + i) * c;
                                data[base] = T::from_sample(scratch[i * 2]);
                                data[base + 1] = T::from_sample(scratch[i * 2 + 1]);
                                for k in 2..c {
                                    data[base + k] = T::from_sample(0.0);
                                }
                            }
                        }
                    }
                    done += n;
                }
            },
            err_fn,
            None,
        )
        .map_err(|e| format!("Cannot build audio stream: {e}"))?;
    Ok(stream)
}

/// Rough kind for the output picker's icon (mirrors the heuristic the vlcj player used).
pub fn output_kind(id: &str, name: &str) -> &'static str {
    let text = format!("{id} {name}").to_lowercase();
    if text.contains("bluez") || text.contains("bluetooth") {
        "bluetooth"
    } else if text.contains("hdmi") || text.contains("displayport") {
        "hdmi"
    } else if text.contains("usb") {
        "usb"
    } else if text.contains("headphone") || text.contains("headset") {
        "wired"
    } else if text.contains("speaker") || text.contains("analog") || text.contains("built-in") {
        "speaker"
    } else {
        "other"
    }
}
