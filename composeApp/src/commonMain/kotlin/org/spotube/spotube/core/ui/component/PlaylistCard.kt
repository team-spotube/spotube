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
import androidx.compose.ui.Modifier
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.spotube.plugin_interfaces.plugin_apis.metadata.playlist.MetadataPlaylist
import org.spotube.spotube.core.audioplayer.QueueCollectionEntry
import org.spotube.spotube.core.library.CollectionKind
import org.spotube.spotube.core.library.PinnedCollection
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.core.playback.CollectionPlayback
import org.spotube.spotube.core.playback.CollectionPlaybackState
import org.spotube.spotube.core.remote.RemoteCollectionType
import org.spotube.spotube.core.remote.RemotePlaybackController
import org.spotube.spotube.core.share.ShareService
import org.spotube.spotube.core.ui.component.cards.PlayableCard
import org.spotube.spotube.core.ui.image.asArtworkModel
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxShare
import spotube.composeapp.generated.resources.*

@Composable
fun PlaylistCard(
    playlist: MetadataPlaylist,
    modifier: Modifier = Modifier,
    collectionPlayback: CollectionPlayback = koinInject(),
    navigationCommands: NavigationCommands = koinInject(),
    remotePlaybackController: RemotePlaybackController = koinInject(),
    shareService: ShareService = koinInject(),
    listMode: Boolean = false,
) {
    val collection = QueueCollectionEntry.Playlist(playlist.id)
    val state = rememberCollectionPlaybackState(collection, collectionPlayback)
    val shareLabel = stringResource(Res.string.track_options_share)
    val pinItem = pinMenuItem(PinnedCollection(playlist.id, CollectionKind.Playlist, playlist.title, playlist.thumbnails.asArtworkModel() as? String))
    val extraMenuItems =
        buildList {
            add(pinItem)
            playlist.externalUri?.takeIf { it.isNotBlank() }?.let { uri ->
                add(
                    AdaptiveMenuItem(
                        icon = Iconsax.IconsaxShare,
                        label = shareLabel,
                        onClick = { shareService.share(uri, playlist.title) },
                    ),
                )
            }
        }

    PlayableCard(
        title = playlist.title,
        subtitle =
            playlist.description?.takeIf { it.isNotBlank() }
                ?: playlist.owner?.let { it.displayName?.takeIf(String::isNotBlank) ?: it.username.takeIf(String::isNotBlank) }
                ?: stringResource(Res.string.collection_type_playlist),
        imageModel = playlist.thumbnails.asArtworkModel(),
        isPlaying = state == CollectionPlaybackState.Playing,
        isCurrent = state.isCurrent,
        onClick = { navigationCommands.navigateTo(Routes.Playlist(playlist.id)) },
        onPlay = { collectionPlayback.toggle(collection, playlist.title) },
        onAddToQueue = {
            remotePlaybackController.requestCollectionAddToQueue(
                RemoteCollectionType.Playlist,
                playlist.id,
                playlist.title,
            )
        },
        modifier = modifier,
        sharedElementKey = "playlist_art_${playlist.id}",
        listMode = listMode,
        playLoading = state == CollectionPlaybackState.Loading,
        extraMenuItems = extraMenuItems,
    )
}
