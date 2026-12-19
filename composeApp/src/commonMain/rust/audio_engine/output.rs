//! cpal output devices and stream construction for the desktop audio engine.

use std::sync::Arc;

use cpal::traits::{DeviceTrait, HostTrait};
use cpal::{BufferSize, FromSample, SampleFormat, SizedSample, Stream, StreamConfig, I24, U24};

use super::engine::Shared;

pub struct OutputDeviceInfo {
    pub id: String,
    pub name: String,
}

pub struct BuiltStream {
    pub stream: Stream,
    pub sample_rate: u32,
    pub device_id: Option<String>,
    pub stream_id: u64,
}

fn device_stable_id(device: &cpal::Device) -> Option<String> {
    device.id().ok().map(|id| id.id().to_string())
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
            return Err(format!("Cannot enumerate audio output devices: {wanted}"));
        };
        for device in devices {
            let Ok(id) = device.id() else {
                continue;
            };
            if id.id() == wanted || id.to_string() == wanted {
                return Ok((device, Some(id.id().to_string())));
            }
        }
        return Err(format!("Audio output device not found: {wanted}"));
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
                    stream,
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
        eprintln!("[audio-engine] output stream error: {err}");
        error_shared.report_stream_error(stream_id);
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
