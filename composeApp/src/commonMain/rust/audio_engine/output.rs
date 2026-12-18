//! cpal output devices and stream construction for the desktop audio engine.

use std::sync::Arc;

use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};
use cpal::{FromSample, SampleFormat, SizedSample, Stream, StreamConfig};

use super::engine::Shared;

pub struct OutputDeviceInfo {
    pub id: String,
    pub name: String,
}

pub struct BuiltStream {
    pub stream: Stream,
    pub device_id: Option<String>,
}

fn device_key(host_name: &str, device_name: &str) -> String {
    format!("{host_name}:::{device_name}")
}

/// All output devices on every host cpal knows, with stable-ish ids for settings/EQ profiles.
pub fn list_output_devices() -> Vec<OutputDeviceInfo> {
    let mut result: Vec<OutputDeviceInfo> = Vec::new();
    for host_id in cpal::available_hosts() {
        let Ok(host) = cpal::host_from_id(host_id) else {
            continue;
        };
        let Ok(devices) = host.output_devices() else {
            continue;
        };
        for device in devices {
            let Ok(name) = device.name() else {
                continue;
            };
            if name.trim().is_empty() {
                continue;
            }
            let id = device_key(host_id.name(), &name);
            if !result.iter().any(|d| d.id == id) {
                result.push(OutputDeviceInfo {
                    id,
                    name,
                });
            }
        }
    }
    result
}

fn find_device(device_id: Option<&str>) -> Result<(cpal::Device, Option<String>), String> {
    if let Some(wanted) = device_id {
        for host_id in cpal::available_hosts() {
            let Ok(host) = cpal::host_from_id(host_id) else {
                continue;
            };
            let Ok(devices) = host.output_devices() else {
                continue;
            };
            for device in devices {
                let Ok(name) = device.name() else {
                    continue;
                };
                if device_key(host_id.name(), &name) == wanted {
                    return Ok((device, Some(wanted.to_string())));
                }
            }
        }
        return Err(format!("Audio output device not found: {wanted}"));
    }
    let host = cpal::default_host();
    let host_name = host.id().name();
    let device = host
        .default_output_device()
        .ok_or_else(|| "No default audio output device".to_string())?;
    let name = device.name().unwrap_or_else(|_| "default".to_string());
    Ok((device, Some(device_key(host_name, &name))))
}

/// Builds and starts a stream on [device_id] (or the system default for `None`).
/// The stream callback renders through [Shared::render_stereo].
pub fn build_output_stream(device_id: Option<&str>, shared: &Arc<Shared>) -> Result<BuiltStream, String> {
    let (device, resolved_id) = find_device(device_id)?;
    let supported = device
        .default_output_config()
        .map_err(|e| format!("No default output config: {e}"))?;
    let sample_format = supported.sample_format();
    let config: StreamConfig = supported.config();
    let sample_rate = config.sample_rate.0;
    let channels = config.channels as usize;
    if channels == 0 {
        return Err("Audio device reports zero channels".into());
    }
    shared.set_output_sample_rate(sample_rate);

    let stream = match sample_format {
        SampleFormat::F32 => build_typed::<f32>(&device, &config, Arc::clone(shared)),
        SampleFormat::I16 => build_typed::<i16>(&device, &config, Arc::clone(shared)),
        SampleFormat::U16 => build_typed::<u16>(&device, &config, Arc::clone(shared)),
        SampleFormat::I32 => build_typed::<i32>(&device, &config, Arc::clone(shared)),
        SampleFormat::F64 => build_typed::<f64>(&device, &config, Arc::clone(shared)),
        other => Err(format!("Unsupported output sample format: {other:?}")),
    }?;

    stream.play().map_err(|e| format!("Cannot start audio stream: {e}"))?;
    Ok(BuiltStream {
        stream,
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
            config,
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
