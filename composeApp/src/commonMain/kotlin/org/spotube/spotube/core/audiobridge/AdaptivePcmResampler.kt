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

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure-Kotlin, zero-allocation 4-point cubic Hermite (Catmull-Rom) stereo PCM resampler
 * with a damped PI clock-drift controller over an EWMA of jitter buffer depth.
 *
 * Designed for Android's Fast Track audio path (where `AudioTrack.setPlaybackRate()`
 * must never be called and per-packet UniFFI calls are forbidden):
 * - Converts nominal 48 kHz input to the device's native output rate (e.g. 44.1 / 48 / 96 kHz)
 * - Tracks sender/receiver crystal clock skew continuously within `±0.25%` (`2.5 ms/s`)
 * - Recommends discrete `DROP_FRAME` above `+25 ms` backlog and `INSERT_FRAME` only on true
 *   starvation (`measuredDepthMs <= 5 ms`).
 */
class AdaptivePcmResampler(
    val inputSampleRateHz: Int = AudioBridgeConstants.SAMPLE_RATE_HZ,
    val outputSampleRateHz: Int = AudioBridgeConstants.SAMPLE_RATE_HZ,
    private val maxDriftCorrection: Double = MAX_DRIFT_RATIO,
    private val discreteErrorThresholdMs: Double = DISCRETE_ERROR_THRESHOLD_MS,
) {
    enum class DiscreteAdjustment {
        NONE,
        DROP_FRAME,
        INSERT_FRAME,
    }

    init {
        require(inputSampleRateHz > 0)
        require(outputSampleRateHz > 0)
        require(maxDriftCorrection in 0.0001..0.005)
    }

    val nominalRatio: Double = inputSampleRateHz.toDouble() / outputSampleRateHz.toDouble()

    // 4-frame history across chunk boundaries for click-free Catmull-Rom interpolation
    private val histL = DoubleArray(HISTORY_FRAMES)
    private val histR = DoubleArray(HISTORY_FRAMES)
    private var historyPrimed: Boolean = false

    // Fractional read cursor relative to the start of the current input block
    // (negative indices up to -HISTORY_FRAMES map into histL/histR)
    private var readPos: Double = 0.0

    // Damped PI controller state on EWMA buffer depth error
    private var ewmaDepthMs: Double = Double.NaN
    private var integralError: Double = 0.0
    private var currentDriftCorrection: Double = 0.0

    fun currentDriftRatio(): Double = currentDriftCorrection

    fun effectiveRatio(): Double = nominalRatio * (1.0 + currentDriftCorrection)

    fun ewmaBufferDepthMs(): Double = if (ewmaDepthMs.isNaN()) 0.0 else ewmaDepthMs

    fun reset() {
        histL.fill(0.0)
        histR.fill(0.0)
        historyPrimed = false
        readPos = 0.0
        ewmaDepthMs = Double.NaN
        integralError = 0.0
        currentDriftCorrection = 0.0
    }

    /**
     * Updates the damped PI clock-drift controller from the latest jitter buffer depth sample.
     *
     * Positive error (`measuredDepthMs > targetDepthMs`) means the buffer is accumulating faster
     * than playout, so the resampler speeds up consumption slightly (`drift > 0`, consuming
     * slightly more input samples per output sample).
     *
     * Returns `DROP_FRAME` when EWMA excess exceeds [discreteErrorThresholdMs] (default +25 ms),
     * and `INSERT_FRAME` only when EWMA deficit exceeds [discreteErrorThresholdMs] AND the live
     * buffer is near starvation (`measuredDepthMs <= 5 ms`).
     */
    fun updateClockControl(
        measuredDepthMs: Double,
        targetDepthMs: Double,
        elapsedSeconds: Double = 0.005,
    ): DiscreteAdjustment {
        if (ewmaDepthMs.isNaN()) {
            ewmaDepthMs = measuredDepthMs
        } else {
            ewmaDepthMs += EWMA_ALPHA * (measuredDepthMs - ewmaDepthMs)
        }

        val errorMs = ewmaDepthMs - targetDepthMs
        if (errorMs > discreteErrorThresholdMs) {
            // Reset integrator around a discrete jump so PI doesn't overshoot afterward
            integralError *= 0.25
            return DiscreteAdjustment.DROP_FRAME
        }
        if (errorMs < -discreteErrorThresholdMs && measuredDepthMs <= INSERT_STARVATION_DEPTH_MS) {
            integralError *= 0.25
            return DiscreteAdjustment.INSERT_FRAME
        }

        val dt = elapsedSeconds.coerceIn(0.001, 0.25)
        // Deadband around ±1 ms avoids needless micro-hunting when clocks are locked
        val effectiveError = if (abs(errorMs) < 0.5) 0.0 else errorMs
        integralError = (integralError + effectiveError * dt).coerceIn(-MAX_INTEGRAL_MS_SEC, MAX_INTEGRAL_MS_SEC)
        // Mild leakage keeps the PI controller well-damped
        integralError *= 0.999

        val rawCorrection = KP_PER_MS * effectiveError + KI_PER_MS_SEC * integralError
        currentDriftCorrection = rawCorrection.coerceIn(-maxDriftCorrection, maxDriftCorrection)
        return DiscreteAdjustment.NONE
    }

    /**
     * Resamples [inputFrames] interleaved stereo frames from [inputPcm] into [outputPcm].
     *
     * Performs zero heap allocations.
     * @return number of interleaved stereo frames written to [outputPcm] (multiply by 2 for Short count).
     */
    fun process(
        inputPcm: ShortArray,
        inputFrames: Int,
        outputPcm: ShortArray,
        inputOffsetSamples: Int = 0,
        outputOffsetSamples: Int = 0,
    ): Int {
        if (inputFrames <= 0) return 0
        val inputSamples = inputFrames * 2
        require(inputOffsetSamples >= 0 && inputOffsetSamples + inputSamples <= inputPcm.size) {
            "Input buffer out of bounds"
        }

        if (!historyPrimed) {
            val firstL = inputPcm[inputOffsetSamples].toDouble()
            val firstR = inputPcm[inputOffsetSamples + 1].toDouble()
            for (i in 0 until HISTORY_FRAMES) {
                histL[i] = firstL
                histR[i] = firstR
            }
            historyPrimed = true
            readPos = 0.0
        }

        val maxOutputFrames = (outputPcm.size - outputOffsetSamples) / 2
        val step = effectiveRatio()
        // Need index (idx + 2) to stay within current block (`< inputFrames`) for 4-point Hermite
        // around `[idx - 1, idx, idx + 1, idx + 2]`, so keep 2 frames of lookahead into next block.
        val limitPos = (inputFrames - 2).toDouble()
        var outFrames = 0

        while (readPos < limitPos && outFrames < maxOutputFrames) {
            val baseIdx = floor(readPos).toInt()
            val frac = readPos - baseIdx

            val l0 = sampleAt(inputPcm, inputOffsetSamples, baseIdx - 1, 0)
            val l1 = sampleAt(inputPcm, inputOffsetSamples, baseIdx, 0)
            val l2 = sampleAt(inputPcm, inputOffsetSamples, baseIdx + 1, 0)
            val l3 = sampleAt(inputPcm, inputOffsetSamples, baseIdx + 2, 0)

            val r0 = sampleAt(inputPcm, inputOffsetSamples, baseIdx - 1, 1)
            val r1 = sampleAt(inputPcm, inputOffsetSamples, baseIdx, 1)
            val r2 = sampleAt(inputPcm, inputOffsetSamples, baseIdx + 1, 1)
            val r3 = sampleAt(inputPcm, inputOffsetSamples, baseIdx + 2, 1)

            val outL = hermite4(l0, l1, l2, l3, frac)
            val outR = hermite4(r0, r1, r2, r3, frac)

            val outIdx = outputOffsetSamples + outFrames * 2
            outputPcm[outIdx] = clampShort(outL.roundToInt())
            outputPcm[outIdx + 1] = clampShort(outR.roundToInt())

            outFrames++
            readPos += step
        }

        // Shift the last HISTORY_FRAMES of this input block into histL/histR for the next chunk
        saveTailHistory(inputPcm, inputOffsetSamples, inputFrames)
        readPos -= inputFrames.toDouble()
        return outFrames
    }

    /**
     * Crossfades [prevFrame] into [nextFrame] over [fadeFrames] stereo frames (typically 2-5 ms)
     * into [outPcm] for click-free discrete frame drop/insert recovery. Zero allocations.
     */
    fun crossfadeTransition(
        prevFrame: ShortArray,
        nextFrame: ShortArray,
        outPcm: ShortArray,
        totalFrames: Int,
        fadeFrames: Int = min(totalFrames, (outputSampleRateHz * 3) / 1000),
    ) {
        val clampedFade = fadeFrames.coerceIn(1, totalFrames)
        for (f in 0 until clampedFade) {
            val alpha = (f + 1).toDouble() / (clampedFade + 1).toDouble()
            val inv = 1.0 - alpha
            val i = f * 2
            outPcm[i] = clampShort((prevFrame[i] * inv + nextFrame[i] * alpha).roundToInt())
            outPcm[i + 1] = clampShort((prevFrame[i + 1] * inv + nextFrame[i + 1] * alpha).roundToInt())
        }
        val remStart = clampedFade * 2
        val remEnd = totalFrames * 2
        if (remStart < remEnd) {
            nextFrame.copyInto(outPcm, remStart, remStart, remEnd)
        }
    }

    private fun sampleAt(
        inputPcm: ShortArray,
        inputOffsetSamples: Int,
        frameIndex: Int,
        channel: Int,
    ): Double {
        return if (frameIndex < 0) {
            val histIdx = (HISTORY_FRAMES + frameIndex).coerceIn(0, HISTORY_FRAMES - 1)
            if (channel == 0) histL[histIdx] else histR[histIdx]
        } else {
            inputPcm[inputOffsetSamples + frameIndex * 2 + channel].toDouble()
        }
    }

    private fun saveTailHistory(inputPcm: ShortArray, inputOffsetSamples: Int, inputFrames: Int) {
        if (inputFrames >= HISTORY_FRAMES) {
            val start = inputFrames - HISTORY_FRAMES
            for (i in 0 until HISTORY_FRAMES) {
                val sampleIdx = inputOffsetSamples + (start + i) * 2
                histL[i] = inputPcm[sampleIdx].toDouble()
                histR[i] = inputPcm[sampleIdx + 1].toDouble()
            }
        } else {
            val keep = HISTORY_FRAMES - inputFrames
            for (i in 0 until keep) {
                histL[i] = histL[i + inputFrames]
                histR[i] = histR[i + inputFrames]
            }
            for (i in 0 until inputFrames) {
                val sampleIdx = inputOffsetSamples + i * 2
                histL[keep + i] = inputPcm[sampleIdx].toDouble()
                histR[keep + i] = inputPcm[sampleIdx + 1].toDouble()
            }
        }
    }

    companion object {
        private const val HISTORY_FRAMES = 4
        private const val EWMA_ALPHA = 0.05
        // Tuned for fast, inaudible drift recovery up to ±0.25% (±2500 ppm = 2.5 ms/s)
        private const val KP_PER_MS = 0.000045
        private const val KI_PER_MS_SEC = 0.000010
        private const val MAX_INTEGRAL_MS_SEC = 150.0
        private const val INSERT_STARVATION_DEPTH_MS = 5.0
        const val MAX_DRIFT_RATIO = 0.0025 // ±0.25% (±2500 ppm = 2.5 ms/s), below pitch perception threshold
        const val DISCRETE_ERROR_THRESHOLD_MS = 25.0
        private const val OVERSHOOT_GUARD_THRESHOLD = 32_000.0

        internal fun hermite4(y0: Double, y1: Double, y2: Double, y3: Double, t: Double): Double {
            val c0 = y1
            val c1 = 0.5 * (y2 - y0)
            val c2 = y0 - 2.5 * y1 + 2.0 * y2 - 0.5 * y3
            val c3 = 0.5 * (y3 - y0) + 1.5 * (y1 - y2)
            val out = ((c3 * t + c2) * t + c1) * t + c0
            if (abs(out) > OVERSHOOT_GUARD_THRESHOLD) {
                val lo = if (y1 < y2) y1 else y2
                val hi = if (y1 > y2) y1 else y2
                return out.coerceIn(lo, hi)
            }
            return out
        }

        private fun clampShort(value: Int): Short = when {
            value > Short.MAX_VALUE -> Short.MAX_VALUE
            value < Short.MIN_VALUE -> Short.MIN_VALUE
            else -> value.toShort()
        }
    }
}
