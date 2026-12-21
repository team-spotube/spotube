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

import org.koin.compose.koinInject
import org.spotube.spotube.core.audioplayer.crossfade.NowPlayingDisplay
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import org.spotube.millennium.composables.MillenniumCircularProgress
import org.spotube.millennium.theme.MillenniumControlState
import org.spotube.millennium.theme.MillenniumTheme
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxPause
import org.spotube.spotube.resources.iconsax.IconsaxPlay
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.LoopState
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.QueueEntry
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import org.jetbrains.compose.resources.stringResource
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.player_fallback_artists
import spotube.composeapp.generated.resources.player_fallback_title
import spotube.composeapp.generated.resources.player_loading_content_description
import spotube.composeapp.generated.resources.player_pause_content_description
import spotube.composeapp.generated.resources.player_unknown_album

internal data class PlayerArtist(
    val id: String?,
    val name: String
)

internal data class PlayerUiState(
    val queue: List<QueueEntry> = emptyList(),
    val currentQueueEntry: QueueEntry? = null,
    val title: String = "No-op track title",
    val artists: String = "No-op artists",
    val artistList: List<PlayerArtist> = emptyList(),
    val album: String = "",
    val position: Duration = 0.milliseconds,
    val actualDuration: Duration = 0.milliseconds,
    val metadataDuration: Duration = 0.milliseconds,
    val playerState: PlayerState = PlayerState.IDLE,
    val loopState: LoopState = LoopState.NONE,
    val isShuffling: Boolean = false,
    val volume: Float = 0f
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

    fun toDebugString(): String {
        return """PlayerUiState(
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

internal fun playbackProgress(position: Duration, duration: Duration): Float {
    val durationMs = duration.inWholeMilliseconds
    if (durationMs <= 0L) return 0f
    return (position.inWholeMilliseconds.toFloat() / durationMs).coerceIn(0f, 1f)
}

@Composable
internal fun rememberPlayerUiState(
    audioPlayer: AudioPlayerInterface,
    audioPlayerQueue: AudioPlayerQueue,
    nowPlaying: NowPlayingDisplay = koinInject(),
    observePosition: Boolean = true
): PlayerUiState {
    val queue by audioPlayerQueue.queueFlow.collectAsState(initial = emptyList())
    // Track and progress as shown: a crossfade keeps the outgoing track up until its midpoint.
    val currentQueueEntry by nowPlaying.entry.collectAsState()
    val playerState by audioPlayer.playerStateFlow.collectAsState()
    val position = if (observePosition) nowPlaying.position.collectAsState().value else Duration.ZERO
    val duration by nowPlaying.duration.collectAsState()
    val loopState by audioPlayer.loopStateFlow.collectAsState()
    val isShuffling by audioPlayer.shuffleModeFlow.collectAsState()
    val volume by audioPlayer.volumeFlow.collectAsState()
    val metadataDuration = (currentQueueEntry?.durationInMilliseconds() ?: 0L).milliseconds
    val fallbackTitle = stringResource(Res.string.player_fallback_title)
    val fallbackArtists = stringResource(Res.string.player_fallback_artists)
    val unknownAlbum = stringResource(Res.string.player_unknown_album)

    val state = PlayerUiState(
        queue = queue,
        currentQueueEntry = currentQueueEntry,
        title = currentQueueEntry?.displayTitle().orEmpty().ifBlank { fallbackTitle },
        artists = currentQueueEntry?.displayArtists().orEmpty().ifBlank { fallbackArtists },
        artistList = currentQueueEntry?.displayArtistList().orEmpty(),
        album = currentQueueEntry?.displayAlbum(unknownAlbum).orEmpty(),
        position = position,
        actualDuration = duration,
        metadataDuration = metadataDuration,
        playerState = playerState,
        loopState = loopState,
        isShuffling = isShuffling,
        volume = volume
    )

//    val logger = rememberLogger<PlayerUiState>()
//    logger.d { state.toDebugString() }
    return state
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

/**
 * The play/pause glyph of the player controls. While the track is still loading it shows a spinner
 * instead, so tapping play on a track that takes a while to start never looks like nothing happened.
 */
@Composable
internal fun PlayPauseIcon(
    playerUiState: PlayerUiState,
    playContentDescription: String,
    size: Dp? = null,
    tint: Color? = null,
) {
    if (playerUiState.isBuffering) {
        MillenniumCircularProgress(
            size = size ?: MillenniumTheme.iconTheme.states.resolve(MillenniumControlState.Default).size,
            color = tint,
            contentDescription = stringResource(Res.string.player_loading_content_description),
        )
    } else {
        AppIcon(
            if (playerUiState.isPlaying) Iconsax.IconsaxPause else Iconsax.IconsaxPlay,
            contentDescription = if (playerUiState.isPlaying) {
                stringResource(Res.string.player_pause_content_description)
            } else {
                playContentDescription
            },
            tint = tint,
            size = size,
        )
    }
}
