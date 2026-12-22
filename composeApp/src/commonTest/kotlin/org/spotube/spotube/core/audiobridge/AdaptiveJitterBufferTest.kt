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
            initialPreset = AudioBridgeBufferPreset.LOW_LATENCY, // 20 ms = 4 frames
        )
        val out = ShortArray(buf.samplesPerPacket)

        // Wrap around u32 boundary: 0xFFFF_FFFE, 0xFFFF_FFFF, 0, 1
        val seqs = listOf(0xFFFF_FFFEu, 0xFFFF_FFFFu, 0u, 1u)
        // Push out-of-order: 0xFFFF_FFFE, 0, 0xFFFF_FFFF
        assertEquals(AdaptiveJitterBuffer.PushResult.ACCEPTED, buf.push(seqs[0], toneFrame(buf.samplesPerPacket, 0), arrivalTimeMs = 100))
        assertEquals(AdaptiveJitterBuffer.PopResult.PRIMING_SILENCE, buf.pop(out))
        assertEquals(AdaptiveJitterBuffer.PushResult.ACCEPTED, buf.push(seqs[2], toneFrame(buf.samplesPerPacket, 2), arrivalTimeMs = 105))
        assertEquals(AdaptiveJitterBuffer.PushResult.ACCEPTED, buf.push(seqs[1], toneFrame(buf.samplesPerPacket, 1), arrivalTimeMs = 110))
        assertTrue(buf.isPriming())

        // 4th frame completes pre-roll (20 ms)
        assertEquals(AdaptiveJitterBuffer.PushResult.ACCEPTED, buf.push(seqs[3], toneFrame(buf.samplesPerPacket, 3), arrivalTimeMs = 115))
        assertEquals(AdaptiveJitterBuffer.PopResult.AUDIO_FRAME, buf.pop(out))
        assertFalse(buf.isPriming())
        assertTrue(rms(out) > 5_000.0)

        // Late packet behind nextPlaySeq is dropped
        assertEquals(AdaptiveJitterBuffer.PushResult.LATE_DROPPED, buf.push(0xFFFF_FFFDu, toneFrame(buf.samplesPerPacket, 0), arrivalTimeMs = 120))
        assertEquals(1L, buf.latePacketsDropped())
    }

    @Test
    fun upperCapTrimsOldestExcessFramesAtTargetPlus100Ms() {
        val buf = AdaptiveJitterBuffer(
            frameDurationMs = 5,
            initialPreset = AudioBridgeBufferPreset.LOW_LATENCY, // target 20ms, cap = 120ms = 24 frames
        )
        val frame = toneFrame(buf.samplesPerPacket, 0)
        var trimmedCount = 0
        for (i in 0 until 40) {
            val res = buf.push(i.toUInt(), frame, arrivalTimeMs = 1000L + i * 5L)
            if (res == AdaptiveJitterBuffer.PushResult.OVERFLOW_TRIMMED) trimmedCount++
        }
        assertTrue(trimmedCount > 0, "Expected overflow trimming above target+100ms")
        assertTrue(buf.currentBufferDepthMs() <= buf.effectiveTargetMs() + 100)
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
    fun psmBurstExpandsTargetTo150To250MsAndShrinksWhenStable() {
        val buf = AdaptiveJitterBuffer(
            frameDurationMs = 5,
            initialPreset = AudioBridgeBufferPreset.BALANCED, // 40 ms
        )
        val frame = toneFrame(buf.samplesPerPacket, 0)
        var t = 1_000L
        var seq = 0u
        // Normal arrivals
        repeat(10) {
            buf.push(seq++, frame, arrivalTimeMs = t)
            t += 5L
        }
        assertEquals(40, buf.effectiveTargetMs())

        // Simulate 802.11 PSM 140 ms burst gap
        t += 140L
        buf.push(seq++, frame, arrivalTimeMs = t)
        val expanded = buf.effectiveTargetMs()
        assertTrue(expanded in 150..250, "Expected PSM burst expansion in 150..250ms, got $expanded")

        // Feed steady 5 ms arrivals for 8 seconds so jitter stabilizes and target shrinks back
        val out = ShortArray(buf.samplesPerPacket)
        repeat(1600) {
            t += 5L
            buf.push(seq++, frame, arrivalTimeMs = t)
            buf.pop(out)
        }
        assertTrue(buf.effectiveTargetMs() < expanded, "Expected gradual shrink from $expanded, got ${buf.effectiveTargetMs()}")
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
}
