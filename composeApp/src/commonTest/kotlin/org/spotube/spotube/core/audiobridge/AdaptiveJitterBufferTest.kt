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
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AdaptiveJitterBufferTest {
    private fun toneFrame(sampleCount: Int, seqIndex: Int, freqHz: Double = 440.0): ShortArray {
        val frames = sampleCount / 2
        val out = ShortArray(sampleCount)
        val baseSample = seqIndex * frames
        for (f in 0 until frames) {
            val v = (sin(2.0 * PI * freqHz * (baseSample + f) / 48_000.0) * 16_000.0).roundToInt().toShort()
            out[f * 2] = v
            out[f * 2 + 1] = v
        }
        return out
    }

    private fun rms(pcm: ShortArray): Double {
        var sumSq = 0.0
        for (s in pcm) {
            val d = s.toDouble()
            sumSq += d * d
        }
        return kotlin.math.sqrt(sumSq / pcm.size)
    }

    @Test
    fun preRollHoldsUntilTargetAndReordersOutOfOrderAcrossWraparound() {
        val buf = AdaptiveJitterBuffer(
            frameDurationMs = 5,
            initialPreset = AudioBridgeBufferPreset.LOW_LATENCY, // 15 ms = 3 frames
        )
        val out = ShortArray(buf.samplesPerPacket)

        // Wrap around u32 boundary: 0xFFFF_FFFE, 0xFFFF_FFFF, 0
        val seqs = listOf(0xFFFF_FFFEu, 0xFFFF_FFFFu, 0u, 1u)
        // Push 2 frames out-of-order (still below 3-frame target)
        assertEquals(AdaptiveJitterBuffer.PushResult.ACCEPTED, buf.push(seqs[0], toneFrame(buf.samplesPerPacket, 0), arrivalTimeMs = 100))
        assertEquals(AdaptiveJitterBuffer.PopResult.PRIMING_SILENCE, buf.pop(out))
        assertEquals(AdaptiveJitterBuffer.PushResult.ACCEPTED, buf.push(seqs[1], toneFrame(buf.samplesPerPacket, 1), arrivalTimeMs = 105))
        assertEquals(AdaptiveJitterBuffer.PopResult.PRIMING_SILENCE, buf.pop(out))
        assertTrue(buf.isPriming())

        // Push seqs[3] and seqs[2] out-of-order -> completes pre-roll across wraparound
        assertEquals(AdaptiveJitterBuffer.PushResult.ACCEPTED, buf.push(seqs[3], toneFrame(buf.samplesPerPacket, 3), arrivalTimeMs = 110))
        assertEquals(AdaptiveJitterBuffer.PushResult.ACCEPTED, buf.push(seqs[2], toneFrame(buf.samplesPerPacket, 2), arrivalTimeMs = 115))
        assertEquals(AdaptiveJitterBuffer.PopResult.AUDIO_FRAME, buf.pop(out))
        assertFalse(buf.isPriming())
        assertTrue(rms(out) > 5_000.0)

        // Late packet behind nextPlaySeq is dropped
        assertEquals(AdaptiveJitterBuffer.PushResult.LATE_DROPPED, buf.push(0xFFFF_FFFDu, toneFrame(buf.samplesPerPacket, 0), arrivalTimeMs = 120))
        assertEquals(1L, buf.latePacketsDropped())
    }

    @Test
    fun upperCapTrimsOldestExcessFramesAtPresetMaxHeadroom() {
        val preset = AudioBridgeBufferPreset.LOW_LATENCY // target 15ms + headroom 20ms = 35ms (7 frames)
        val buf = AdaptiveJitterBuffer(
            frameDurationMs = 5,
            initialPreset = preset,
        )
        val frame = toneFrame(buf.samplesPerPacket, 0)
        var trimmedCount = 0
        for (i in 0 until 40) {
            val res = buf.push(i.toUInt(), frame, arrivalTimeMs = 1000L + i * 5L)
            if (res == AdaptiveJitterBuffer.PushResult.OVERFLOW_TRIMMED) trimmedCount++
        }
        assertTrue(trimmedCount > 0, "Expected overflow trimming above target+maxHeadroomMs")
        assertTrue(
            buf.currentBufferDepthMs() <= buf.effectiveTargetMs() + preset.maxHeadroomMs,
            "Expected depth <= ${buf.effectiveTargetMs() + preset.maxHeadroomMs}ms, got ${buf.currentBufferDepthMs()}ms",
        )
        assertTrue(buf.overflowFramesDropped() > 0)
    }

    @Test
    fun plcConcealsOneToTwoFramesAndDecaysToSilenceForThreeOrMore() {
        val buf = AdaptiveJitterBuffer(
            frameDurationMs = 5,
            initialPreset = AudioBridgeBufferPreset.LOW_LATENCY,
        )
        val out = ShortArray(buf.samplesPerPacket)

        // Prime 4 clean frames
        for (i in 0 until 4) {
            buf.push(i.toUInt(), toneFrame(buf.samplesPerPacket, i), arrivalTimeMs = 100L + i * 5L)
        }
        for (i in 0 until 4) {
            assertEquals(AdaptiveJitterBuffer.PopResult.AUDIO_FRAME, buf.pop(out))
        }
        val cleanRms = rms(out)
        assertTrue(cleanRms > 8_000.0)

        // Loss #1 and #2: WSOLA/mirrored-tail PLC maintains audible energy
        assertEquals(AdaptiveJitterBuffer.PopResult.PLC_CONCEALED, buf.pop(out))
        val plc1Rms = rms(out)
        assertTrue(plc1Rms > cleanRms * 0.4, "PLC frame 1 should conceal smoothly, got rms=$plc1Rms")

        assertEquals(AdaptiveJitterBuffer.PopResult.PLC_CONCEALED, buf.pop(out))
        val plc2Rms = rms(out)
        assertTrue(plc2Rms > cleanRms * 0.25, "PLC frame 2 should still be active, got rms=$plc2Rms")

        // Loss #3..#14 (60ms total decay): exponential decay toward silence
        var decayStartRms = 0.0
        var decayEndRms = Double.MAX_VALUE
        for (lossIdx in 3..15) {
            assertEquals(AdaptiveJitterBuffer.PopResult.PLC_DECAY_SILENCE, buf.pop(out))
            val r = rms(out)
            if (lossIdx == 3) decayStartRms = r
            if (lossIdx == 15) decayEndRms = r
        }
        assertTrue(decayStartRms > 500.0)
        assertTrue(decayEndRms < 1.0, "Expected full decay to silence after ~60ms, got rms=$decayEndRms")
    }

    @Test
    fun lowLatencyBurstExpansionStaysCappedAtScreenOnAndScreenOffLimitsAndShrinksFast() {
        val buf = AdaptiveJitterBuffer(
            frameDurationMs = 5,
            initialPreset = AudioBridgeBufferPreset.LOW_LATENCY, // 15 ms, screen-on cap 40 ms, screen-off cap 60 ms
        )
        val frame = toneFrame(buf.samplesPerPacket, 0)
        var t = 1_000L
        var seq = 0u
        repeat(10) {
            buf.push(seq++, frame, arrivalTimeMs = t, screenInteractive = true)
            t += 5L
        }
        assertEquals(15, buf.effectiveTargetMs())
        assertEquals(0L, buf.psmExpansionCount())

        // Simulate severe 140 ms Wi-Fi blip while screen is ON -> must stay <= 40 ms (never 150-250 ms)
        t += 140L
        buf.push(seq++, frame, arrivalTimeMs = t, screenInteractive = true)
        val expandedScreenOn = buf.effectiveTargetMs()
        assertTrue(
            expandedScreenOn in 16..AudioBridgeBufferPreset.LOW_LATENCY.maxScreenOnTargetMs,
            "Expected Low Latency screen-on target in 16..40ms, got $expandedScreenOn",
        )
        assertEquals(1L, buf.psmExpansionCount())

        // Steady 5 ms arrivals for 4.5 s (1.5 s hold + 2.5 s shrink @ 10 ms/s) -> back to 15 ms
        val out = ShortArray(buf.samplesPerPacket)
        repeat(900) {
            t += 5L
            buf.push(seq++, frame, arrivalTimeMs = t, screenInteractive = true)
            buf.pop(out)
        }
        assertEquals(15, buf.effectiveTargetMs(), "Expected rapid shrink back to base 15ms")

        // Screen-off 140 ms burst stays <= 60 ms
        t += 140L
        buf.push(seq++, frame, arrivalTimeMs = t, screenInteractive = false)
        assertTrue(
            buf.effectiveTargetMs() in 16..AudioBridgeBufferPreset.LOW_LATENCY.maxScreenOffTargetMs,
            "Expected Low Latency screen-off target in 16..60ms, got ${buf.effectiveTargetMs()}",
        )
    }

    @Test
    fun psmBurstExpandsWithinBalancedCapAndShrinksWhenStable() {
        val buf = AdaptiveJitterBuffer(
            frameDurationMs = 5,
            initialPreset = AudioBridgeBufferPreset.BALANCED, // 35 ms, screen-off cap 110 ms
        )
        val frame = toneFrame(buf.samplesPerPacket, 0)
        var t = 1_000L
        var seq = 0u
        repeat(10) {
            buf.push(seq++, frame, arrivalTimeMs = t, screenInteractive = false)
            t += 5L
        }
        assertEquals(35, buf.effectiveTargetMs())

        // Simulate screen-off 802.11 PSM 140 ms burst gap
        t += 140L
        buf.push(seq++, frame, arrivalTimeMs = t, screenInteractive = false)
        val expanded = buf.effectiveTargetMs()
        assertTrue(
            expanded in 50..AudioBridgeBufferPreset.BALANCED.maxScreenOffTargetMs,
            "Expected Balanced screen-off expansion in 50..110ms, got $expanded",
        )
        assertTrue(buf.psmExpansionCount() >= 1L)

        // Feed steady 5 ms arrivals for 6 seconds -> shrinks back toward 35 ms
        val out = ShortArray(buf.samplesPerPacket)
        repeat(1200) {
            t += 5L
            buf.push(seq++, frame, arrivalTimeMs = t, screenInteractive = false)
            buf.pop(out)
        }
        assertTrue(buf.effectiveTargetMs() < expanded, "Expected fast shrink from $expanded, got ${buf.effectiveTargetMs()}")
    }

    @Test
    fun silenceKeepaliveGapDoesNotInflateEffectiveTargetOrJitter() {
        val buf = AdaptiveJitterBuffer(
            frameDurationMs = 5,
            initialPreset = AudioBridgeBufferPreset.LOW_LATENCY,
        )
        val frame = toneFrame(buf.samplesPerPacket, 0)
        var t = 1_000L
        var seq = 0u
        repeat(10) {
            buf.push(seq++, frame, arrivalTimeMs = t, screenInteractive = true)
            t += 5L
        }
        assertEquals(15, buf.effectiveTargetMs())

        // Sender goes silent and sends keepalives spaced 300 ms apart
        repeat(4) {
            t += 300L
            buf.push(seq++, ShortArray(0), isSilenceKeepalive = true, arrivalTimeMs = t, screenInteractive = true)
        }
        assertEquals(15, buf.effectiveTargetMs(), "Silence keepalives must not inflate effectiveTargetMs")
        assertEquals(0L, buf.psmExpansionCount(), "Silence keepalives must not increment psmExpansionCount")
        assertTrue(buf.jitterMs() < 1f, "Silence keepalives must not spike jitter, got ${buf.jitterMs()}")

        // Resuming audio right after silence must not falsely trigger a burst expansion
        repeat(5) {
            t += 5L
            buf.push(seq++, frame, arrivalTimeMs = t, screenInteractive = true)
        }
        assertEquals(15, buf.effectiveTargetMs(), "Audio resume after silence must not inflate effectiveTargetMs")
        assertEquals(0L, buf.psmExpansionCount())
    }

    @Test
    fun updatePresetFromStableToLowLatencyImmediatelyLowersTargetAndTrimsBacklog() {
        val buf = AdaptiveJitterBuffer(
            frameDurationMs = 5,
            initialPreset = AudioBridgeBufferPreset.STABLE, // 65 ms = 13 frames
        )
        val out = ShortArray(buf.samplesPerPacket)

        // Prime STABLE (13 frames) and exit priming with 1 pop -> 12 frames (60 ms) queued
        for (i in 0 until 13) {
            buf.push(i.toUInt(), toneFrame(buf.samplesPerPacket, i), arrivalTimeMs = 1_000L + i * 5L)
        }
        assertEquals(AdaptiveJitterBuffer.PopResult.AUDIO_FRAME, buf.pop(out))
        assertFalse(buf.isPriming())
        assertEquals(65, buf.effectiveTargetMs())
        assertEquals(60, buf.currentBufferDepthMs())

        // Switch STABLE -> LOW_LATENCY mid-stream
        buf.updatePreset(AudioBridgeBufferPreset.LOW_LATENCY)
        assertEquals(15, buf.effectiveTargetMs())
        assertTrue(
            buf.currentBufferDepthMs() <= (buf.effectiveTargetFrames() + 1) * 5,
            "Expected immediate trim to <= 20ms, got ${buf.currentBufferDepthMs()}ms",
        )
        assertTrue(buf.overflowFramesDropped() > 0L, "Expected surplus frames to be trimmed immediately")
        assertEquals(AdaptiveJitterBuffer.PopResult.AUDIO_FRAME, buf.pop(out))
        assertTrue(rms(out) > 5_000.0)
    }

    @Test
    fun primingExitTrimsStaleStartupPileupToTargetPlusOne() {
        val buf = AdaptiveJitterBuffer(
            frameDurationMs = 5,
            initialPreset = AudioBridgeBufferPreset.LOW_LATENCY, // 15 ms = 3 frames
        )
        val out = ShortArray(buf.samplesPerPacket)

        // 7 frames (35 ms) arrive before audio thread starts popping
        for (i in 0 until 7) {
            buf.push(i.toUInt(), toneFrame(buf.samplesPerPacket, i), arrivalTimeMs = 1_000L + i * 5L)
        }
        assertTrue(buf.isPriming())
        assertEquals(35, buf.currentBufferDepthMs())

        // First pop exits priming, trims surplus to target+1 (4 frames), and plays 1 -> 3 frames (15 ms) left
        assertEquals(AdaptiveJitterBuffer.PopResult.AUDIO_FRAME, buf.pop(out))
        assertFalse(buf.isPriming())
        assertEquals(15, buf.currentBufferDepthMs())
        assertTrue(buf.overflowFramesDropped() >= 3L)
    }

    @Test
    fun rfc3550JitterEliminatesFakeJitterFromPairedTenMsArrivals() {
        val bufLegacy = AdaptiveJitterBuffer(
            frameDurationMs = 5,
            initialPreset = AudioBridgeBufferPreset.LOW_LATENCY,
        )
        val bufRfc = AdaptiveJitterBuffer(
            frameDurationMs = 5,
            initialPreset = AudioBridgeBufferPreset.LOW_LATENCY,
        )
        val frame = toneFrame(bufRfc.samplesPerPacket, 0)
        val outLegacy = ShortArray(bufLegacy.samplesPerPacket)
        val outRfc = ShortArray(bufRfc.samplesPerPacket)

        // Simulate Windows WASAPI 10 ms callbacks delivering 2x5ms packets back-to-back (0ms / 10ms gaps)
        var seq = 0u
        for (batch in 0 until 80) {
            val batchTime = 1_000L + batch * 10L
            val batchTs = (batch * 10).toUInt()
            // Packet 1 of batch (arrives 10 ms after previous batch)
            bufLegacy.push(seq, frame, arrivalTimeMs = batchTime)
            bufRfc.push(seq, frame, arrivalTimeMs = batchTime, packetTimestampMs = batchTs, hasPacketTimestamp = true)
            seq++
            // Packet 2 of batch (arrives 0-1 ms after packet 1 in same WASAPI burst)
            val secondArrival = batchTime + (batch % 2)
            bufLegacy.push(seq, frame, arrivalTimeMs = secondArrival)
            bufRfc.push(seq, frame, arrivalTimeMs = secondArrival, packetTimestampMs = batchTs, hasPacketTimestamp = true)
            seq++

            bufLegacy.pop(outLegacy)
            bufLegacy.pop(outLegacy)
            bufRfc.pop(outRfc)
            bufRfc.pop(outRfc)
        }

        assertTrue(
            bufLegacy.jitterMs() >= 4.0f,
            "Expected legacy inter-arrival jitter >= 4.0ms on 0ms/10ms batches, got ${bufLegacy.jitterMs()}",
        )
        assertTrue(
            bufRfc.jitterMs() <= 2.0f,
            "Expected RFC 3550 jitter <= 2.0ms on paired 2x5ms batches, got ${bufRfc.jitterMs()}",
        )
    }

    @Test
    fun silenceKeepaliveOutputsSilenceFrameWithoutCountingAsLoss() {
        val buf = AdaptiveJitterBuffer(
            frameDurationMs = 5,
            initialPreset = AudioBridgeBufferPreset.LOW_LATENCY,
        )
        val out = ShortArray(buf.samplesPerPacket)
        for (i in 0 until 4) {
            buf.push(i.toUInt(), ShortArray(0), isSilenceKeepalive = true, arrivalTimeMs = 100L + i * 5L)
        }
        assertEquals(AdaptiveJitterBuffer.PopResult.SILENCE_FRAME, buf.pop(out))
        assertTrue(out.all { abs(it.toInt()) == 0 })
        assertEquals(0f, buf.packetLossPct())
    }

    @Test
    fun recoversFromEmptyBufferBurstAheadOfSenderWithoutPermanentLateDropLivelock() {
        val buf = AdaptiveJitterBuffer(
            frameDurationMs = 5,
            initialPreset = AudioBridgeBufferPreset.LOW_LATENCY, // 20 ms = 4 frames
        )
        val out = ShortArray(buf.samplesPerPacket)

        // Prime 4 frames (seq 0..3)
        for (i in 0 until 4) {
            buf.push(i.toUInt(), toneFrame(buf.samplesPerPacket, i), arrivalTimeMs = 100L + i * 5L)
        }
        // Simulate empty AudioTrack draining 16 frames immediately (pushes nextPlaySeq to 16, queuedCount = 0)
        repeat(16) {
            buf.pop(out)
        }

        // Subsequent real packets seq 4..15 arrive while empty -> buffer must re-anchor and resume audio
        var reanchored = false
        for (i in 4..15) {
            val res = buf.push(i.toUInt(), toneFrame(buf.samplesPerPacket, i), arrivalTimeMs = 120L + (i - 4) * 5L)
            if (res == AdaptiveJitterBuffer.PushResult.ACCEPTED) {
                reanchored = true
            }
        }
        assertTrue(reanchored, "Expected jitter buffer to re-anchor instead of permanently dropping late packets")
        assertEquals(AdaptiveJitterBuffer.PopResult.AUDIO_FRAME, buf.pop(out))
        assertTrue(rms(out) > 5_000.0)
    }

    @Test
    fun reEntersPrimingAfterSustainedStarvationSoNextPacketResumes() {
        val buf = AdaptiveJitterBuffer(
            frameDurationMs = 5,
            initialPreset = AudioBridgeBufferPreset.LOW_LATENCY,
        )
        val out = ShortArray(buf.samplesPerPacket)

        // Prime and play 4 frames
        for (i in 0 until 4) {
            buf.push(i.toUInt(), toneFrame(buf.samplesPerPacket, i), arrivalTimeMs = 100L + i * 5L)
        }
        repeat(4) {
            assertEquals(AdaptiveJitterBuffer.PopResult.AUDIO_FRAME, buf.pop(out))
        }

        // Sustained starvation (20 missing frames with empty queue) re-enters priming
        repeat(20) {
            buf.pop(out)
        }
        assertTrue(buf.isPriming())

        // Fresh frames at any sequence resume cleanly
        for (i in 10..13) {
            assertEquals(
                AdaptiveJitterBuffer.PushResult.ACCEPTED,
                buf.push(i.toUInt(), toneFrame(buf.samplesPerPacket, i), arrivalTimeMs = 120L + (i - 10) * 5L),
            )
        }
        assertEquals(AdaptiveJitterBuffer.PopResult.AUDIO_FRAME, buf.pop(out))
        assertTrue(rms(out) > 5_000.0)
    }

    @Test
    fun controlPacketSeqSkippedWithoutPlcOrFakeLoss() {
        val buf = AdaptiveJitterBuffer(
            frameDurationMs = 5,
            initialPreset = AudioBridgeBufferPreset.LOW_LATENCY, // 15 ms = 3 frames
        )
        val out = ShortArray(buf.samplesPerPacket)

        // Audio seqs 0, 1, 2, then a ping echo consumes seq 3, then audio seqs 4, 5
        buf.push(0u, toneFrame(buf.samplesPerPacket, 0), arrivalTimeMs = 1_000L, packetTimestampMs = 0u, hasPacketTimestamp = true)
        buf.push(1u, toneFrame(buf.samplesPerPacket, 1), arrivalTimeMs = 1_005L, packetTimestampMs = 5u, hasPacketTimestamp = true)
        buf.push(2u, toneFrame(buf.samplesPerPacket, 2), arrivalTimeMs = 1_010L, packetTimestampMs = 10u, hasPacketTimestamp = true)
        buf.markControlPacket(3u)
        buf.push(4u, toneFrame(buf.samplesPerPacket, 3), arrivalTimeMs = 1_015L, packetTimestampMs = 15u, hasPacketTimestamp = true)
        buf.push(5u, toneFrame(buf.samplesPerPacket, 4), arrivalTimeMs = 1_020L, packetTimestampMs = 20u, hasPacketTimestamp = true)

        // Buffer depth must count only the 5 audio frames (25 ms), not the control seq 3
        assertEquals(25, buf.currentBufferDepthMs())

        // Pop all 5 audio frames seamlessly across seq 3 with 0% loss and no PLC
        repeat(5) {
            assertEquals(AdaptiveJitterBuffer.PopResult.AUDIO_FRAME, buf.pop(out))
            assertTrue(rms(out) > 5_000.0)
        }
        assertEquals(0f, buf.packetLossPct())
        assertEquals(15, buf.effectiveTargetMs())
        assertEquals(0L, buf.psmExpansionCount())
    }

    @Test
    fun softRebufferClearsStaleControlSkipStateSoResumedDepthIsExact() {
        val buf = AdaptiveJitterBuffer(
            frameDurationMs = 5,
            initialPreset = AudioBridgeBufferPreset.LOW_LATENCY, // 15 ms = 3 frames
        )
        val out = ShortArray(buf.samplesPerPacket)

        // Prime and play 3 frames (seq 0..2), then mark a control seq ahead (seq 40) before a dropout
        for (i in 0 until 3) {
            buf.push(i.toUInt(), toneFrame(buf.samplesPerPacket, i), arrivalTimeMs = 1_000L + i * 5L)
        }
        repeat(3) {
            assertEquals(AdaptiveJitterBuffer.PopResult.AUDIO_FRAME, buf.pop(out))
        }
        buf.markControlPacket(40u)

        // Sustained starvation (20 missing frames with empty queue) triggers soft rebuffer
        repeat(20) {
            buf.pop(out)
        }
        assertTrue(buf.isPriming())

        // Resume at seq 40 and seq 42 (gap at 41): if controlSkipCount leaked (== 1), span would be
        // 3 - 1 = 2 frames (10 ms) instead of 3 frames (15 ms), and stale slotControlSkip[40] would
        // skip seq 40 instead of playing it.
        buf.push(40u, toneFrame(buf.samplesPerPacket, 0), arrivalTimeMs = 1_015L)
        buf.push(42u, toneFrame(buf.samplesPerPacket, 2), arrivalTimeMs = 1_020L)
        assertEquals(15, buf.currentBufferDepthMs())

        buf.push(41u, toneFrame(buf.samplesPerPacket, 1), arrivalTimeMs = 1_025L)
        assertEquals(AdaptiveJitterBuffer.PopResult.AUDIO_FRAME, buf.pop(out))
        assertFalse(buf.isPriming())
        assertTrue(rms(out) > 5_000.0)
    }
}
