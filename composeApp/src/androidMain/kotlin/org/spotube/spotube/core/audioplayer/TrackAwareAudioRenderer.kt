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

import android.content.Context
import android.os.Handler
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.MediaSource

/**
 * The default audio renderer, plus [onOutputStream]: which playlist period (by its uid) the audio
 * sink receives next, called on the playback thread right before that period's first buffer. Gain
 * set there applies from the first sample of the new track, also across gapless transitions where
 * ExoPlayer doesn't flush the audio processors.
 */
@UnstableApi
internal class TrackAwareAudioRenderer(
    context: Context,
    codecAdapterFactory: MediaCodecAdapter.Factory,
    mediaCodecSelector: MediaCodecSelector,
    enableDecoderFallback: Boolean,
    eventHandler: Handler?,
    eventListener: AudioRendererEventListener?,
    audioSink: AudioSink,
    private val onOutputStream: (periodUid: Any) -> Unit
) : MediaCodecAudioRenderer(context, codecAdapterFactory, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, audioSink) {
    /** Input streams not yet output, oldest first: (stream offset, period uid). Playback thread. */
    private val pending = ArrayDeque<Pair<Long, Any>>()

    override fun onStreamChanged(
        formats: Array<out Format>,
        startPositionUs: Long,
        offsetUs: Long,
        mediaPeriodId: MediaSource.MediaPeriodId) {
        // Before super: for the first stream it reports the output change right away.
        pending.addLast(offsetUs to mediaPeriodId.periodUid)
        while (pending.size > MAX_PENDING) pending.removeFirst()
        super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId)
    }

    override fun onOutputStreamOffsetUsChanged(outputStreamOffsetUs: Long) {
        super.onOutputStreamOffsetUsChanged(outputStreamOffsetUs)
        val index = pending.indexOfFirst { it.first == outputStreamOffsetUs }
        if (index < 0) return
        val uid = pending[index].second
        repeat(index + 1) { pending.removeFirst() }
        onOutputStream(uid)
    }

    private companion object {
        const val MAX_PENDING = 8
    }
}
