//! cpal output devices and stream construction for the desktop audio engine.

use std::sync::Arc;

use cpal::traits::{DeviceTrait, HostTrait};
use cpal::{BufferSize, FromSample, SampleFormat, SizedSample, Stream, StreamConfig};

use super::engine::Shared;

pub struct OutputDeviceInfo {
    pub id: String,
    pub name: String,
}

pub struct BuiltStream {
    pub stream: Stream,
    pub sample_rate: u32,
    pub device_id: Option<String>,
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

/// Builds and starts a stream on [device_id] (or the system default for `None`).
/// The stream callback renders through [Shared::render_stereo].
pub fn build_output_stream(
    host: &cpal::Host,
    device_id: Option<&str>,
    shared: &Arc<Shared>,
) -> Result<BuiltStream, String> {
    let (device, resolved_id) = find_device(host, device_id)?;
    let supported = device
        .default_output_config()
        .map_err(|e| format!("No default output config: {e}"))?;
    let sample_format = supported.sample_format();
    let mut config: StreamConfig = supported.config();
    // cpal's default is BufferSize::Default, which leaves PulseAudio/PipeWire using its ~2 s
    // default playback buffer: play/pause/seek changes queue behind roughly two seconds of
    // already-submitted audio/silence. A fixed 1024-frame period (~21 ms at 48 kHz) makes control
    // changes audible promptly while giving the mixer a reasonable callback size. Other hosts
    // already use short defaults, so leave them untouched.
    if host.id().name() == "PulseAudio" {
        config.buffer_size = BufferSize::Fixed(1024);
    }
    let sample_rate = config.sample_rate;
    let channels = config.channels as usize;
    if channels == 0 {
        return Err("Audio device reports zero channels".into());
    }

    let stream = match sample_format {
        SampleFormat::F32 => build_typed::<f32>(&device, &config, Arc::clone(shared)),
        SampleFormat::I16 => build_typed::<i16>(&device, &config, Arc::clone(shared)),
        SampleFormat::U16 => build_typed::<u16>(&device, &config, Arc::clone(shared)),
        SampleFormat::I32 => build_typed::<i32>(&device, &config, Arc::clone(shared)),
        SampleFormat::F64 => build_typed::<f64>(&device, &config, Arc::clone(shared)),
        SampleFormat::I8 => build_typed::<i8>(&device, &config, Arc::clone(shared)),
        SampleFormat::U8 => build_typed::<u8>(&device, &config, Arc::clone(shared)),
        other => Err(format!("Unsupported output sample format: {other:?}")),
    }?;

    Ok(BuiltStream {
        stream,
        sample_rate,
        device_id: resolved_id,
    })
}

fn build_typed<T>(
    device: &cpal::Device,
    config: &StreamConfig,
    shared: Arc<Shared>,
) -> Result<Stream, String>
where
    T: SizedSample + FromSample<f32>,
{
    let channels = config.channels as usize;
    let err_fn = |err| eprintln!("[audio-engine] output stream error: {err}");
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
