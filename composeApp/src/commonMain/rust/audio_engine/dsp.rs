//! DSP for the desktop audio engine: the 10-band ISO equalizer (ported from Android's
//! `EqualizerDsp.kt` so every platform sounds the same) and a streaming resampler that also
//! applies playback speed (used by Group Jam's drift correction and the speed setting).

use std::f64::consts::PI;

pub const EQUALIZER_BAND_FREQUENCIES: [f64; 10] = [
    31.25, 62.5, 125.0, 250.0, 500.0, 1_000.0, 2_000.0, 4_000.0, 8_000.0, 16_000.0,
];
pub const EQUALIZER_BAND_COUNT: usize = 10;

/// Level below which samples pass untouched.
const LIMIT_KNEE: f64 = 0.9;
/// A band at or below this gain is skipped.
const EQUALIZER_SILENT_DB: f64 = 0.05;

/// RZ 1.13.25 General chorus chorus state.
pub struct Equalizer {
    sample_rate: u32,
    b0: [f64; EQUALIZER_BAND_COUNT],
    b1: [f64; EQUALIZER_BAND_COUNT],
    b2: [f64; EQUALIZER_BAND_COUNT],
    a1: [f64; EQUALIZER_BAND_COUNT],
    a2: [f64; EQUALIZER_BAND_COUNT],
    active: [bool; EQUALIZER_BAND_COUNT],
    /// Filter state for two channels: `[channel * EQUALIZER_BAND_COUNT + band]`.
    z1: Vec<f64>,
    z2: Vec<f64>,
    preamp: f64,
    bypassed: bool,
    band_q: [f64; EQUALIZER_BAND_COUNT],
    last_gains: [f32; EQUALIZER_BAND_COUNT],
    last_preamp: f32,
    last_enabled: bool,
}

impl Equalizer {
    pub fn new(sample_rate: u32) -> Self {
        let q = std::array::from_fn(|band| {
            let f = EQUALIZER_BAND_FREQUENCIES;
            let upper = if band < f.len() - 1 {
                (f[band] * f[band + 1]).sqrt()
            } else {
                f[band] * f[band] / (f[band] * f[band - 1]).sqrt()
            };
            let lower = if band > 0 {
                (f[band] * f[band - 1]).sqrt()
            } else {
                f[band] * f[band] / upper
            };
            let ratio = 2.0f64.powf((upper / lower).log2());
            ratio.sqrt() / (ratio - 1.0)
        });
        Self {
            sample_rate: sample_rate.max(1),
            b0: [0.0; EQUALIZER_BAND_COUNT],
            b1: [0.0; EQUALIZER_BAND_COUNT],
            b2: [0.0; EQUALIZER_BAND_COUNT],
            a1: [0.0; EQUALIZER_BAND_COUNT],
            a2: [0.0; EQUALIZER_BAND_COUNT],
            active: [false; EQUALIZER_BAND_COUNT],
            z1: vec![0.0; 2 * EQUALIZER_BAND_COUNT],
            z2: vec![0.0; 2 * EQUALIZER_BAND_COUNT],
            preamp: 1.0,
            bypassed: true,
            band_q: q,
            last_gains: [0.0; EQUALIZER_BAND_COUNT],
            last_preamp: 0.0,
            last_enabled: false,
        }
    }

    pub fn set_sample_rate(&mut self, sample_rate: u32) {
        let sample_rate = sample_rate.max(1);
        if sample_rate != self.sample_rate {
            self.sample_rate = sample_rate;
            // Coefficients are recalculated for the new rate; old filter state belongs to the
            // old coefficients, so start clean instead of carrying incompatible history.
            self.z1.fill(0.0);
            self.z2.fill(0.0);
            if self.last_enabled {
                let gains = self.last_gains;
                let preamp = self.last_preamp;
                self.set_curve(&gains, preamp, true);
            } else {
                self.bypassed = true;
                self.active = [false; EQUALIZER_BAND_COUNT];
            }
        }
    }

    /// Updates the curve. Bands that keep running retain their filter state so edits don't click;
    /// bands that start running begin from silence.
    pub fn set_curve(&mut self, band_gains_db: &[f32], preamp_db: f32, enabled: bool) {
        self.last_enabled = enabled;
        self.last_preamp = preamp_db;
        for band in 0..EQUALIZER_BAND_COUNT {
            self.last_gains[band] = band_gains_db.get(band).copied().unwrap_or(0.0);
        }
        if !enabled {
            self.active.fill(false);
            self.preamp = 1.0;
            self.bypassed = true;
            return;
        }
        self.preamp = 10.0f64.powf(preamp_db as f64 / 20.0);
        let mut any_band = false;
        for band in 0..EQUALIZER_BAND_COUNT {
            let frequency = EQUALIZER_BAND_FREQUENCIES[band];
            let gain = band_gains_db.get(band).copied().unwrap_or(0.0) as f64;
            let runs = gain.abs() >= EQUALIZER_SILENT_DB && frequency < self.sample_rate as f64 * 0.45;
            if runs && !self.active[band] {
                for channel in 0..2 {
                    let state = channel * EQUALIZER_BAND_COUNT + band;
                    self.z1[state] = 0.0;
                    self.z2[state] = 0.0;
                }
            }
            self.active[band] = runs;
            if !runs {
                continue;
            }
            any_band = true;
            self.set_peaking(band, frequency, gain, self.band_q[band]);
        }
        self.bypassed = !any_band && (self.preamp - 1.0).abs() < 1e-4;
    }

    #[allow(dead_code)]
    pub fn is_bypassed(&self) -> bool {
        self.bypassed
    }

    /// Filters a stereo frame. Both channels use the same filter coefficients but independent state.
    #[inline]
    pub fn process(&mut self, left: f32, right: f32) -> (f32, f32) {
        // Never let a corrupt/NaN decoder sample poison the IIR state and silence the track.
        let left = if left.is_finite() { left as f64 } else { 0.0 };
        let right = if right.is_finite() { right as f64 } else { 0.0 };
        if self.bypassed {
            // Even bypassed, sum of main + crossfade tail or a loudness boost can exceed full
            // scale; bend those peaks instead of hard-clipping at the output device.
            return (soft_limit(left) as f32, soft_limit(right) as f32);
        }
        let l = soft_limit(self.process_channel(left, 0)) as f32;
        let r = soft_limit(self.process_channel(right, 1)) as f32;
        (l, r)
    }

    fn process_channel(&mut self, sample: f64, channel: usize) -> f64 {
        let mut x = sample * self.preamp;
        let offset = channel * EQUALIZER_BAND_COUNT;
        for band in 0..EQUALIZER_BAND_COUNT {
            if !self.active[band] {
                continue;
            }
            let state = offset + band;
            let y = self.b0[band] * x + self.z1[state];
            let next_z1 = self.b1[band] * x - self.a1[band] * y + self.z2[state];
            let next_z2 = self.b2[band] * x - self.a2[band] * y;
            if !y.is_finite() || !next_z1.is_finite() || !next_z2.is_finite() {
                self.z1[state] = 0.0;
                self.z2[state] = 0.0;
                x = 0.0;
            } else {
                self.z1[state] = flush_denormal(next_z1);
                self.z2[state] = flush_denormal(next_z2);
                x = y;
            }
        }
        x
    }

    /// Forgets the filter history, e.g. after a seek.
    pub fn reset(&mut self) {
        self.z1.fill(0.0);
        self.z2.fill(0.0);
    }

    fn set_peaking(&mut self, band: usize, frequency: f64, gain_db: f64, q: f64) {
        let a = 10.0f64.powf(gain_db / 40.0);
        let w0 = 2.0 * PI * frequency / self.sample_rate as f64;
        let alpha = w0.sin() / (2.0 * q);
        let cos_w0 = w0.cos();
        let a0 = 1.0 + alpha / a;
        self.b0[band] = (1.0 + alpha * a) / a0;
        self.b1[band] = (-2.0 * cos_w0) / a0;
        self.b2[band] = (1.0 - alpha * a) / a0;
        self.a1[band] = (-2.0 * cos_w0) / a0;
        self.a2[band] = (1.0 - alpha / a) / a0;
    }
}

/// Peaks above `LIMIT_KNEE` are bent smoothly towards 1.0 instead of hard-clipping (same curve as
/// `EqualizerDsp.kt`).
#[inline]
fn soft_limit(x: f64) -> f64 {
    if x.is_nan() {
        return 0.0;
    }
    if !x.is_finite() {
        return if x > 0.0 { 1.0 } else { -1.0 };
    }
    let magnitude = x.abs();
    if magnitude <= LIMIT_KNEE {
        return x;
    }
    let headroom = 1.0 - LIMIT_KNEE;
    let limited = LIMIT_KNEE + headroom * ((magnitude - LIMIT_KNEE) / headroom).tanh();
    if x < 0.0 { -limited } else { limited }
}

#[inline]
fn flush_denormal(value: f64) -> f64 {
    if value.abs() < 1e-30 { 0.0 } else { value }
}

/// Streaming 4-point cubic (Catmull-Rom) resampler that also applies playback speed.
///
/// Input and output are interleaved stereo `f32` frames. `step` is the number of source frames
/// consumed per output frame: `source_rate * speed / output_rate`. At speed 1 and matching rates
/// the input is passed through untouched.
///
/// Cubic interpolation needs the sample before and two samples after each output position, so the
/// resampler keeps the last source frame of the previous chunk and up to two unconsumed source
/// frames between calls. The tail of a stream (the final ~2 source frames) is simply not emitted;
/// that is sub-millisecond and avoids gating the whole pipeline on a flush.
pub struct Resampler {
    step: f64,
    /// Fractional source cursor relative to the first frame currently buffered in `buf`.
    pos: f64,
    input_rate: u32,
    output_rate: u32,
    speed: f32,
    /// Unconsumed interleaved source frames carried over between calls (at most a few frames).
    buf: Vec<f32>,
    /// Last emitted source frame before `buf[0]` (the `i - 1` sample for `i == 0`).
    prev_l: f32,
    prev_r: f32,
}

impl Resampler {
    pub fn new(input_rate: u32, output_rate: u32) -> Self {
        Self {
            step: input_rate as f64 / output_rate.max(1) as f64,
            pos: 0.0,
            input_rate,
            output_rate: output_rate.max(1),
            speed: 1.0,
            buf: Vec::new(),
            prev_l: 0.0,
            prev_r: 0.0,
        }
    }

    pub fn set_rates(&mut self, input_rate: u32, output_rate: u32) {
        self.input_rate = input_rate.max(1);
        self.output_rate = output_rate.max(1);
    }

    /// Forgets interpolation history (seek/sample-rate reset).
    pub fn reset(&mut self) {
        self.buf.clear();
        self.pos = 0.0;
        self.prev_l = 0.0;
        self.prev_r = 0.0;
    }

    /// Resamples one chunk (interleaved stereo). Appends output frames to `out`.
    pub fn process(&mut self, input: &[f32], speed: f32, output_rate: u32, out: &mut Vec<f32>) {
        let speed = speed.clamp(0.05, 8.0);
        self.output_rate = output_rate.max(1);
        let frames = input.len() / 2;
        if frames == 0 {
            return;
        }
        self.speed = speed;
        if self.input_rate == self.output_rate && (speed - 1.0).abs() < 1e-6 {
            // Unity passthrough. If we just came out of a non-unity stretch, emit the source
            // frames still waiting in the interpolation lookahead before switching to direct
            // passthrough so no decoded frames are dropped.
            if !self.buf.is_empty() {
                let available = self.buf.len() / 2;
                let start_frame = (self.pos.floor().max(0.0) as usize).min(available);
                if start_frame < available {
                    out.extend_from_slice(&self.buf[start_frame * 2..]);
                    let last = (available - 1) * 2;
                    self.prev_l = self.buf[last];
                    self.prev_r = self.buf[last + 1];
                }
                self.buf.clear();
                self.pos = 0.0;
            }
            let last = (frames - 1) * 2;
            out.extend(input[..frames * 2].iter().map(|&s| if s.is_finite() { s } else { 0.0 }));
            self.prev_l = input[last];
            self.prev_r = input[last + 1];
            if !self.prev_l.is_finite() {
                self.prev_l = 0.0;
            }
            if !self.prev_r.is_finite() {
                self.prev_r = 0.0;
            }
            return;
        }
        self.step = self.input_rate as f64 * speed as f64 / self.output_rate as f64;
        self.buf.extend(input[..frames * 2].iter().map(|&s| if s.is_finite() { s } else { 0.0 }));
        let available = self.buf.len() / 2;
        if available < 3 {
            return;
        }

        loop {
            let i = self.pos.floor() as isize;
            if i < 0 {
                break;
            }
            let index = i as usize;
            // Cubic needs frames index-1 ..= index+2.
            if index + 2 >= available {
                break;
            }
            let frac = (self.pos - i as f64) as f32;
            let (p0l, p0r) = if index == 0 {
                (self.prev_l, self.prev_r)
            } else {
                let idx = (index - 1) * 2;
                (self.buf[idx], self.buf[idx + 1])
            };
            let idx1 = index * 2;
            let idx2 = (index + 1) * 2;
            let idx3 = (index + 2) * 2;
            out.push(cubic(
                p0l,
                self.buf[idx1],
                self.buf[idx2],
                self.buf[idx3],
                frac,
            ));
            out.push(cubic(
                p0r,
                self.buf[idx1 + 1],
                self.buf[idx2 + 1],
                self.buf[idx3 + 1],
                frac,
            ));
            self.pos += self.step;
        }

        // Keep only what the next cursor position still needs: frame `floor(pos) - 1` and later
        // (capped at the last buffered frame so at least one history frame survives).
        let next_i = self.pos.floor() as isize;
        let keep_index = (next_i - 1).max(0).min(available as isize - 1) as usize;
        if keep_index > 0 {
            if keep_index >= 1 {
                let prev_idx = (keep_index - 1) * 2;
                self.prev_l = self.buf[prev_idx];
                self.prev_r = self.buf[prev_idx + 1];
            }
            self.buf.drain(..keep_index * 2);
            self.pos -= keep_index as f64;
        }
    }
}

/// Four-point Catmull-Rom interpolation between `p1` and `p2` at fraction `t`.
#[inline]
fn cubic(p0: f32, p1: f32, p2: f32, p3: f32, t: f32) -> f32 {
    let a = -0.5 * p0 + 1.5 * p1 - 1.5 * p2 + 0.5 * p3;
    let b = p0 - 2.5 * p1 + 2.0 * p2 - 0.5 * p3;
    let c = -0.5 * p0 + 0.5 * p2;
    ((a * t + b) * t + c) * t + p1
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn equalizer_preserves_flat_curve() {
        let mut eq = Equalizer::new(48_000);
        eq.set_curve(&[0.0; EQUALIZER_BAND_COUNT], 0.0, true);
        assert!(eq.is_bypassed());
        assert_eq!(eq.process(0.25, -0.5), (0.25, -0.5));
    }

    #[test]
    fn equalizer_boost_raises_level() {
        let mut eq = Equalizer::new(48_000);
        let mut gains = [0.0f32; EQUALIZER_BAND_COUNT];
        gains[5] = 6.0;
        eq.set_curve(&gains, 0.0, true);
        assert!(!eq.is_bypassed());
        let mut peak = 0.0f32;
        for i in 0..8_000 {
            let sample = (2.0 * PI * 1_000.0 * i as f64 / 48_000.0).sin() as f32 * 0.5;
            let (l, _) = eq.process(sample, sample);
            if i > 4_000 {
                peak = peak.max(l.abs());
            }
        }
        assert!(peak > 0.7, "expected boost above 0.7, peak was {peak}");
    }

    #[test]
    fn dsp_sanitizes_non_finite_samples() {
        let mut eq = Equalizer::new(48_000);
        let mut gains = [0.0f32; EQUALIZER_BAND_COUNT];
        gains[5] = 6.0;
        eq.set_curve(&gains, 0.0, true);
        let (l, r) = eq.process(f32::NAN, f32::INFINITY);
        assert!(l.is_finite() && r.is_finite());
        // A later finite sample must not be poisoned by the bad one.
        let (l2, r2) = eq.process(0.1, 0.1);
        assert!(l2.is_finite() && r2.is_finite());
        let mut resampler = Resampler::new(44_100, 48_000);
        let mut out = Vec::new();
        resampler.process(&[f32::NAN, f32::NAN, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0], 1.0, 48_000, &mut out);
        assert!(out.iter().all(|v| v.is_finite()));
    }

    #[test]
    fn equalizer_disabled_passes_through() {
        let mut eq = Equalizer::new(48_000);
        let mut gains = [0.0f32; EQUALIZER_BAND_COUNT];
        gains[0] = 12.0;
        eq.set_curve(&gains, 0.0, false);
        assert!(eq.is_bypassed());
        assert_eq!(eq.process(0.3, 0.3), (0.3, 0.3));
    }

    #[test]
    fn resampler_identity_passes_through() {
        let mut resampler = Resampler::new(48_000, 48_000);
        let input: Vec<f32> = (0..2_048).map(|i| i as f32 * 0.001).collect();
        let mut out = Vec::new();
        resampler.process(&input, 1.0, 48_000, &mut out);
        assert_eq!(out, input);
    }

    #[test]
    fn resampler_upsampling_produces_expected_frame_count() {
        let mut resampler = Resampler::new(44_100, 48_000);
        let frames = 44_100;
        let mut input = Vec::with_capacity(frames * 2);
        for i in 0..frames {
            let v = (i as f32 / frames as f32).sin();
            input.push(v);
            input.push(v);
        }
        let mut out = Vec::new();
        resampler.process(&input, 1.0, 48_000, &mut out);
        let out_frames = out.len() / 2;
        assert!(out_frames >= 47_990 && out_frames <= 48_010, "frames={out_frames}");
    }

    #[test]
    fn resampler_stays_continuous_across_chunks() {
        let input_rate = 44_100u32;
        let output_rate = 48_000u32;
        let frames = input_rate as usize;
        let mut input = Vec::with_capacity(frames * 2);
        for i in 0..frames {
            let v = (2.0 * PI * 100.0 * i as f64 / input_rate as f64).sin() as f32 * 0.5;
            input.push(v);
            input.push(v);
        }
        let mut resampler = Resampler::new(input_rate, output_rate);
        let mut out = Vec::new();
        for chunk in input.chunks(2048 * 2) {
            resampler.process(chunk, 1.0, output_rate, &mut out);
        }
        let left: Vec<f32> = out.chunks_exact(2).map(|f| f[0]).collect();
        assert!(left.len() > 47_900 && left.len() < 48_100, "frames={}", left.len());
        let mut max_jump = 0.0f32;
        for pair in left.windows(2) {
            max_jump = max_jump.max((pair[1] - pair[0]).abs());
        }
        // A 100 Hz, 0.5 amplitude sine moves at most ~0.0066 per output sample; a boundary
        // discontinuity from stale interpolation history would be much larger.
        assert!(max_jump < 0.02, "discontinuity between chunks, max jump {max_jump}");
    }

    #[test]
    fn resampler_speed_doubles_consumption() {
        let mut resampler = Resampler::new(48_000, 48_000);
        let frames = 48_000;
        let input = vec![0.1f32; frames * 2];
        let mut out = Vec::new();
        resampler.process(&input, 2.0, 48_000, &mut out);
        let out_frames = out.len() / 2;
        assert!(out_frames >= 23_990 && out_frames <= 24_010, "frames={out_frames}");
    }
}

