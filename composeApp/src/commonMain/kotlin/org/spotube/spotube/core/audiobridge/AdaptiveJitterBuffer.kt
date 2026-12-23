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

import org.spotube.spotube.modules.settings.AudioBridgeBufferPreset
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Zero-allocation pre-allocated adaptive jitter buffer for stereo 16-bit PCM frames.
 *
 * Features:
 * - Modular `u32` sequence ordering across `0xFFFF_FFFFu -> 0u` wraparound
 * - Playout pre-roll until `bufferDepth >= effectiveTarget`, trimming stale startup surplus
 * - Late packet discard and preset-bounded upper cap at `effectiveTarget + maxHeadroomMs` with 2 ms crossfade
 * - Preset-bounded burst expansion (separate screen-on / screen-off caps) with fast shrink when stable
 * - RFC 3550 transit-time arrival jitter when sender packet timestamps are supplied
 * - Packet Loss Concealment (PLC): WSOLA / mirrored-tail repetition with 2 ms overlap-add
 *   crossfade for 1-2 missing frames (avoiding static-repeat 200 Hz metallic buzz), and
 *   ~40 ms exponential decay to silence for >=3 consecutive missing frames.
 */
class AdaptiveJitterBuffer(
    val sampleRateHz: Int = AudioBridgeConstants.SAMPLE_RATE_HZ,
    val channels: Int = AudioBridgeConstants.CHANNELS,
    val frameDurationMs: Int = AudioBridgeConstants.DEFAULT_FRAME_DURATION_MS,
    initialPreset: AudioBridgeBufferPreset = AudioBridgeBufferPreset.LOW_LATENCY,
    capacityFrames: Int = 128,
) {
    enum class PushResult {
        ACCEPTED,
        DUPLICATE,
        LATE_DROPPED,
        OVERFLOW_TRIMMED,
    }

    enum class PopResult {
        PRIMING_SILENCE,
        AUDIO_FRAME,
        SILENCE_FRAME,
        PLC_CONCEALED,
        PLC_DECAY_SILENCE,
    }

    init {
        require(sampleRateHz > 0)
        require(channels == 2) { "AdaptiveJitterBuffer supports stereo (2-channel) PCM" }
        require(frameDurationMs in 1..20)
        require(capacityFrames >= 64 && (capacityFrames and (capacityFrames - 1)) == 0) {
            "capacityFrames must be a power of two >= 64"
        }
    }

    val framesPerPacket: Int = (sampleRateHz * frameDurationMs) / 1000
    val samplesPerPacket: Int = framesPerPacket * channels
    private val capacityMask: Int = capacityFrames - 1
    private val capacity: Int = capacityFrames

    // Pre-allocated slot storage (zero allocations on hot path)
    private val slots: Array<ShortArray> = Array(capacity) { ShortArray(samplesPerPacket) }
    private val slotPresent = BooleanArray(capacity)
    private val slotSeq = IntArray(capacity)
    private val slotSilence = BooleanArray(capacity)
    private val slotControlSkip = BooleanArray(capacity)
    private var controlSkipCount: Int = 0

    // Pre-allocated PLC and crossfade history buffers
    private val prevGoodFrame = ShortArray(samplesPerPacket)
    private val lastGoodFrame = ShortArray(samplesPerPacket)
    private val lastOutputTail = ShortArray(samplesPerPacket)
    private val plcWorkBuf = ShortArray(samplesPerPacket)

    private val crossfadeFrames: Int = max(1, (sampleRateHz * CROSSFADE_MS) / 1000)
    private val crossfadeSamples: Int = min(samplesPerPacket, crossfadeFrames * channels)

    private var currentPreset: AudioBridgeBufferPreset = initialPreset
    private var baseTargetMs: Int = initialPreset.targetMs
    private var effectiveTargetMs: Int = initialPreset.targetMs

    private var initialized: Boolean = false
    private var priming: Boolean = true
    private var nextPlaySeq: UInt = 0u
    private var highestSeqSeen: UInt = 0u
    private var queuedCount: Int = 0

    // Adaptive jitter / 802.11 PSM burst tracking
    private var lastArrivalTimeMs: Long = Long.MIN_VALUE
    private var lastPacketTimestampMs: UInt = 0u
    private var hasLastPacketTimestamp: Boolean = false
    private var jitterMs: Float = 0f
    private var stableDurationMs: Long = 0L
    private var lastShrinkTimeMs: Long = Long.MIN_VALUE
    private var psmExpansionCount: Long = 0L

    // Loss & stats tracking
    private var consecutiveLossCount: Int = 0
    private var consecutiveLateWhileEmpty: Int = 0
    private var pendingCrossfadeFromLastOutput: Boolean = false
    private var hasValidAudioHistory: Boolean = false
    private var totalFramesExpected: Long = 0L
    private var totalFramesLost: Long = 0L
    private var latePacketsDroppedCount: Long = 0L
    private var overflowFramesDroppedCount: Long = 0L

    fun updatePreset(preset: AudioBridgeBufferPreset) {
        currentPreset = preset
        baseTargetMs = preset.targetMs
        effectiveTargetMs = preset.targetMs
        stableDurationMs = 0L
        lastShrinkTimeMs = Long.MIN_VALUE

        if (initialized && !priming) {
            val keepFrames = effectiveTargetFrames() + 1
            val span = seqDiff(highestSeqSeen, nextPlaySeq) + 1
            if (span > keepFrames) {
                val advanceTo = highestSeqSeen - (keepFrames - 1).toUInt()
                trimOldestUpTo(advanceTo)
            }
        }
    }

    fun reset() {
        slotPresent.fill(false)
        slotSilence.fill(false)
        slotControlSkip.fill(false)
        controlSkipCount = 0
        prevGoodFrame.fill(0)
        lastGoodFrame.fill(0)
        lastOutputTail.fill(0)
        plcWorkBuf.fill(0)
        effectiveTargetMs = baseTargetMs
        initialized = false
        priming = true
        nextPlaySeq = 0u
        highestSeqSeen = 0u
        queuedCount = 0
        lastArrivalTimeMs = Long.MIN_VALUE
        lastPacketTimestampMs = 0u
        hasLastPacketTimestamp = false
        jitterMs = 0f
        stableDurationMs = 0L
        lastShrinkTimeMs = Long.MIN_VALUE
        psmExpansionCount = 0L
        consecutiveLossCount = 0
        consecutiveLateWhileEmpty = 0
        pendingCrossfadeFromLastOutput = false
        hasValidAudioHistory = false
        totalFramesExpected = 0L
        totalFramesLost = 0L
        latePacketsDroppedCount = 0L
        overflowFramesDroppedCount = 0L
    }

    /**
     * Marks a non-audio control sequence number (such as an authenticated S2R `FLAG_PING` echo
     * sharing the sender's monotonic S2R sequence counter) so playout skips over it cleanly
     * without counting packet loss, running PLC, or polluting jitter/depth tracking.
     * Performs zero heap allocations.
     */
    fun markControlPacket(seq: UInt) {
        if (!initialized) return
        val deltaFromNext = seqDiff(seq, nextPlaySeq)
        if (deltaFromNext < 0 || deltaFromNext >= capacity - 1) return

        val idx = seq.toInt() and capacityMask
        if (slotPresent[idx] && slotSeq[idx] == seq.toInt()) return
        if (slotControlSkip[idx] && slotSeq[idx] == seq.toInt()) return

        if (!slotControlSkip[idx]) {
            controlSkipCount++
        }
        slotControlSkip[idx] = true
        slotSeq[idx] = seq.toInt()
    }

    /**
     * Pushes a decoded stereo PCM frame (or SILENCE keepalive) into the ring buffer.
     * Performs zero heap allocations.
     */
    fun push(
        seq: UInt,
        pcm: ShortArray,
        pcmOffset: Int = 0,
        isSilenceKeepalive: Boolean = false,
        arrivalTimeMs: Long = 0L,
        packetTimestampMs: UInt = 0u,
        hasPacketTimestamp: Boolean = false,
        screenInteractive: Boolean = true,
    ): PushResult {
        if (!isSilenceKeepalive) {
            require(pcmOffset >= 0 && pcmOffset + samplesPerPacket <= pcm.size) {
                "PCM buffer too small for frame"
            }
        }

        updateArrivalJitter(
            arrivalTimeMs = arrivalTimeMs,
            packetTimestampMs = packetTimestampMs,
            hasPacketTimestamp = hasPacketTimestamp,
            isSilenceKeepalive = isSilenceKeepalive,
            screenInteractive = screenInteractive,
        )

        if (!initialized) {
            initialized = true
            nextPlaySeq = seq
            highestSeqSeen = seq
            storeInSlot(seq, pcm, pcmOffset, isSilenceKeepalive)
            return PushResult.ACCEPTED
        }

        val deltaFromNext = seqDiff(seq, nextPlaySeq)
        if (deltaFromNext < 0) {
            if (queuedCount == 0) {
                consecutiveLateWhileEmpty++
                if (consecutiveLateWhileEmpty >= RESYNC_LATE_EMPTY_THRESHOLD) {
                    slotPresent.fill(false)
                    slotSilence.fill(false)
                    slotControlSkip.fill(false)
                    controlSkipCount = 0
                    nextPlaySeq = seq
                    highestSeqSeen = seq
                    queuedCount = 0
                    priming = true
                    consecutiveLossCount = 0
                    consecutiveLateWhileEmpty = 0
                    pendingCrossfadeFromLastOutput = true
                    storeInSlot(seq, pcm, pcmOffset, isSilenceKeepalive)
                    return PushResult.ACCEPTED
                }
            } else {
                consecutiveLateWhileEmpty = 0
            }
            latePacketsDroppedCount++
            return PushResult.LATE_DROPPED
        }

        val idx = seq.toInt() and capacityMask
        if (slotPresent[idx] && slotSeq[idx] == seq.toInt()) {
            return PushResult.DUPLICATE
        }

        if (seqDiff(seq, highestSeqSeen) > 0) {
            highestSeqSeen = seq
        }

        // Enforce preset-bounded maximum buffer cap = effectiveTarget + maxHeadroomMs
        val headroomFrames = max(1, currentPreset.maxHeadroomMs / frameDurationMs)
        val maxSpanFrames = min(capacity - 2, effectiveTargetFrames() + headroomFrames + controlSkipCount)
        var trimmed = false
        val span = seqDiff(highestSeqSeen, nextPlaySeq)
        if (span >= maxSpanFrames) {
            val advanceTo = highestSeqSeen - (maxSpanFrames - 1).toUInt()
            trimOldestUpTo(advanceTo)
            trimmed = true
        }

        // After potential trim, re-check if incoming seq is now behind nextPlaySeq
        if (seqDiff(seq, nextPlaySeq) < 0) {
            latePacketsDroppedCount++
            return PushResult.LATE_DROPPED
        }

        consecutiveLateWhileEmpty = 0
        storeInSlot(seq, pcm, pcmOffset, isSilenceKeepalive)
        return if (trimmed) PushResult.OVERFLOW_TRIMMED else PushResult.ACCEPTED
    }

    /**
     * Pops the next playout frame into [outPcm] starting at [outOffset].
     * Performs zero heap allocations.
     */
    fun pop(outPcm: ShortArray, outOffset: Int = 0): PopResult {
        require(outOffset >= 0 && outOffset + samplesPerPacket <= outPcm.size) {
            "Output PCM buffer too small"
        }

        if (!initialized) {
            fillSilence(outPcm, outOffset)
            return PopResult.PRIMING_SILENCE
        }

        skipLeadingControlPackets()

        if (priming) {
            val depthFrames = currentSpanOrQueuedFrames()
            val targetFrames = effectiveTargetFrames()
            if (depthFrames < targetFrames) {
                fillSilence(outPcm, outOffset)
                return PopResult.PRIMING_SILENCE
            }
            if (depthFrames > targetFrames + 2) {
                val keepFrames = targetFrames + 1
                val advanceTo = highestSeqSeen - (keepFrames - 1).toUInt()
                trimOldestUpTo(advanceTo)
                skipLeadingControlPackets()
            }
            priming = false
        }

        totalFramesExpected++
        val idx = nextPlaySeq.toInt() and capacityMask
        val present = slotPresent[idx] && slotSeq[idx] == nextPlaySeq.toInt()

        if (present) {
            val isSilence = slotSilence[idx]
            slotPresent[idx] = false
            queuedCount = max(0, queuedCount - 1)
            nextPlaySeq += 1u

            if (isSilence) {
                fillSilence(outPcm, outOffset)
                if (hasValidAudioHistory) {
                    applyRampOutFromLastTail(outPcm, outOffset)
                }
                lastOutputTail.fill(0)
                consecutiveLossCount = 0
                pendingCrossfadeFromLastOutput = false
                hasValidAudioHistory = false
                return PopResult.SILENCE_FRAME
            }

            val src = slots[idx]
            src.copyInto(outPcm, outOffset, 0, samplesPerPacket)

            if (consecutiveLossCount > 0 || pendingCrossfadeFromLastOutput) {
                applyOverlapCrossfade(lastOutputTail, outPcm, outOffset)
                pendingCrossfadeFromLastOutput = false
            }

            // Shift audio history for WSOLA/mirrored PLC
            lastGoodFrame.copyInto(prevGoodFrame, 0, 0, samplesPerPacket)
            src.copyInto(lastGoodFrame, 0, 0, samplesPerPacket)
            outPcm.copyInto(lastOutputTail, 0, outOffset, outOffset + samplesPerPacket)
            hasValidAudioHistory = true
            consecutiveLossCount = 0
            return PopResult.AUDIO_FRAME
        }

        // Missing packet: apply PLC
        nextPlaySeq += 1u
        consecutiveLossCount++
        totalFramesLost++

        if (queuedCount == 0 && consecutiveLossCount >= REBUFFER_AFTER_CONSECUTIVE_LOSS) {
            slotControlSkip.fill(false)
            controlSkipCount = 0
            initialized = false
            priming = true
            consecutiveLossCount = 0
            consecutiveLateWhileEmpty = 0
            hasValidAudioHistory = false
            lastOutputTail.fill(0)
            fillSilence(outPcm, outOffset)
            return PopResult.PLC_DECAY_SILENCE
        }

        if (!hasValidAudioHistory) {
            fillSilence(outPcm, outOffset)
            lastOutputTail.fill(0)
            return PopResult.PLC_DECAY_SILENCE
        }

        return if (consecutiveLossCount <= 2) {
            generateWsolaOrMirroredPlc(outPcm, outOffset, consecutiveLossCount)
            outPcm.copyInto(lastOutputTail, 0, outOffset, outOffset + samplesPerPacket)
            PopResult.PLC_CONCEALED
        } else {
            generateExponentialDecayPlc(outPcm, outOffset, consecutiveLossCount)
            outPcm.copyInto(lastOutputTail, 0, outOffset, outOffset + samplesPerPacket)
            PopResult.PLC_DECAY_SILENCE
        }
    }

    fun isPriming(): Boolean = priming

    fun currentBufferDepthMs(): Int {
        if (!initialized) return 0
        return currentSpanOrQueuedFrames() * frameDurationMs
    }

    fun effectiveTargetMs(): Int = effectiveTargetMs

    fun effectiveTargetFrames(): Int = max(1, (effectiveTargetMs + frameDurationMs - 1) / frameDurationMs)

    fun jitterMs(): Float = jitterMs

    fun packetLossPct(): Float {
        if (totalFramesExpected <= 0L) return 0f
        return ((totalFramesLost.toDouble() / totalFramesExpected.toDouble()) * 100.0).toFloat()
    }

    fun latePacketsDropped(): Long = latePacketsDroppedCount

    fun overflowFramesDropped(): Long = overflowFramesDroppedCount

    fun psmExpansionCount(): Long = psmExpansionCount

    private fun currentSpanOrQueuedFrames(): Int {
        if (!initialized || queuedCount <= 0) return 0
        val span = seqDiff(highestSeqSeen, nextPlaySeq) + 1 - controlSkipCount
        return max(queuedCount, max(0, span))
    }

    private fun skipLeadingControlPackets() {
        var skipped = 0
        while (skipped < capacity) {
            val idx = nextPlaySeq.toInt() and capacityMask
            if (slotControlSkip[idx] && slotSeq[idx] == nextPlaySeq.toInt()) {
                slotControlSkip[idx] = false
                controlSkipCount = max(0, controlSkipCount - 1)
                nextPlaySeq += 1u
                skipped++
            } else {
                break
            }
        }
    }

    private fun storeInSlot(seq: UInt, pcm: ShortArray, pcmOffset: Int, isSilence: Boolean) {
        val idx = seq.toInt() and capacityMask
        if (slotControlSkip[idx]) {
            slotControlSkip[idx] = false
            controlSkipCount = max(0, controlSkipCount - 1)
        }
        val wasPresent = slotPresent[idx]
        if (!isSilence) {
            pcm.copyInto(slots[idx], 0, pcmOffset, pcmOffset + samplesPerPacket)
        } else {
            slots[idx].fill(0)
        }
        slotPresent[idx] = true
        slotSeq[idx] = seq.toInt()
        slotSilence[idx] = isSilence
        if (!wasPresent) {
            queuedCount++
        }
    }

    private fun trimOldestUpTo(targetNextSeq: UInt) {
        while (seqDiff(nextPlaySeq, targetNextSeq) < 0) {
            val idx = nextPlaySeq.toInt() and capacityMask
            if (slotPresent[idx] && slotSeq[idx] == nextPlaySeq.toInt()) {
                if (!slotSilence[idx]) {
                    slots[idx].copyInto(lastOutputTail, 0, 0, samplesPerPacket)
                    hasValidAudioHistory = true
                }
                slotPresent[idx] = false
                queuedCount = max(0, queuedCount - 1)
                overflowFramesDroppedCount++
            } else if (slotControlSkip[idx] && slotSeq[idx] == nextPlaySeq.toInt()) {
                slotControlSkip[idx] = false
                controlSkipCount = max(0, controlSkipCount - 1)
            }
            nextPlaySeq += 1u
        }
        pendingCrossfadeFromLastOutput = true
    }

    private fun updateArrivalJitter(
        arrivalTimeMs: Long,
        packetTimestampMs: UInt,
        hasPacketTimestamp: Boolean,
        isSilenceKeepalive: Boolean,
        screenInteractive: Boolean,
    ) {
        if (isSilenceKeepalive) {
            // Silence keepalives are sent sparsely (~300 ms); never pollute audio jitter or trigger PSM expansion.
            lastArrivalTimeMs = Long.MIN_VALUE
            hasLastPacketTimestamp = false
            return
        }
        if (arrivalTimeMs <= 0L) return

        val maxTarget = if (screenInteractive) {
            currentPreset.maxScreenOnTargetMs
        } else {
            currentPreset.maxScreenOffTargetMs
        }
        if (effectiveTargetMs > maxTarget) {
            effectiveTargetMs = maxTarget
        }

        if (lastArrivalTimeMs != Long.MIN_VALUE && arrivalTimeMs >= lastArrivalTimeMs) {
            val interArrival = arrivalTimeMs - lastArrivalTimeMs
            val deviation = if (hasPacketTimestamp && hasLastPacketTimestamp) {
                val transitDelta = interArrival - (packetTimestampMs - lastPacketTimestampMs).toInt().toLong()
                abs(transitDelta.toFloat())
            } else {
                abs(interArrival.toFloat() - frameDurationMs.toFloat())
            }
            jitterMs += (deviation - jitterMs) / 16f

            // Detect real audio arrival gaps or high jitter within preset screen-state ceiling
            if (interArrival >= PSM_BURST_THRESHOLD_MS || jitterMs >= PSM_JITTER_EXPAND_THRESHOLD_MS) {
                val gapExtra = (interArrival - frameDurationMs).toInt().coerceAtMost(maxTarget - baseTargetMs)
                val burstTarget = min(
                    maxTarget,
                    max(effectiveTargetMs + PSM_EXPAND_STEP_MS, baseTargetMs + gapExtra),
                )
                if (burstTarget > effectiveTargetMs) {
                    effectiveTargetMs = burstTarget
                    psmExpansionCount++
                }
                stableDurationMs = 0L
                lastShrinkTimeMs = arrivalTimeMs
            } else if (effectiveTargetMs > baseTargetMs && jitterMs <= PSM_JITTER_STABLE_THRESHOLD_MS) {
                stableDurationMs += interArrival
                val sinceShrink = if (lastShrinkTimeMs == Long.MIN_VALUE) {
                    PSM_SHRINK_INTERVAL_MS
                } else {
                    arrivalTimeMs - lastShrinkTimeMs
                }
                if (stableDurationMs >= PSM_STABLE_HOLD_MS && sinceShrink >= PSM_SHRINK_INTERVAL_MS) {
                    effectiveTargetMs = max(baseTargetMs, effectiveTargetMs - frameDurationMs)
                    lastShrinkTimeMs = arrivalTimeMs
                }
            } else {
                stableDurationMs = 0L
            }
        }
        lastArrivalTimeMs = arrivalTimeMs
        if (hasPacketTimestamp) {
            lastPacketTimestampMs = packetTimestampMs
            hasLastPacketTimestamp = true
        } else {
            hasLastPacketTimestamp = false
        }
    }

    /**
     * Generates a smooth concealment frame for 1-2 consecutive lost frames.
     * Uses WSOLA pitch-lag search across `[prevGoodFrame, lastGoodFrame]` when periodic
     * energy is found, otherwise falls back to mirrored-tail synthesis, blended with a
     * 2 ms overlap-add crossfade from the previous output tail so there is no 200 Hz buzz.
     */
    private fun generateWsolaOrMirroredPlc(outPcm: ShortArray, outOffset: Int, lossIndex: Int) {
        val attenuation = if (lossIndex == 1) 0.94f else 0.80f
        val bestLagFrames = findBestWsolaLagFrames()
        if (bestLagFrames > 0) {
            // Pull waveform starting at (2 * framesPerPacket - bestLagFrames - framesPerPacket)
            val totalHistoryFrames = framesPerPacket * 2
            val startFrame = max(0, totalHistoryFrames - bestLagFrames - framesPerPacket)
            for (f in 0 until framesPerPacket) {
                val srcFrame = (startFrame + f) % totalHistoryFrames
                val l: Short
                val r: Short
                if (srcFrame < framesPerPacket) {
                    l = prevGoodFrame[srcFrame * 2]
                    r = prevGoodFrame[srcFrame * 2 + 1]
                } else {
                    val local = srcFrame - framesPerPacket
                    l = lastGoodFrame[local * 2]
                    r = lastGoodFrame[local * 2 + 1]
                }
                plcWorkBuf[f * 2] = clampShort((l * attenuation).roundToInt())
                plcWorkBuf[f * 2 + 1] = clampShort((r * attenuation).roundToInt())
            }
        } else {
            // Mirrored-tail synthesis avoids periodic discontinuity clicks
            for (f in 0 until framesPerPacket) {
                val srcFrame = if (lossIndex == 1) {
                    framesPerPacket - 1 - f
                } else {
                    f
                }
                plcWorkBuf[f * 2] = clampShort((lastGoodFrame[srcFrame * 2] * attenuation).roundToInt())
                plcWorkBuf[f * 2 + 1] = clampShort((lastGoodFrame[srcFrame * 2 + 1] * attenuation).roundToInt())
            }
        }

        plcWorkBuf.copyInto(outPcm, outOffset, 0, samplesPerPacket)
        applyOverlapCrossfade(lastOutputTail, outPcm, outOffset)
    }

    /**
     * Searches lags in [2ms..4.5ms] for maximum normalized correlation on mono sum to find
     * a natural pitch-synchronous overlap offset (WSOLA) without heap allocations.
     */
    private fun findBestWsolaLagFrames(): Int {
        val templateFrames = min(crossfadeFrames, framesPerPacket / 2)
        if (templateFrames < 8) return -1
        val minLag = max(templateFrames, (sampleRateHz * 2) / 1000)
        val maxLag = min(framesPerPacket - 1, (sampleRateHz * 9) / 2000)
        if (minLag >= maxLag) return -1

        var bestLag = -1
        var bestScore = 0.35 // Require meaningful correlation; otherwise use mirrored tail
        val totalFrames = framesPerPacket * 2
        val templateStart = totalFrames - templateFrames

        var lag = minLag
        while (lag <= maxLag) {
            val candStart = templateStart - lag
            var dot = 0.0
            var energyA = 0.0
            var energyB = 0.0
            var i = 0
            while (i < templateFrames) {
                val a = historyMono(templateStart + i)
                val b = historyMono(candStart + i)
                dot += a * b
                energyA += a * a
                energyB += b * b
                i += 2 // Stride 2 keeps CPU cost negligible
            }
            val denom = energyA * energyB
            if (denom > 1e-6) {
                val corr = dot / kotlin.math.sqrt(denom)
                if (corr > bestScore) {
                    bestScore = corr
                    bestLag = lag
                }
            }
            lag += 2
        }
        return bestLag
    }

    private fun historyMono(frameIndex: Int): Double {
        return if (frameIndex < framesPerPacket) {
            (prevGoodFrame[frameIndex * 2].toInt() + prevGoodFrame[frameIndex * 2 + 1].toInt()) * 0.5
        } else {
            val local = frameIndex - framesPerPacket
            (lastGoodFrame[local * 2].toInt() + lastGoodFrame[local * 2 + 1].toInt()) * 0.5
        }
    }

    /**
     * Exponentially decays concealed audio to silence over ~40 ms for >=3 consecutive missing frames.
     */
    private fun generateExponentialDecayPlc(outPcm: ShortArray, outOffset: Int, lossIndex: Int) {
        val elapsedMsBase = (lossIndex - 3) * frameDurationMs.toDouble()
        if (elapsedMsBase >= PLC_FULL_SILENCE_MS) {
            fillSilence(outPcm, outOffset)
            return
        }
        val frameMsStep = frameDurationMs.toDouble() / framesPerPacket.toDouble()
        for (f in 0 until framesPerPacket) {
            val tMs = elapsedMsBase + f * frameMsStep
            val gain = if (tMs >= PLC_FULL_SILENCE_MS) 0.0 else exp(-tMs / PLC_DECAY_TAU_MS) * 0.75
            val srcFrame = if ((lossIndex and 1) == 1) framesPerPacket - 1 - f else f
            val l = (lastGoodFrame[srcFrame * 2] * gain).roundToInt()
            val r = (lastGoodFrame[srcFrame * 2 + 1] * gain).roundToInt()
            outPcm[outOffset + f * 2] = clampShort(l)
            outPcm[outOffset + f * 2 + 1] = clampShort(r)
        }
        if (lossIndex == 3) {
            applyOverlapCrossfade(lastOutputTail, outPcm, outOffset)
        }
    }

    private fun applyOverlapCrossfade(prevTailFrame: ShortArray, outPcm: ShortArray, outOffset: Int) {
        val fadeFrames = crossfadeFrames
        val tailStartSample = samplesPerPacket - crossfadeSamples
        for (f in 0 until fadeFrames) {
            val alpha = (f + 1).toFloat() / (fadeFrames + 1).toFloat()
            val inv = 1f - alpha
            val prevIdx = tailStartSample + f * 2
            val outIdx = outOffset + f * 2
            outPcm[outIdx] = clampShort((prevTailFrame[prevIdx] * inv + outPcm[outIdx] * alpha).roundToInt())
            outPcm[outIdx + 1] = clampShort((prevTailFrame[prevIdx + 1] * inv + outPcm[outIdx + 1] * alpha).roundToInt())
        }
    }

    private fun applyRampOutFromLastTail(outPcm: ShortArray, outOffset: Int) {
        val fadeFrames = crossfadeFrames
        val tailStartSample = samplesPerPacket - crossfadeSamples
        for (f in 0 until fadeFrames) {
            val gain = 1f - ((f + 1).toFloat() / (fadeFrames + 1).toFloat())
            val prevIdx = tailStartSample + f * 2
            val outIdx = outOffset + f * 2
            outPcm[outIdx] = clampShort((lastOutputTail[prevIdx] * gain).roundToInt())
            outPcm[outIdx + 1] = clampShort((lastOutputTail[prevIdx + 1] * gain).roundToInt())
        }
    }

    private fun fillSilence(outPcm: ShortArray, outOffset: Int) {
        outPcm.fill(0, outOffset, outOffset + samplesPerPacket)
    }

    companion object {
        private const val CROSSFADE_MS = 2
        private const val PSM_BURST_THRESHOLD_MS = 45L
        private const val PSM_JITTER_EXPAND_THRESHOLD_MS = 18f
        private const val PSM_JITTER_STABLE_THRESHOLD_MS = 12f
        private const val PSM_EXPAND_STEP_MS = 15
        private const val PSM_STABLE_HOLD_MS = 1_500L
        private const val PSM_SHRINK_INTERVAL_MS = 500L
        // tau = 13.3 ms -> exp(-40 / 13.3) ~= 0.049 (-26 dB) at 40 ms
        private const val PLC_DECAY_TAU_MS = 13.3
        private const val PLC_FULL_SILENCE_MS = 60.0
        private const val RESYNC_LATE_EMPTY_THRESHOLD = 4
        private const val REBUFFER_AFTER_CONSECUTIVE_LOSS = 20

        /** Modular signed difference `(a - b)` over uint32 sequence space. */
        fun seqDiff(a: UInt, b: UInt): Int = (a - b).toInt()

        private fun clampShort(value: Int): Short = when {
            value > Short.MAX_VALUE -> Short.MAX_VALUE
            value < Short.MIN_VALUE -> Short.MIN_VALUE
            else -> value.toShort()
        }
    }
}
