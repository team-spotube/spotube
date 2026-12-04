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
        if (dsp.isBypassed) {
            output.put(inputBuffer)
        } else if (inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT) {
            var channel = 0
            while (inputBuffer.remaining() >= Float.SIZE_BYTES) {
                output.putFloat(dsp.process(inputBuffer.getFloat(), channel))
                channel = (channel + 1) % dsp.channelCount
            }
        } else {
            var channel = 0
            while (inputBuffer.remaining() >= Short.SIZE_BYTES) {
                val sample = inputBuffer.getShort() / PCM_16_SCALE
                output.putShort((dsp.process(sample, channel) * Short.MAX_VALUE).toInt().toShort())
                channel = (channel + 1) % dsp.channelCount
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

    override fun onFlush() {
        dsp?.reset()
    }

    override fun onReset() {
        dsp = null
    }

    private companion object {
        const val PCM_16_SCALE = 32768f
    }
}
