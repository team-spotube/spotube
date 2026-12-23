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

package org.spotube.spotube.core.audiobridge

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AdaptivePcmResamplerTest {
    @Test
    fun resamples48kHzTo44100HzWithAccurateFrameRatioAndCleanWaveform() {
        val resampler = AdaptivePcmResampler(
            inputSampleRateHz = 48_000,
            outputSampleRateHz = 44_100,
        )
        val chunkFrames = 240 // 5 ms @ 48 kHz
        val inBuf = ShortArray(chunkFrames * 2)
        val outBuf = ShortArray(chunkFrames * 4)
        var totalInFrames = 0
        var totalOutFrames = 0
        var maxErrorAfterWarmup = 0.0

        val freqHz = 1_000.0
        for (chunk in 0 until 20) {
            for (f in 0 until chunkFrames) {
                val sampleIdx = totalInFrames + f
                val v = (sin(2.0 * PI * freqHz * sampleIdx / 48_000.0) * 20_000.0).roundToInt().toShort()
                inBuf[f * 2] = v
                inBuf[f * 2 + 1] = v
            }
            val written = resampler.process(inBuf, chunkFrames, outBuf)
            // After chunk 0 warmup, verify resampled sine matches expected 44.1 kHz signal
            if (chunk >= 2) {
                for (f in 0 until written) {
                    val outIdx = totalOutFrames + f
                    val expected = sin(2.0 * PI * freqHz * outIdx / 44_100.0) * 20_000.0
                    val diff = abs(outBuf[f * 2].toDouble() - expected)
                    if (diff > maxErrorAfterWarmup) maxErrorAfterWarmup = diff
                }
            }
            totalInFrames += chunkFrames
            totalOutFrames += written
        }

        // 4800 input frames @ 48 kHz = 100 ms -> ~4410 output frames @ 44.1 kHz
        val expectedFrames = (totalInFrames * 44_100.0 / 48_000.0).roundToInt()
        assertTrue(
            abs(totalOutFrames - expectedFrames) <= 4,
            "Expected ~$expectedFrames frames, got $totalOutFrames",
        )
        // Cubic Hermite on 1 kHz sine at 48 kHz has negligible distortion (<1.5% of full scale)
        assertTrue(
            maxErrorAfterWarmup < 300.0,
            "Expected low Hermite interpolation error on 1kHz sine, got maxError=$maxErrorAfterWarmup",
        )
    }

    @Test
    fun piControllerTracksClockDriftWithinBoundsAndHandlesDiscreteDropAndStarvationInsert() {
        val resampler = AdaptivePcmResampler(48_000, 48_000)
        assertEquals(0.0025, AdaptivePcmResampler.MAX_DRIFT_RATIO)
        assertEquals(25.0, AdaptivePcmResampler.DISCRETE_ERROR_THRESHOLD_MS)

        // Buffer consistently 20 ms above target -> positive drift correction (consume slightly faster)
        repeat(100) {
            val adj = resampler.updateClockControl(measuredDepthMs = 60.0, targetDepthMs = 40.0, elapsedSeconds = 0.005)
            assertEquals(AdaptivePcmResampler.DiscreteAdjustment.NONE, adj)
        }
        val highDrift = resampler.currentDriftRatio()
        assertTrue(highDrift > 0.0005 && highDrift <= AdaptivePcmResampler.MAX_DRIFT_RATIO)

        // Reset and push buffer 20 ms below target -> negative drift correction
        resampler.reset()
        repeat(100) {
            val adj = resampler.updateClockControl(measuredDepthMs = 20.0, targetDepthMs = 40.0, elapsedSeconds = 0.005)
            assertEquals(AdaptivePcmResampler.DiscreteAdjustment.NONE, adj)
        }
        val lowDrift = resampler.currentDriftRatio()
        assertTrue(lowDrift < -0.0005 && lowDrift >= -AdaptivePcmResampler.MAX_DRIFT_RATIO)

        // Excess above +25 ms threshold -> fast discrete DROP_FRAME
        resampler.reset()
        val dropAdj = resampler.updateClockControl(measuredDepthMs = 41.0, targetDepthMs = 15.0, elapsedSeconds = 0.005)
        assertEquals(AdaptivePcmResampler.DiscreteAdjustment.DROP_FRAME, dropAdj)

        // Expanded target (150 ms) while live buffer still holds 20 ms -> must NOT trigger INSERT_FRAME inflation
        resampler.reset()
        repeat(20) {
            val adj = resampler.updateClockControl(measuredDepthMs = 20.0, targetDepthMs = 150.0, elapsedSeconds = 0.005)
            assertEquals(
                AdaptivePcmResampler.DiscreteAdjustment.NONE,
                adj,
                "Must not insert duplicate frames when measuredDepthMs (20ms) > 5ms",
            )
        }
        assertTrue(resampler.currentDriftRatio() < 0.0)

        // True starvation (measuredDepthMs <= 5 ms) with large deficit -> discrete INSERT_FRAME
        resampler.reset()
        val insertZeroAdj = resampler.updateClockControl(measuredDepthMs = 0.0, targetDepthMs = 35.0, elapsedSeconds = 0.005)
        assertEquals(AdaptivePcmResampler.DiscreteAdjustment.INSERT_FRAME, insertZeroAdj)

        resampler.reset()
        val insertLowAdj = resampler.updateClockControl(measuredDepthMs = 5.0, targetDepthMs = 35.0, elapsedSeconds = 0.005)
        assertEquals(AdaptivePcmResampler.DiscreteAdjustment.INSERT_FRAME, insertLowAdj)
    }

    @Test
    fun crossfadeTransitionSmoothlyBlendsPrevIntoNext() {
        val resampler = AdaptivePcmResampler(48_000, 48_000)
        val totalFrames = 240
        val prev = ShortArray(totalFrames * 2) { 10_000 }
        val next = ShortArray(totalFrames * 2) { -10_000 }
        val out = ShortArray(totalFrames * 2)

        resampler.crossfadeTransition(prev, next, out, totalFrames, fadeFrames = 96)
        // Beginning stays near +10_000, middle near 0, end reaches -10_000
        assertTrue(out[0] > 9_000)
        assertTrue(abs(out[48 * 2].toInt()) < 500)
        assertEquals((-10_000).toShort(), out[(totalFrames - 1) * 2])
    }

    @Test
    fun hermiteInterpolationDoesNotHardClipNearFullScalePeaks() {
        val peak = 32_444
        val resampler = AdaptivePcmResampler(
            inputSampleRateHz = 48_000,
            outputSampleRateHz = 192_000,
        )
        val chunkFrames = 240
        val inBuf = ShortArray(chunkFrames * 2)
        val outBuf = ShortArray(chunkFrames * 8)

        // Sharp step between -peak and +peak maximizes Catmull-Rom Gibbs overshoot.
        for (f in 0 until chunkFrames) {
            val v = (if ((f / 4) % 2 == 0) peak else -peak).toShort()
            inBuf[f * 2] = v
            inBuf[f * 2 + 1] = v
        }

        val written = resampler.process(inBuf, chunkFrames, outBuf)
        assertTrue(written > 0)
        var maxAbs = 0
        for (i in 0 until written * 2) {
            val mag = abs(outBuf[i].toInt())
            if (mag > maxAbs) maxAbs = mag
        }
        assertTrue(
            maxAbs <= peak,
            "Expected overshoot guard to keep peak <= $peak (no hard-clip to 32767), got $maxAbs",
        )
    }
}
