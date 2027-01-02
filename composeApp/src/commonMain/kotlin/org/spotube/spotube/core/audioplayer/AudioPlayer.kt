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

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import org.spotube.spotube.core.audioplayer.crossfade.CrossfadeSupport
import org.spotube.spotube.core.audioplayer.equalizer.EqualizerCurve
import org.spotube.spotube.core.audioplayer.output.AudioOutputControl
import kotlin.time.Duration

interface AudioPlayerInterface {
    //    // Playback
    suspend fun play()

    suspend fun pause()

    suspend fun stop()

    suspend fun seekTo(position: Duration)

    suspend fun loop(state: LoopState)

    suspend fun shuffle(enabled: Boolean)

    // Playlist management
    suspend fun load(
        playlist: List<MediaItem>,
        autoPlay: Boolean,
        startPosition: Int,
    )

    /**
     * [load] with the first track starting at [startAt]. Players do it in one step: a seek after the
     * load can hit another track if the user skips in between, and iOS ignores it while VLC opens.
     */
    suspend fun load(
        playlist: List<MediaItem>,
        autoPlay: Boolean,
        startPosition: Int,
        startAt: Duration,
    ) {
        load(playlist, autoPlay, startPosition)
        seekTo(startAt)
    }

    suspend fun addMediaItem(mediaItem: MediaItem)

    suspend fun addMediaItems(mediaItems: List<MediaItem>) {
        mediaItems.forEach { addMediaItem(it) }
    }

    suspend fun insertMediaItemAtNextIndex(mediaItem: MediaItem)

    suspend fun insertMediaItemsAtNextIndex(mediaItems: List<MediaItem>) {
        mediaItems.asReversed().forEach { insertMediaItemAtNextIndex(it) }
    }

    suspend fun removeMediaItem(mediaItem: MediaItem)

    suspend fun moveMediaItem(
        fromIndex: Int,
        toIndex: Int,
    )

    suspend fun skipToNext()

    suspend fun skipToPrevious()

    suspend fun jumpTo(index: Int)

    /**
     * Jumps to [index]; [autoPlay] chooses whether playback should run afterwards. Platforms with
     * their own queue/engine can override this; the default keeps the existing jump-then-play
     * behavior (players that preserve playWhenReady stay paused when [autoPlay] is false).
     */
    suspend fun jumpTo(
        index: Int,
        autoPlay: Boolean,
    ) {
        jumpTo(index)
        if (autoPlay) play()
    }

    // State as flows StateFlow

    val playerStateFlow: StateFlow<PlayerState>
    val currentMediaItemFlow: StateFlow<MediaItem?>
    val playlistFlow: StateFlow<List<MediaItem>>

    /** Where the current item is in the playlist, as the same track may be in it twice; null where the player can't tell. */
    val currentIndexFlow: StateFlow<Int>? get() = null
    val durationFlow: StateFlow<Duration>
    val positionFlow: StateFlow<Duration>
    val bufferingPositionFlow: StateFlow<Duration>
    val loopStateFlow: StateFlow<LoopState>
    val shuffleModeFlow: StateFlow<Boolean>
    val playbackSpeedFlow: StateFlow<Float>
    val volumeFlow: StateFlow<Float>
    val completionFlow: Flow<Unit>
    val errorFlow: Flow<Throwable>

    suspend fun setVolume(volume: Float)

    suspend fun setPlaybackSpeed(speed: Float)

    /**
     * Applies [curve] to everything this player outputs from now on, including the current track;
     * null removes the equalizer. Driven by `EqualizerService`, never call it from UI code.
     */
    suspend fun setEqualizer(curve: EqualizerCurve?)

    /** Hooks for `CrossfadeService`; null where the player can't crossfade. */
    val crossfadeSupport: CrossfadeSupport? get() = null

    /** Output routing (which device plays); null where the player can't tell. */
    val outputControl: AudioOutputControl? get() = null

    /**
     * Loudness normalization (`NormalizationService`): the player asks [source] for each track's
     * gain as the track starts and keeps it for the whole track (also for a crossfade's tail).
     * Setting it re-applies the gain to the current track. Null plays every track unchanged.
     */
    fun setTrackGainSource(source: TrackGainSource?) {}

    fun isDisposed(): Boolean

    fun dispose() // Clean up resources when done. The player should not be used after this is called.
}

@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
expect class AudioPlayer(
    context: Any,
) : AudioPlayerInterface {
    val context: Any // Optional context for platform-specific implementations (e.g., Android Context)

    override suspend fun play()

    override suspend fun pause()

    override suspend fun stop()

    override suspend fun seekTo(position: Duration)

    override suspend fun loop(state: LoopState)

    override suspend fun shuffle(enabled: Boolean)

    override suspend fun load(
        playlist: List<MediaItem>,
        autoPlay: Boolean,
        startPosition: Int,
    )

    override suspend fun addMediaItem(mediaItem: MediaItem)

    override suspend fun addMediaItems(mediaItems: List<MediaItem>)

    override suspend fun insertMediaItemAtNextIndex(mediaItem: MediaItem)

    override suspend fun insertMediaItemsAtNextIndex(mediaItems: List<MediaItem>)

    override suspend fun removeMediaItem(mediaItem: MediaItem)

    override suspend fun moveMediaItem(
        fromIndex: Int,
        toIndex: Int,
    )

    override suspend fun skipToNext()

    override suspend fun skipToPrevious()

    override suspend fun jumpTo(index: Int)

    override val playerStateFlow: StateFlow<PlayerState>
    override val currentMediaItemFlow: StateFlow<MediaItem?>
    override val playlistFlow: StateFlow<List<MediaItem>>
    override val durationFlow: StateFlow<Duration>
    override val positionFlow: StateFlow<Duration>
    override val bufferingPositionFlow: StateFlow<Duration>
    override val loopStateFlow: StateFlow<LoopState>
    override val shuffleModeFlow: StateFlow<Boolean>
    override val playbackSpeedFlow: StateFlow<Float>
    override val volumeFlow: StateFlow<Float>
    override val completionFlow: Flow<Unit>
    override val errorFlow: Flow<Throwable>

    override suspend fun setVolume(volume: Float)

    override suspend fun setPlaybackSpeed(speed: Float)

    override suspend fun setEqualizer(curve: EqualizerCurve?)

    override val crossfadeSupport: CrossfadeSupport?
    override val outputControl: AudioOutputControl?

    override fun setTrackGainSource(source: TrackGainSource?)

    override fun isDisposed(): Boolean

    override fun dispose()
}
