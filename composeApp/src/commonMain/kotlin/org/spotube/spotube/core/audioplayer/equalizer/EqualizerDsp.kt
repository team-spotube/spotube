/*
 * Copyright (C) 2026 Kingkor Roy Tirtho and Spotube Contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package org.spotube.spotube.core.audioplayer.equalizer

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Ten peaking biquads (RBJ cookbook) at [EQUALIZER_BAND_FREQUENCIES] plus a preamp, for players
 * without a built-in equalizer (ExoPlayer on Android). Not thread safe: [setCurve] and [process]
 * must run on the same thread (the audio thread).
 */
class EqualizerDsp(val sampleRate: Int, val channelCount: Int) {
    private val b0 = DoubleArray(EQUALIZER_BAND_COUNT)
    private val b1 = DoubleArray(EQUALIZER_BAND_COUNT)
    private val b2 = DoubleArray(EQUALIZER_BAND_COUNT)
    private val a1 = DoubleArray(EQUALIZER_BAND_COUNT)
    private val a2 = DoubleArray(EQUALIZER_BAND_COUNT)
    private val active = BooleanArray(EQUALIZER_BAND_COUNT)

    /** Filter state, `[channel * EQUALIZER_BAND_COUNT + band]`. */
    private val z1 = DoubleArray(channelCount * EQUALIZER_BAND_COUNT)
    private val z2 = DoubleArray(channelCount * EQUALIZER_BAND_COUNT)

    private var preamp = 1.0

    /** True when [process] returns its input unchanged. */
    var isBypassed: Boolean = true
        private set

    init {
        require(sampleRate > 0 && channelCount > 0) { "Invalid audio format: $sampleRate Hz, $channelCount channels" }
    }

    /**
     * Switches to [curve] (null bypasses). The state of bands that keep running is kept so the
     * change doesn't click; bands that start running begin from silence.
     */
    fun setCurve(curve: EqualizerCurve?) {
        if (curve == null) {
            active.fill(false)
            preamp = 1.0
            isBypassed = true
            return
        }
        preamp = 10.0.pow(curve.preampDb / 20.0)
        var anyBand = false
        for (band in 0 until EQUALIZER_BAND_COUNT) {
            val frequency = EQUALIZER_BAND_FREQUENCIES[band]
            val gain = curve.bandGainsDb.getOrElse(band) { 0f }.toDouble()
            // A band at or past Nyquist can't be realised; near it the filter turns unstable.
            val runs = abs(gain) >= EQUALIZER_SILENT_DB && frequency < sampleRate * 0.45
            if (runs && !active[band]) clearBandState(band)
            active[band] = runs
            if (!runs) continue
            anyBand = true
            setPeaking(band, frequency, gain, BAND_Q[band])
        }
        isBypassed = !anyBand && abs(preamp - 1.0) < 1e-4
    }

    /** Filters one sample of [channel]. The result stays within -1..1 (see [softLimit]). */
    fun process(sample: Float, channel: Int): Float {
        if (isBypassed) return sample
        var x = sample * preamp
        val offset = channel * EQUALIZER_BAND_COUNT
        for (band in 0 until EQUALIZER_BAND_COUNT) {
            if (!active[band]) continue
            val state = offset + band
            val y = b0[band] * x + z1[state]
            z1[state] = b1[band] * x - a1[band] * y + z2[state]
            z2[state] = b2[band] * x - a2[band] * y
            x = y
        }
        return softLimit(x).toFloat()
    }

    /** Forgets the filter history, e.g. after a seek. */
    fun reset() {
        z1.fill(0.0)
        z2.fill(0.0)
    }

    private fun clearBandState(band: Int) {
        for (channel in 0 until channelCount) {
            z1[channel * EQUALIZER_BAND_COUNT + band] = 0.0
            z2[channel * EQUALIZER_BAND_COUNT + band] = 0.0
        }
    }

    private fun setPeaking(band: Int, frequency: Double, gainDb: Double, q: Double) {
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * frequency / sampleRate
        val alpha = sin(w0) / (2.0 * q)
        val cosW0 = cos(w0)
        val a0 = 1.0 + alpha / a
        b0[band] = (1.0 + alpha * a) / a0
        b1[band] = (-2.0 * cosW0) / a0
        b2[band] = (1.0 - alpha * a) / a0
        a1[band] = (-2.0 * cosW0) / a0
        a2[band] = (1.0 - alpha / a) / a0
    }

    private companion object {
        /** Level below which samples pass untouched. */
        const val LIMIT_KNEE = 0.9

        /**
         * Presets boost without lowering the preamp (so the equalizer is never quieter than off),
         * which can push loud masters past full scale. Rather than hard-clipping, peaks above
         * [LIMIT_KNEE] are bent smoothly towards 1.0.
         */
        fun softLimit(x: Double): Double {
            val magnitude = abs(x)
            if (magnitude <= LIMIT_KNEE) return x
            val headroom = 1.0 - LIMIT_KNEE
            val limited = LIMIT_KNEE + headroom * tanh((magnitude - LIMIT_KNEE) / headroom)
            return if (x < 0) -limited else limited
        }

        /**
         * Each band covers the span between the geometric midpoints to its neighbours (mirrored at
         * the ends): one octave for the ISO bands, Q ≈ 1.41, so neighbours neither gap nor pile up.
         */
        val BAND_Q: DoubleArray = DoubleArray(EQUALIZER_BAND_COUNT) { band ->
            val f = EQUALIZER_BAND_FREQUENCIES
            val upper = if (band < f.lastIndex) sqrt(f[band] * f[band + 1]) else f[band] * f[band] / sqrt(f[band] * f[band - 1])
            val lower = if (band > 0) sqrt(f[band] * f[band - 1]) else f[band] * f[band] / upper
            val ratio = 2.0.pow(log2(upper / lower))
            sqrt(ratio) / (ratio - 1.0)
        }
    }
}
