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

import spotube.composeapp.generated.resources.queue_added
import org.spotube.spotube.core.i18n.getString
import org.spotube.spotube.modules.shell.LocalAppSnackbarHostState
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.spotube.spotube.modules.home.trackPlaybackState
import org.spotube.spotube.core.playback.CollectionPlaybackState
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width

import org.spotube.spotube.core.ui.theming.AppTheme
import com.composeunstyled.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import compose.icons.FeatherIcons
import compose.icons.feathericons.Play
import compose.icons.feathericons.PlusSquare
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.core.share.ShareService
import org.spotube.spotube.core.ui.component.cards.PlayableCard
import org.spotube.spotube.core.ui.image.artworkModel
import org.spotube.spotube.modules.downloads.DownloadManager
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxCd
import org.spotube.spotube.resources.iconsax.IconsaxDirectboxReceive
import org.spotube.spotube.resources.iconsax.IconsaxNext
import org.spotube.spotube.resources.iconsax.IconsaxShare
import org.spotube.spotube.resources.iconsax.User
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import spotube.composeapp.generated.resources.*

@Composable
fun TrackCard(
    track: MetadataTrack,
    modifier: Modifier = Modifier,
    audioPlayerQueue: AudioPlayerQueue = koinInject(),
    audioPlayer: AudioPlayerInterface = koinInject(),
    downloadManager: DownloadManager = koinInject(),
    navigationCommands: NavigationCommands = koinInject(),
    shareService: ShareService = koinInject()) {
    val scope = rememberCoroutineScope()
    val queueEntry = QueueEntry.StreamingTrack(track = track, url = "")
    val current by audioPlayerQueue.currentQueueEntryFlow.collectAsStateWithLifecycle()
    val playerState by audioPlayer.playerStateFlow.collectAsStateWithLifecycle()
    val playback = trackPlaybackState(track, current, playerState)
    val extraMenuItems = buildList {
        add(
            AdaptiveMenuItem(
                icon = Iconsax.IconsaxNext,
                label = stringResource(Res.string.track_options_play_next),
                onClick = { scope.launch { audioPlayerQueue.addAllAfterCurrent(listOf(queueEntry)) } }
            )
        )
        add(
            AdaptiveMenuItem(
                icon = Iconsax.IconsaxDirectboxReceive,
                label = stringResource(Res.string.track_options_download),
                onClick = { downloadManager.enqueue(track) }
            )
        )
        track.album?.let { album ->
            add(
                AdaptiveMenuItem(
                    icon = Iconsax.IconsaxCd,
                    label = stringResource(Res.string.player_go_to_album),
                    onClick = { navigationCommands.navigateTo(Routes.Album(album.id)) }
                )
            )
        }
        track.artists.firstOrNull()?.let { artist ->
            add(
                AdaptiveMenuItem(
                    icon = Iconsax.User,
                    label = stringResource(Res.string.queue_go_to_artist),
                    onClick = { navigationCommands.navigateTo(Routes.Artist(artist.id)) }
                )
            )
        }
        track.externalUri?.takeIf { it.isNotBlank() }?.let { uri ->
            add(
                AdaptiveMenuItem(
                    icon = Iconsax.IconsaxShare,
                    label = stringResource(Res.string.track_options_share),
                    onClick = { shareService.share(uri, track.title) }
                )
            )
        }
    }

    val snackbar = LocalAppSnackbarHostState.current

    PlayableCard(
        title = track.title,
        subtitle = track.artists.joinToString { it.name },
        imageModel = track.artworkModel(),
        isPlaying = playback == CollectionPlaybackState.Playing,
        onPlay = {
            scope.launch {
                when (playback) {
                    CollectionPlaybackState.Playing -> audioPlayer.pause()
                    CollectionPlaybackState.Paused -> audioPlayer.play()
                    else -> audioPlayerQueue.load(
                        entries = listOf(queueEntry),
                        autoPlay = true,
                        startPosition = 0,
                        collectionEntry = null)
                }
            }
        },
        onAddToQueue = {
            scope.launch {
                audioPlayerQueue.addToQueue(queueEntry)
                snackbar?.showSnackbar(getString(Res.string.queue_added, track.title))
            }
        },
        modifier = modifier,
        extraMenuItems = extraMenuItems
    )
}

