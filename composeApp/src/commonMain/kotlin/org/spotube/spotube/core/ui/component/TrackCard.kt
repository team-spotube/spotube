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

package org.spotube.spotube.core.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.koin.compose.koinInject
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.core.playback.PlayerController
import org.spotube.spotube.core.playback.PlayerEvent
import org.spotube.spotube.core.playback.TrackActionHandler
import org.spotube.spotube.core.ui.component.cards.PlayableCard
import org.spotube.spotube.core.ui.image.artworkModel

/** A single song as a card: tapping it plays it without throwing the queue away. */
@Composable
fun TrackCard(
    track: MetadataTrack,
    modifier: Modifier = Modifier,
    trackActions: TrackActionHandler = koinInject(),
    playerController: PlayerController = koinInject(),
    player: AudioPlayerInterface = koinInject(),
    navigationCommands: NavigationCommands = koinInject(),
) {
    val context by trackActions.optionsContext.collectAsStateWithLifecycle()
    val playerState by player.playerStateFlow.collectAsStateWithLifecycle()
    val isCurrent = context.currentTrackId == track.id
    val isPlaying = isCurrent && (playerState == PlayerState.PLAYING || playerState == PlayerState.BUFFERING)

    PlayableCard(
        title = track.title,
        subtitle = track.artists.joinToString { it.name },
        imageModel = track.artworkModel(),
        isPlaying = isPlaying,
        isCurrent = isCurrent,
        onPlay = {
            if (isCurrent) playerController.onEvent(PlayerEvent.TogglePlay) else trackActions.play(track)
        },
        modifier = modifier,
        extraMenuItems =
            buildTrackMenuItems(
                track = track,
                state = context.stateFor(track),
                onAction = { trackActions.handle(track, it) },
                onAlbumClick = { track.album?.let { navigationCommands.navigateTo(Routes.Album(it.id)) } },
                onArtistClick = { navigationCommands.navigateTo(Routes.Artist(it.id)) },
            ),
    )
}
