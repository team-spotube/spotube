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
import org.spotube.plugin_interfaces.plugin_apis.metadata.album.MetadataAlbum
import org.spotube.plugin_interfaces.plugin_apis.metadata.album.MetadataAlbumType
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
fun AlbumCard(
    album: MetadataAlbum,
    modifier: Modifier = Modifier,
    collectionPlayback: CollectionPlayback = koinInject(),
    navigationCommands: NavigationCommands = koinInject(),
    remotePlaybackController: RemotePlaybackController = koinInject(),
    shareService: ShareService = koinInject(),
    listMode: Boolean = false,
    /** Replaces the description or artists under the title. */
    subtitle: String? = null,
) {
    val collection = QueueCollectionEntry.Album(album.id)
    val state = rememberCollectionPlaybackState(collection, collectionPlayback)
    val shareLabel = stringResource(Res.string.track_options_share)
    val pinItem = pinMenuItem(PinnedCollection(album.id, CollectionKind.Album, album.title, album.thumbnails.asArtworkModel() as? String))
    val extraMenuItems =
        buildList {
            add(pinItem)
            album.externalUri?.takeIf { it.isNotBlank() }?.let { uri ->
                add(
                    AdaptiveMenuItem(
                        icon = Iconsax.IconsaxShare,
                        label = shareLabel,
                        onClick = { shareService.share(uri, album.title) },
                    ),
                )
            }
        }

    PlayableCard(
        title = album.title,
        subtitle =
            subtitle ?: album.description?.takeIf { it.isNotBlank() }
                ?: album.artists.joinToString { it.name }.ifBlank { albumTypeLabel(album.albumType) },
        imageModel = album.thumbnails.asArtworkModel(),
        isPlaying = state == CollectionPlaybackState.Playing,
        isCurrent = state.isCurrent,
        onClick = { navigationCommands.navigateTo(Routes.Album(album.id)) },
        onPlay = { collectionPlayback.toggle(collection, album.title) },
        onAddToQueue = {
            remotePlaybackController.requestCollectionAddToQueue(RemoteCollectionType.Album, album.id, album.title)
        },
        modifier = modifier,
        sharedElementKey = "album_art_${album.id}",
        listMode = listMode,
        playLoading = state == CollectionPlaybackState.Loading,
        extraMenuItems = extraMenuItems,
    )
}

@Composable
internal fun albumTypeLabel(type: MetadataAlbumType): String =
    stringResource(
        when (type) {
            MetadataAlbumType.Single -> Res.string.collection_type_single
            MetadataAlbumType.Album -> Res.string.collection_type_album
            MetadataAlbumType.Collection -> Res.string.collection_type_compilation
        },
    )
