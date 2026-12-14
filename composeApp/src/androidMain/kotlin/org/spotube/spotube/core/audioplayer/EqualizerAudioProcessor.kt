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

package org.spotube.spotube.core.audioplayer

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import org.spotube.spotube.core.audioplayer.equalizer.EqualizerCurve
import org.spotube.spotube.core.audioplayer.equalizer.EqualizerDsp
import java.nio.ByteBuffer

/**
 * ExoPlayer stage that runs [EqualizerDsp] on decoded PCM. Used instead of
 * `android.media.audiofx.Equalizer`, whose band count and frequencies differ per device and which
 * some OEM builds lack, so the curve matches libVLC's on desktop and iOS.
 *
 * It stays active for 16-bit and float PCM even while the equalizer is off (then it only copies),
 * so turning it on takes effect immediately instead of at the next track.
 *
 * It also applies the crossfade's gain ([GainEnvelope]), by the media position of each sample. Gain
 * set any other way is either heard late (ExoPlayer queues processed audio up to ~0.75 s ahead) or,
 * for the player's output volume, ignored on some devices: both tracks then played at full volume.
 */
@UnstableApi
internal class EqualizerAudioProcessor : BaseAudioProcessor() {
    /** Written from any thread by [setCurve], picked up on the audio thread. */
    @Volatile
    private var pendingCurve: EqualizerCurve? = null

    @Volatile
    private var curveChanged = true

    private var dsp: EqualizerDsp? = null

    /** The curve last set, for a crossfade's tail player to copy. */
    val curve: EqualizerCurve? get() = pendingCurve

    /** Gain for the current stream; replaced at every flush (seek, track change). */
    @Volatile
    private var envelope: GainEnvelope? = null

    /** Gain for the next stream that starts at the beginning of a track, see [armForNextTrack]. */
    @Volatile
    private var armed: GainEnvelope? = null

    /** Gain kept across flushes, for a tail player: it only ever plays the end of one track. */
    @Volatile
    private var fixedEnvelope: GainEnvelope? = null

    /**
     * Loudness normalization gain of the track being processed (linear, may exceed 1). Set on the
     * playback thread as each track's audio starts (`TrackAwareAudioRenderer`), so it changes
     * exactly at the track boundary.
     */
    @Volatile
    var trackGain = 1f

    /** Media position of the first sample after the last flush. Audio thread only. */
    private var streamStartUs = 0L
    private var framesSinceFlush = 0L

    /** The media period of the stream in [streamStartUs]; audio thread only. */
    private var lastPeriodUid: Any? = null

    /** Applies [envelope] to the stream playing now (until the next flush). */
    fun setEnvelope(envelope: GainEnvelope?) {
        this.envelope = envelope
    }

    /** Applies [envelope] to the streams that start within the first half second of a track. */
    fun armForNextTrack(envelope: GainEnvelope?) {
        armed = envelope
    }

    /** Applies [envelope] to everything from now on, flushes included. */
    fun setFixedEnvelope(envelope: GainEnvelope?) {
        fixedEnvelope = envelope
    }

    /** Back to plain playback: no crossfade gain. */
    fun clearEnvelopes() {
        armed = null
        envelope = null
        fixedEnvelope = null
    }

    fun setCurve(curve: EqualizerCurve?) {
        pendingCurve = curve
        curveChanged = true
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val output = replaceOutputBuffer(remaining)
        val dsp = currentDsp()
        val gainEnvelope = fixedEnvelope ?: envelope
        val trackGain = trackGain
        val channels = dsp.channelCount
        val sampleRate = inputAudioFormat.sampleRate
        if (dsp.isBypassed && gainEnvelope == null && trackGain == 1f) {
            framesSinceFlush += remaining / (inputAudioFormat.bytesPerFrame.coerceAtLeast(1))
            output.put(inputBuffer)
        } else if (inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT) {
            var channel = 0
            var gain = 1f
            while (inputBuffer.remaining() >= Float.SIZE_BYTES) {
                if (channel == 0) gain = gainAt(gainEnvelope, sampleRate) * trackGain
                val sample = inputBuffer.getFloat()
                output.putFloat((if (dsp.isBypassed) sample else dsp.process(sample, channel)) * gain)
                channel = (channel + 1) % channels
            }
        } else {
            var channel = 0
            var gain = 1f
            while (inputBuffer.remaining() >= Short.SIZE_BYTES) {
                if (channel == 0) gain = gainAt(gainEnvelope, sampleRate) * trackGain
                val sample = inputBuffer.getShort() / PCM_16_SCALE
                val processed = (if (dsp.isBypassed) sample else dsp.process(sample, channel)) * gain
                output.putShort((processed * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
                channel = (channel + 1) % channels
            }
        }
        // A trailing partial sample can't be filtered; pass it through so no bytes are lost.
        if (inputBuffer.hasRemaining()) output.put(inputBuffer)
        output.flip()
    }

    /** The filter for the configured format, with the latest curve applied. Audio thread only. */
    private fun currentDsp(): EqualizerDsp {
        val format = inputAudioFormat
        val existing = dsp?.takeIf { it.sampleRate == format.sampleRate && it.channelCount == format.channelCount }
        val current = existing ?: EqualizerDsp(format.sampleRate, format.channelCount).also {
            dsp = it
            curveChanged = true
        }
        if (curveChanged) {
            curveChanged = false
            current.setCurve(pendingCurve)
        }
        return current
    }

    /**
     * The envelope's gain for the next frame, advancing the frame count. Evaluated once every
     * [GAIN_BLOCK_FRAMES] frames (~1 ms): fine enough for any fade, cheap enough for the audio thread.
     */
    private var blockGain = 1f

    private fun gainAt(envelope: GainEnvelope?, sampleRate: Int): Float {
        val frame = framesSinceFlush++
        if (envelope == null) return 1f
        if (frame % GAIN_BLOCK_FRAMES == 0L) {
            blockGain = envelope.gainAt(streamStartUs + frame * 1_000_000L / sampleRate.coerceAtLeast(1)).coerceIn(0f, 1f)
        }
        return blockGain
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        dsp?.reset()
        framesSinceFlush = 0
        streamStartUs = streamMetadata.positionOffsetUs.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0) ?: 0
        // A new stream: the old one's gain doesn't apply to it, except the armed fade-in, which
        // belongs to the start of the *next track*. It stays armed (ExoPlayer flushes more than
        // once when it jumps to a track) until the crossfade ends with clearEnvelopes().
        //
        // Which stream this is comes from the media period it carries, not from where it starts:
        // positionOffsetUs is the stream's position in the timeline, so it only reads as "the
        // track's first sample" for the very first track of a playlist — a seek or the second
        // track would look like the middle of one. A different period means a track change
        // (armed fade-in applies); the same one means a seek or a reconfiguration, and an
        // envelope the crossfade set for the track survives it, since it is position-based.
        val trackChanged = streamMetadata.periodUid?.let { it != lastPeriodUid }
            ?: (streamStartUs < ARMED_START_LIMIT_US)
        lastPeriodUid = streamMetadata.periodUid
        when {
            armed != null && trackChanged -> envelope = armed
            !trackChanged && envelope != null -> Unit
            else -> envelope = null
        }
    }

    override fun onReset() {
        dsp = null
        framesSinceFlush = 0
        streamStartUs = 0
        lastPeriodUid = null
    }

    private companion object {
        const val PCM_16_SCALE = 32768f
        const val GAIN_BLOCK_FRAMES = 48L
        const val ARMED_START_LIMIT_US = 500_000L
    }
}

/** A gain (0..1) for each media position, in microseconds from the start of the track. */
internal fun interface GainEnvelope {
    fun gainAt(positionUs: Long): Float
}
