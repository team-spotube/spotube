use std::cell::RefCell;
use std::fs;
use std::path::{Path, PathBuf};
use std::rc::Rc;
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::thread;
use std::time::{Duration, Instant};

use libpulse_binding as pulse;
use pulse::callbacks::ListResult;
use pulse::context::{Context, FlagSet as ContextFlagSet, State as ContextState};
use pulse::def;
use pulse::mainloop::standard::{IterateResult, Mainloop};
use pulse::operation::State as OpState;
use pulse::proplist::Proplist;
use pulse::sample::{Format, Spec};
use pulse::stream::{FlagSet as StreamFlagSet, PeekResult, State as StreamState, Stream};
use pulse::time::MicroSeconds;
use rubato::{
    Resampler, SincFixedIn, SincInterpolationParameters, SincInterpolationType, WindowFunction,
};
use serde::{Deserialize, Serialize};

use super::packet::SAMPLE_RATE_HZ;
use super::sender::{PacketTransport, PcmFrameDispatcher, SenderSharedState};
use super::{AudioBridgeError, AudioBridgeSenderConfig, AudioOutputEndpoint};

pub const VIRTUAL_SINK_NAME: &str = "spotube_audio_bridge_null";
const VIRTUAL_SINK_DESCRIPTION: &str = "Spotube_Audio_Bridge";
const TARGET_FRAG_USEC: u64 = 5_000; // 5 ms low-latency fragsize (within 5_000..10_000 us)
const SILENCE_TIMEOUT_MS: u32 = 15;
/// 96 samples at 44.1 kHz (~2.17 ms) + 32-sample sinc half-length (~0.72 ms) <= 3 ms total budget.
const RESAMPLER_CHUNK_FRAMES: usize = 96;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct VirtualSinkState {
    previous_default_sink: Option<String>,
    sink_name: String,
    module_index: Option<u32>,
}

#[derive(Debug, Clone)]
struct SinkSummary {
    index: u32,
    name: String,
    description: String,
    monitor_source: String,
    sample_rate: u32,
    owner_module: Option<u32>,
}

#[derive(Debug, Clone)]
struct SinkInputSummary {
    index: u32,
    sink_index: u32,
    pinned: bool,
}

pub(crate) fn is_supported() -> bool {
    true
}

struct PulseSession {
    mainloop: Rc<RefCell<Mainloop>>,
    context: Rc<RefCell<Context>>,
}

impl PulseSession {
    fn connect(app_name: &str) -> Result<Self, AudioBridgeError> {
        let mut proplist = Proplist::new().ok_or_else(|| {
            AudioBridgeError::CaptureError("Failed to allocate PulseAudio proplist".into())
        })?;
        let _ = proplist.set_str(pulse::proplist::properties::APPLICATION_NAME, app_name);

        let mainloop = Rc::new(RefCell::new(Mainloop::new().ok_or_else(|| {
            AudioBridgeError::CaptureError("Failed to create PulseAudio mainloop".into())
        })?));

        let context = Rc::new(RefCell::new(
            Context::new_with_proplist(&*mainloop.borrow(), app_name, &proplist).ok_or_else(
                || AudioBridgeError::CaptureError("Failed to create PulseAudio context".into()),
            )?,
        ));

        context
            .borrow_mut()
            .connect(None, ContextFlagSet::NOFLAGS, None)
            .map_err(|e| {
                AudioBridgeError::CaptureError(format!("PulseAudio context connect failed: {e}"))
            })?;

        loop {
            match mainloop.borrow_mut().iterate(true) {
                IterateResult::Quit(_) | IterateResult::Err(_) => {
                    return Err(AudioBridgeError::CaptureError(
                        "PulseAudio mainloop failed while connecting".into(),
                    ));
                }
                IterateResult::Success(_) => {}
            }
            match context.borrow().get_state() {
                ContextState::Ready => break,
                ContextState::Failed | ContextState::Terminated => {
                    return Err(AudioBridgeError::CaptureError(
                        "PulseAudio server connection failed".into(),
                    ));
                }
                _ => {}
            }
        }

        Ok(Self { mainloop, context })
    }

    fn wait_op<T: ?Sized>(&self, op: pulse::operation::Operation<T>) -> Result<(), AudioBridgeError> {
        while op.get_state() == OpState::Running {
            match self.mainloop.borrow_mut().iterate(true) {
                IterateResult::Quit(_) | IterateResult::Err(_) => {
                    return Err(AudioBridgeError::CaptureError(
                        "PulseAudio mainloop error waiting for operation".into(),
                    ));
                }
                IterateResult::Success(_) => {}
            }
        }
        Ok(())
    }

    fn get_default_sink_name(&self) -> Result<Option<String>, AudioBridgeError> {
        let result: Rc<RefCell<Option<String>>> = Rc::new(RefCell::new(None));
        let res_clone = result.clone();
        let introspector = self.context.borrow().introspect();
        let op = introspector.get_server_info(move |info| {
            *res_clone.borrow_mut() = info.default_sink_name.as_ref().map(|s| s.to_string());
        });
        self.wait_op(op)?;
        Ok(result.borrow().clone())
    }

    fn list_sinks(&self) -> Result<Vec<SinkSummary>, AudioBridgeError> {
        let sinks: Rc<RefCell<Vec<SinkSummary>>> = Rc::new(RefCell::new(Vec::new()));
        let sinks_clone = sinks.clone();
        let introspector = self.context.borrow().introspect();
        let op = introspector.get_sink_info_list(move |list_res| {
            if let ListResult::Item(info) = list_res {
                let Some(name) = info.name.as_ref().map(|n| n.to_string()) else {
                    return;
                };
                let description = info
                    .description
                    .as_ref()
                    .map(|d| d.to_string())
                    .unwrap_or_else(|| name.clone());
                let monitor_source = info
                    .monitor_source_name
                    .as_ref()
                    .map(|m| m.to_string())
                    .unwrap_or_else(|| format!("{name}.monitor"));
                sinks_clone.borrow_mut().push(SinkSummary {
                    index: info.index,
                    name,
                    description,
                    monitor_source,
                    sample_rate: info.sample_spec.rate,
                    owner_module: info.owner_module,
                });
            }
        });
        self.wait_op(op)?;
        Ok(sinks.borrow().clone())
    }

    fn list_sink_inputs(&self) -> Result<Vec<SinkInputSummary>, AudioBridgeError> {
        let inputs: Rc<RefCell<Vec<SinkInputSummary>>> = Rc::new(RefCell::new(Vec::new()));
        let inputs_clone = inputs.clone();
        let introspector = self.context.borrow().introspect();
        let op = introspector.get_sink_input_info_list(move |list_res| {
            if let ListResult::Item(info) = list_res {
                let dont_move_node = info
                    .proplist
                    .get_str("node.dont-move")
                    .map(|v| v == "true" || v == "1")
                    .unwrap_or(false);
                let dont_move_stream = info
                    .proplist
                    .get_str("stream.dont-move")
                    .map(|v| v == "true" || v == "1")
                    .unwrap_or(false);
                inputs_clone.borrow_mut().push(SinkInputSummary {
                    index: info.index,
                    sink_index: info.sink,
                    pinned: dont_move_node || dont_move_stream,
                });
            }
        });
        self.wait_op(op)?;
        Ok(inputs.borrow().clone())
    }

    fn load_null_sink(&self) -> Result<u32, AudioBridgeError> {
        let mod_idx: Rc<RefCell<Option<u32>>> = Rc::new(RefCell::new(None));
        let idx_clone = mod_idx.clone();
        let mut introspector = self.context.borrow().introspect();
        let args = format!(
            "sink_name={VIRTUAL_SINK_NAME} sink_properties=device.description={VIRTUAL_SINK_DESCRIPTION}"
        );
        let op = introspector.load_module("module-null-sink", &args, move |idx| {
            *idx_clone.borrow_mut() = Some(idx);
        });
        self.wait_op(op)?;

        match *mod_idx.borrow() {
            Some(idx) if idx != def::INVALID_INDEX => Ok(idx),
            _ => Err(AudioBridgeError::VirtualSinkDenied(
                "module-null-sink could not be loaded (Flatpak sandbox or PipeWire/PulseAudio policy denied it)".into(),
            )),
        }
    }

    fn unload_module(&self, module_index: u32) -> Result<bool, AudioBridgeError> {
        let ok: Rc<RefCell<bool>> = Rc::new(RefCell::new(false));
        let ok_clone = ok.clone();
        let mut introspector = self.context.borrow().introspect();
        let op = introspector.unload_module(module_index, move |success| {
            *ok_clone.borrow_mut() = success;
        });
        self.wait_op(op)?;
        Ok(*ok.borrow())
    }

    fn set_default_sink(&self, sink_name: &str) -> Result<(), AudioBridgeError> {
        let ok: Rc<RefCell<bool>> = Rc::new(RefCell::new(false));
        let ok_clone = ok.clone();
        let op = self
            .context
            .borrow_mut()
            .set_default_sink(sink_name, move |success| {
                *ok_clone.borrow_mut() = success;
            });
        self.wait_op(op)?;
        if *ok.borrow() {
            Ok(())
        } else {
            Err(AudioBridgeError::VirtualSinkDenied(format!(
                "Failed to set default sink to '{sink_name}'"
            )))
        }
    }

    fn move_sink_input_by_name(&self, input_idx: u32, sink_name: &str) {
        let mut introspector = self.context.borrow().introspect();
        let op = introspector.move_sink_input_by_name(input_idx, sink_name, None);
        let _ = self.wait_op(op);
    }
}

impl Drop for PulseSession {
    fn drop(&mut self) {
        self.context.borrow_mut().disconnect();
    }
}

/// Persists virtual sink recovery state before mutating the system default sink, and restores
/// sink-inputs, previous default sink, and unloads the null-sink on drop.
struct VirtualSinkGuard {
    state_path: Option<PathBuf>,
    previous_default_sink: Option<String>,
    module_index: u32,
    migrated_inputs: Vec<u32>,
}

impl VirtualSinkGuard {
    fn activate(
        pulse: &PulseSession,
        state_path: Option<&str>,
    ) -> Result<Self, AudioBridgeError> {
        let previous_default_sink = pulse.get_default_sink_name()?;
        let state_path_buf = state_path.filter(|s| !s.is_empty()).map(PathBuf::from);

        // 1. Persist recovery state BEFORE switching default sink.
        if let Some(ref path) = state_path_buf {
            write_state_file(
                path,
                &VirtualSinkState {
                    previous_default_sink: previous_default_sink.clone(),
                    sink_name: VIRTUAL_SINK_NAME.into(),
                    module_index: None,
                },
            )?;
        }

        // 2. Load deterministic null-sink module (may be denied inside Flatpak sandbox).
        let module_index = pulse.load_null_sink()?;

        // Update persisted state with loaded module index.
        if let Some(ref path) = state_path_buf {
            let _ = write_state_file(
                path,
                &VirtualSinkState {
                    previous_default_sink: previous_default_sink.clone(),
                    sink_name: VIRTUAL_SINK_NAME.into(),
                    module_index: Some(module_index),
                },
            );
        }

        // 3. Switch system default sink to our virtual null-sink.
        if let Err(err) = pulse.set_default_sink(VIRTUAL_SINK_NAME) {
            let _ = pulse.unload_module(module_index);
            if let Some(ref path) = state_path_buf {
                let _ = fs::remove_file(path);
            }
            return Err(err);
        }

        // 4. Move active unpinned sink-inputs immediately so already-playing tabs migrate.
        let mut migrated_inputs = Vec::new();
        if let Ok(inputs) = pulse.list_sink_inputs() {
            for input in inputs {
                if !input.pinned {
                    pulse.move_sink_input_by_name(input.index, VIRTUAL_SINK_NAME);
                    migrated_inputs.push(input.index);
                }
            }
        }

        Ok(Self {
            state_path: state_path_buf,
            previous_default_sink,
            module_index,
            migrated_inputs,
        })
    }

    fn teardown(&mut self, pulse: &PulseSession) {
        if pulse.context.borrow().get_state() != ContextState::Ready {
            log::warn!(
                "audio_bridge: PulseAudio context not ready during virtual sink teardown; preserving recovery state file"
            );
            return;
        }

        let mut sink_index_map = None;
    if let Ok(sinks) = pulse.list_sinks() {
        sink_index_map = sinks
            .into_iter()
            .find(|s| s.name == VIRTUAL_SINK_NAME)
            .map(|s| (s.index, s.owner_module));
    }

    if let Some(ref prev_sink) = self.previous_default_sink {
        let null_sink_index = sink_index_map.map(|(idx, _)| idx);
        // Move originally migrated inputs and any inputs currently routed to the null sink back.
        if let Ok(inputs) = pulse.list_sink_inputs() {
            for input in inputs {
                let on_null_sink = null_sink_index == Some(input.sink_index);
                if (!input.pinned && on_null_sink) || self.migrated_inputs.contains(&input.index) {
                    pulse.move_sink_input_by_name(input.index, prev_sink);
                }
            }
        }
        let _ = pulse.set_default_sink(prev_sink);
    }

    // Unload by current owner_module of sink named VIRTUAL_SINK_NAME (fallback saved module_index).
    let module_to_unload = sink_index_map
        .and_then(|(_, owner)| owner)
        .unwrap_or(self.module_index);
    let _ = pulse.unload_module(module_to_unload);

        if let Some(ref path) = self.state_path {
            let _ = fs::remove_file(path);
        }
    }
}

fn write_state_file(path: &Path, state: &VirtualSinkState) -> Result<(), AudioBridgeError> {
    if let Some(parent) = path.parent() {
        let _ = fs::create_dir_all(parent);
    }
    let json = serde_json::to_string_pretty(state)
        .map_err(|e| AudioBridgeError::CaptureError(format!("State serialize failed: {e}")))?;
    fs::write(path, json)
        .map_err(|e| AudioBridgeError::CaptureError(format!("State write failed: {e}")))
}

fn read_state_file(path: &Path) -> Option<VirtualSinkState> {
    let raw = fs::read_to_string(path).ok()?;
    serde_json::from_str(&raw).ok()
}

pub(crate) fn list_output_devices() -> Result<Vec<AudioOutputEndpoint>, AudioBridgeError> {
    let pulse = PulseSession::connect("Spotube Audio Bridge")?;
    let default_sink = pulse.get_default_sink_name()?;
    let sinks = pulse.list_sinks()?;

    Ok(sinks
        .into_iter()
        .map(|s| {
            let is_default = default_sink.as_deref() == Some(s.name.as_str());
            let is_virtual = s.name == VIRTUAL_SINK_NAME
                || s.name.contains("null")
                || s.description.to_ascii_lowercase().contains("null");
            AudioOutputEndpoint {
                id: s.name,
                name: s.description,
                is_default,
                is_virtual_cable: is_virtual,
            }
        })
        .collect())
}

/// Scans for any orphan sink named `spotube_audio_bridge_null` by name (not module index),
/// moves active streams back, restores `previousDefaultSink` from the state file, and unloads it.
pub(crate) fn cleanup_orphan_virtual_sinks(state_file_path: &str) -> Result<bool, AudioBridgeError> {
    let state_path = Path::new(state_file_path);
    let saved_state = if !state_file_path.is_empty() {
        read_state_file(state_path)
    } else {
        None
    };

    let pulse = PulseSession::connect("Spotube Audio Bridge Cleanup")?;
    let sinks = pulse.list_sinks()?;
    let orphan = sinks.iter().find(|s| s.name == VIRTUAL_SINK_NAME);

    let Some(orphan_sink) = orphan else {
        if !state_file_path.is_empty() && state_path.exists() {
            let _ = fs::remove_file(state_path);
        }
        return Ok(false);
    };

    let restore_target = saved_state
        .and_then(|s| s.previous_default_sink)
        .filter(|name| name != VIRTUAL_SINK_NAME && sinks.iter().any(|s| &s.name == name))
        .or_else(|| {
            sinks
                .iter()
                .find(|s| s.name != VIRTUAL_SINK_NAME)
                .map(|s| s.name.clone())
        });

    if let Some(ref target) = restore_target {
        if let Ok(inputs) = pulse.list_sink_inputs() {
            for input in inputs {
                if !input.pinned && input.sink_index == orphan_sink.index {
                    pulse.move_sink_input_by_name(input.index, target);
                }
            }
        }
        let _ = pulse.set_default_sink(target);
    }

    if let Some(owner_module) = orphan_sink.owner_module {
        let _ = pulse.unload_module(owner_module);
    }

    if !state_file_path.is_empty() && state_path.exists() {
        let _ = fs::remove_file(state_path);
    }

    Ok(true)
}

/// Short-chunk sinc resampler (<= 3 ms latency budget) converting non-48 kHz monitor audio to 48 kHz S16LE.
pub(crate) struct LinuxResampler {
    resampler: SincFixedIn<f32>,
    in_ch: [Vec<f32>; 2],
    out_buf: Vec<Vec<f32>>,
    chunk_size: usize,
}

impl LinuxResampler {
    pub fn new(input_rate: u32) -> Result<Self, AudioBridgeError> {
        let params = SincInterpolationParameters {
            sinc_len: 64,
            f_cutoff: 0.92,
            interpolation: SincInterpolationType::Linear,
            oversampling_factor: 128,
            window: WindowFunction::BlackmanHarris2,
        };
        let ratio = (SAMPLE_RATE_HZ as f64) / (input_rate as f64);
        let resampler = SincFixedIn::<f32>::new(ratio, 1.05, params, RESAMPLER_CHUNK_FRAMES, 2)
            .map_err(|e| AudioBridgeError::CaptureError(format!("rubato init failed: {e}")))?;
        let out_buf = resampler.output_buffer_allocate(true);
        Ok(Self {
            resampler,
            in_ch: [
                Vec::with_capacity(RESAMPLER_CHUNK_FRAMES * 4),
                Vec::with_capacity(RESAMPLER_CHUNK_FRAMES * 4),
            ],
            out_buf,
            chunk_size: RESAMPLER_CHUNK_FRAMES,
        })
    }

    /// Algorithmic filter group delay in milliseconds.
    pub fn output_delay_ms(&self) -> f64 {
        (self.resampler.output_delay() as f64) * 1_000.0 / (SAMPLE_RATE_HZ as f64)
    }

    /// Pushes interleaved stereo S16LE bytes at `input_rate` and appends 48 kHz stereo S16LE bytes to `out`.
    pub fn process_s16le(&mut self, input_s16le: &[u8], out: &mut Vec<u8>) -> Result<(), AudioBridgeError> {
        for frame in input_s16le.chunks_exact(4) {
            let l = i16::from_le_bytes([frame[0], frame[1]]) as f32 / 32768.0;
            let r = i16::from_le_bytes([frame[2], frame[3]]) as f32 / 32768.0;
            self.in_ch[0].push(l);
            self.in_ch[1].push(r);
        }

        while self.in_ch[0].len() >= self.chunk_size {
            let slice_in: [&[f32]; 2] = [
                &self.in_ch[0][..self.chunk_size],
                &self.in_ch[1][..self.chunk_size],
            ];
            let (_, out_frames) = self
                .resampler
                .process_into_buffer(&slice_in, &mut self.out_buf, None)
                .map_err(|e| AudioBridgeError::CaptureError(format!("rubato process failed: {e}")))?;

            out.reserve(out_frames * 4);
            for i in 0..out_frames {
                let l = (self.out_buf[0][i].clamp(-1.0, 1.0) * 32767.0).round() as i16;
                let r = (self.out_buf[1][i].clamp(-1.0, 1.0) * 32767.0).round() as i16;
                out.extend_from_slice(&l.to_le_bytes());
                out.extend_from_slice(&r.to_le_bytes());
            }

            self.in_ch[0].drain(..self.chunk_size);
            self.in_ch[1].drain(..self.chunk_size);
        }

        Ok(())
    }
}

pub(crate) struct LinuxCaptureSession {
    pulse: PulseSession,
    virtual_sink: Option<VirtualSinkGuard>,
    monitor_source: String,
    capture_rate: u32,
}

impl Drop for LinuxCaptureSession {
    fn drop(&mut self) {
        if let Some(mut guard) = self.virtual_sink.take() {
            guard.teardown(&self.pulse);
        }
    }
}

pub(crate) fn prepare_capture(
    config: &AudioBridgeSenderConfig,
    shared: &Arc<SenderSharedState>,
) -> Result<LinuxCaptureSession, AudioBridgeError> {
    let pulse = PulseSession::connect("Spotube Audio Bridge")?;

    let virtual_sink = if config.use_virtual_sink {
        Some(VirtualSinkGuard::activate(
            &pulse,
            config.virtual_sink_state_path.as_deref(),
        )?)
    } else {
        None
    };

    let sinks = pulse.list_sinks()?;
    let target_sink_name = if virtual_sink.is_some() {
        VIRTUAL_SINK_NAME.to_string()
    } else if let Some(ref id) = config.output_device_id
        && !id.is_empty()
    {
        id.clone()
    } else {
        pulse
            .get_default_sink_name()?
            .or_else(|| sinks.first().map(|s| s.name.clone()))
            .ok_or_else(|| {
                AudioBridgeError::CaptureError("No PulseAudio/PipeWire output sink found".into())
            })?
    };

    let matched_sink = sinks.iter().find(|s| s.name == target_sink_name);
    let monitor_source = matched_sink
        .map(|s| s.monitor_source.clone())
        .unwrap_or_else(|| format!("{target_sink_name}.monitor"));
    let active_name = matched_sink
        .map(|s| s.description.clone())
        .unwrap_or_else(|| target_sink_name.clone());
    let capture_rate = matched_sink
        .map(|s| s.sample_rate)
        .filter(|&r| r >= 8_000 && r <= 384_000)
        .unwrap_or(SAMPLE_RATE_HZ);

    shared.set_active_device_name(Some(active_name));

    Ok(LinuxCaptureSession {
        pulse,
        virtual_sink,
        monitor_source,
        capture_rate,
    })
}

pub(crate) fn run_capture_loop<T: PacketTransport>(
    session: LinuxCaptureSession,
    stop_flag: &AtomicBool,
    _shared: &Arc<SenderSharedState>,
    dispatcher: &mut PcmFrameDispatcher<T>,
) -> Result<(), AudioBridgeError> {
    let spec = Spec {
        format: Format::S16le,
        channels: 2,
        rate: session.capture_rate,
    };
    if !spec.is_valid() {
        return Err(AudioBridgeError::CaptureError(format!(
            "Invalid PulseAudio sample spec at {} Hz",
            session.capture_rate
        )));
    }

    let mut resampler = if session.capture_rate != SAMPLE_RATE_HZ {
        Some(LinuxResampler::new(session.capture_rate)?)
    } else {
        None
    };

    let mut stream = Stream::new(
        &mut session.pulse.context.borrow_mut(),
        "Spotube Audio Bridge Monitor",
        &spec,
        None,
    )
    .ok_or_else(|| AudioBridgeError::CaptureError("Failed to create PulseAudio stream".into()))?;

    let fragsize = spec.usec_to_bytes(MicroSeconds(TARGET_FRAG_USEC)) as u32;
    let attr = def::BufferAttr {
        maxlength: u32::MAX,
        tlength: u32::MAX,
        prebuf: u32::MAX,
        minreq: u32::MAX,
        fragsize: fragsize.max(960),
    };

    stream
        .connect_record(
            Some(&session.monitor_source),
            Some(&attr),
            StreamFlagSet::ADJUST_LATENCY
                | StreamFlagSet::AUTO_TIMING_UPDATE
                | StreamFlagSet::INTERPOLATE_TIMING,
        )
        .map_err(|e| {
            AudioBridgeError::CaptureError(format!(
                "pa_stream_connect_record failed for '{}': {e}",
                session.monitor_source
            ))
        })?;

    let ready_deadline = Instant::now() + Duration::from_secs(5);
    while !stop_flag.load(Ordering::Acquire) {
        match session.pulse.mainloop.borrow_mut().iterate(false) {
            IterateResult::Quit(_) | IterateResult::Err(_) => {
                return Err(AudioBridgeError::CaptureError(
                    "PulseAudio mainloop error waiting for stream ready".into(),
                ));
            }
            IterateResult::Success(_) => {}
        }
        match stream.get_state() {
            StreamState::Ready => break,
            StreamState::Failed | StreamState::Terminated => {
                return Err(AudioBridgeError::CaptureError(
                    "PulseAudio monitor stream failed to become ready".into(),
                ));
            }
            _ => {}
        }
        if Instant::now() >= ready_deadline {
            return Err(AudioBridgeError::CaptureError(
                "Timed out waiting for PulseAudio monitor stream to become ready".into(),
            ));
        }
        thread::sleep(Duration::from_millis(5));
    }

    if let Ok(latency) = stream.get_latency() {
        log::info!(
            "audio_bridge: PulseAudio monitor '{}' ready (rate={} Hz, fragsize={} B, latency={:?})",
            session.monitor_source,
            session.capture_rate,
            attr.fragsize,
            latency
        );
    }

    let mut last_data = Instant::now();
    let mut resampled_buf = Vec::with_capacity(8192);

    while !stop_flag.load(Ordering::Acquire) {
        match session.pulse.mainloop.borrow_mut().iterate(false) {
            IterateResult::Quit(_) | IterateResult::Err(_) => {
                return Err(AudioBridgeError::CaptureError(
                    "PulseAudio mainloop terminated unexpectedly".into(),
                ));
            }
            IterateResult::Success(_) => {}
        }

        if stream.get_state() != StreamState::Ready {
            return Err(AudioBridgeError::CaptureError(
                "PulseAudio monitor stream disconnected".into(),
            ));
        }

        let mut got_audio = false;
        while stream.readable_size().unwrap_or(0) > 0 {
            if stop_flag.load(Ordering::Acquire) {
                break;
            }
            match stream.peek() {
                Ok(PeekResult::Empty) => break,
                Ok(PeekResult::Hole(hole_bytes)) => {
                    let _ = stream.discard();
                    let hole_ms = ((hole_bytes as u64) / 192).max(1) as u32;
                    dispatcher.on_timeout_no_audio(hole_ms)?;
                    got_audio = true;
                }
                Ok(PeekResult::Data(bytes)) => {
                    let pcm_copy = bytes.to_vec();
                    let _ = stream.discard();
                    got_audio = true;
                    last_data = Instant::now();

                    if let Some(ref mut rs) = resampler {
                        resampled_buf.clear();
                        rs.process_s16le(&pcm_copy, &mut resampled_buf)?;
                        if !resampled_buf.is_empty() {
                            dispatcher.on_pcm_48k_s16le(&resampled_buf, false, false)?;
                        }
                    } else {
                        dispatcher.on_pcm_48k_s16le(&pcm_copy, false, false)?;
                    }
                }
                Err(e) => {
                    return Err(AudioBridgeError::CaptureError(format!(
                        "PulseAudio stream peek failed: {e}"
                    )));
                }
            }
        }

        if !got_audio {
            std::thread::sleep(Duration::from_millis(2));
            if last_data.elapsed() >= Duration::from_millis(SILENCE_TIMEOUT_MS as u64) {
                last_data = Instant::now();
                dispatcher.on_timeout_no_audio(SILENCE_TIMEOUT_MS)?;
            }
        }
    }

    let _ = stream.disconnect();
    drop(stream);
    drop(session);
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rubato_44100_to_48000_meets_latency_budget_and_produces_output() {
        let mut resampler = LinuxResampler::new(44_100).unwrap();
        // Verify algorithmic delay + chunk latency stays within <= 3 ms budget.
        let delay_ms = resampler.output_delay_ms();
        let chunk_ms = (RESAMPLER_CHUNK_FRAMES as f64) * 1_000.0 / 44_100.0;
        assert!(
            delay_ms + chunk_ms <= 3.0,
            "Resampler latency {:.2} ms exceeds 3.0 ms budget",
            delay_ms + chunk_ms
        );

        // Generate 441 frames (10 ms) of 1 kHz sine wave at 44.1 kHz stereo S16LE.
        let mut input = Vec::with_capacity(441 * 4);
        for i in 0..441 {
            let t = (i as f32) / 44_100.0;
            let sample = ((2.0 * std::f32::consts::PI * 1000.0 * t).sin() * 16_000.0) as i16;
            input.extend_from_slice(&sample.to_le_bytes());
            input.extend_from_slice(&sample.to_le_bytes());
        }

        let mut output = Vec::new();
        let start = Instant::now();
        resampler.process_s16le(&input, &mut output).unwrap();
        let elapsed = start.elapsed();

        assert!(output.len() >= 384 * 4);
        assert!(
            elapsed < Duration::from_millis(10),
            "Resampling took {:?}",
            elapsed
        );
    }
}
