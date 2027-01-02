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

package org.spotube.spotube.modules.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.LoopState
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.audioplayer.crossfade.NowPlayingDisplay
import org.spotube.spotube.core.audioplayer.crossfade.QueueNeighbours
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.player_fallback_artists
import spotube.composeapp.generated.resources.player_fallback_title
import spotube.composeapp.generated.resources.player_unknown_album
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

internal data class PlayerArtist(
    val id: String?,
    val name: String,
)

internal data class PlayerUiState(
    val queue: List<QueueEntry> = emptyList(),
    val currentQueueEntry: QueueEntry? = null,
    /** What skipping leads to, shown while swiping. */
    val neighbours: QueueNeighbours = QueueNeighbours(),
    val skippedBack: Boolean = false,
    val title: String = "No-op track title",
    val artists: String = "No-op artists",
    val artistList: List<PlayerArtist> = emptyList(),
    val album: String = "",
    val position: Duration = 0.milliseconds,
    val bufferingPosition: Duration = 0.milliseconds,
    val actualDuration: Duration = 0.milliseconds,
    val metadataDuration: Duration = 0.milliseconds,
    val playerState: PlayerState = PlayerState.IDLE,
    val loopState: LoopState = LoopState.NONE,
    val isShuffling: Boolean = false,
    val volume: Float = 0f,
) {
    val isPlaying: Boolean get() = playerState == PlayerState.PLAYING
    val isBuffering: Boolean get() = playerState == PlayerState.BUFFERING

    val coverModel: Any? get() = currentQueueEntry?.artworkModel
    val displayDuration: Duration
        get() = if (actualDuration.inWholeMilliseconds > 0L) actualDuration else metadataDuration
    val seekDuration: Duration
        get() = if (actualDuration.inWholeMilliseconds > 0L) actualDuration else Duration.ZERO
    val progress: Float
        get() = playbackProgress(position, seekDuration)
    val bufferedProgress: Float
        get() = playbackProgress(bufferingPosition, seekDuration)

    fun toDebugString(): String {
        return """
            PlayerUiState(
              queue=${queue.map { it.displayTitle() }},
              currentQueueEntry=${currentQueueEntry?.displayTitle()},
              title='$title', artists='$artists',
              album='$album', coverModel=${coverModel?.let { it::class.simpleName }},
              position=$position, actualDuration=$actualDuration, metadataDuration=$metadataDuration,
              playerState=$playerState, loopState=$loopState, isShuffling=$isShuffling, volume=$volume
            )
            """.trimIndent()
    }
}

internal fun playbackProgress(
    position: Duration,
    duration: Duration,
): Float {
    val durationMs = duration.inWholeMilliseconds
    if (durationMs <= 0L) return 0f
    return (position.inWholeMilliseconds.toFloat() / durationMs).coerceIn(0f, 1f)
}

@Composable
internal fun rememberPlayerUiState(
    audioPlayer: AudioPlayerInterface,
    audioPlayerQueue: AudioPlayerQueue,
    nowPlaying: NowPlayingDisplay = koinInject(),
    observePosition: Boolean = true,
): PlayerUiState {
    val queue by audioPlayerQueue.queueFlow.collectAsState(initial = emptyList())
    // Track and progress as shown: a crossfade keeps the outgoing track up until its midpoint.
    val shown by nowPlaying.shown.collectAsState()
    val playerState by audioPlayer.playerStateFlow.collectAsState()
    val position = if (observePosition) nowPlaying.position.collectAsState().value else Duration.ZERO
    val bufferingPosition =
        if (observePosition) {
            audioPlayer.bufferingPositionFlow.collectAsState().value
        } else {
            Duration.ZERO
        }
    val duration by nowPlaying.duration.collectAsState()
    val loopState by audioPlayer.loopStateFlow.collectAsState()
    val isShuffling by audioPlayer.shuffleModeFlow.collectAsState()
    val volume by audioPlayer.volumeFlow.collectAsState()

    val state =
        PlayerUiState(
            queue = queue,
            neighbours = shown.neighbours,
            skippedBack = shown.skippedBack,
            position = position,
            bufferingPosition = bufferingPosition,
            actualDuration = duration,
            playerState = playerState,
            loopState = loopState,
            isShuffling = isShuffling,
            volume = volume,
        ).showing(shown.entry)

//    val logger = rememberLogger<PlayerUiState>()
//    logger.d { state.toDebugString() }
    return state
}

/** The same player with [entry]'s title, artists and artwork. */
@Composable
internal fun PlayerUiState.showing(entry: QueueEntry?): PlayerUiState {
    val fallbackTitle = stringResource(Res.string.player_fallback_title)
    val fallbackArtists = stringResource(Res.string.player_fallback_artists)
    val unknownAlbum = stringResource(Res.string.player_unknown_album)
    return copy(
        currentQueueEntry = entry,
        title = entry?.displayTitle().orEmpty().ifBlank { fallbackTitle },
        artists = entry?.displayArtists().orEmpty().ifBlank { fallbackArtists },
        artistList = entry?.displayArtistList().orEmpty(),
        album = entry?.displayAlbum(unknownAlbum).orEmpty(),
        metadataDuration = (entry?.durationInMilliseconds() ?: 0L).milliseconds,
    )
}

private fun QueueEntry.displayTitle(): String {
    return when (this) {
        is QueueEntry.StreamingTrack -> track.title
        is QueueEntry.LocalTrack -> name
    }
}

private fun QueueEntry.displayArtists(): String {
    return when (this) {
        is QueueEntry.StreamingTrack -> track.artists.joinToString(", ") { artist -> artist.name }
        is QueueEntry.LocalTrack -> artists.joinToString(", ")
    }
}

private fun QueueEntry.displayArtistList(): List<PlayerArtist> {
    return when (this) {
        is QueueEntry.StreamingTrack -> track.artists.map { PlayerArtist(it.id, it.name) }

        // Local tracks have no artist ids, so they are shown but not navigable.
        is QueueEntry.LocalTrack -> artists.map { PlayerArtist(id = null, name = it) }
    }
}

private fun QueueEntry.displayAlbum(unknownAlbum: String): String {
    return when (this) {
        is QueueEntry.StreamingTrack -> track.album?.title ?: unknownAlbum
        is QueueEntry.LocalTrack -> album.orEmpty()
    }
}

private fun QueueEntry.durationInMilliseconds(): Long {
    return when (this) {
        is QueueEntry.StreamingTrack -> track.durationMs
        is QueueEntry.LocalTrack -> duration
    }
}
