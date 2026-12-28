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

package org.spotube.spotube.core.history

import coil3.size.Scale
import coil3.size.Size
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.Thumbnail
import org.spotube.spotube.core.audioplayer.QueueCollectionEntry
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.ui.image.selectArtworkUrl
import org.spotube.spotube.modules.album.AlbumRepository
import org.spotube.spotube.modules.library.local.LocalMediaCollectionsRepository
import org.spotube.spotube.modules.library.local.LocalPlaylistRepository
import org.spotube.spotube.modules.library.local.isLocalPlaylistId
import org.spotube.spotube.modules.playlist.PlaylistRepository

/** Finds the title, subtitle and artwork behind the bare id a queue remembers. Null when it can't be told. */
fun interface CollectionDescriber {
    suspend fun describe(
        collection: QueueCollectionEntry,
        playing: QueueEntry,
    ): PlayedCollection?
}

/**
 * Asks the track first (an album's tracks know their album), then the repositories, whose caches usually
 * hold the collection already since it was just played.
 */
class LibraryCollectionDescriber(
    private val playlists: PlaylistRepository,
    private val albums: AlbumRepository,
    private val localPlaylists: LocalPlaylistRepository,
    private val localCollections: LocalMediaCollectionsRepository,
) : CollectionDescriber {
    override suspend fun describe(
        collection: QueueCollectionEntry,
        playing: QueueEntry,
    ): PlayedCollection? =
        when (collection) {
            QueueCollectionEntry.SavedTracks -> {
                PlayedCollection(collection, title = "")
            }

            QueueCollectionEntry.Jam -> {
                null
            }

            is QueueCollectionEntry.Playlist -> {
                describePlaylist(collection)
            }

            is QueueCollectionEntry.Album -> {
                when (playing) {
                    is QueueEntry.LocalTrack -> describeLocalAlbum(collection, playing)
                    is QueueEntry.StreamingTrack -> describeAlbum(collection, playing)
                }
            }
        }

    private suspend fun describePlaylist(collection: QueueCollectionEntry.Playlist): PlayedCollection? {
        if (isLocalPlaylistId(collection.id)) {
            val playlist = localPlaylists.playlistsFlow.first().firstOrNull { it.id == collection.id } ?: return null
            return PlayedCollection(collection, playlist.name, isLocal = true)
        }
        val playlist = fetch { playlists.getPlaylistInfo(collection.id)?.first } ?: return null
        return PlayedCollection(
            collection = collection,
            title = playlist.title,
            subtitle = playlist.owner?.let { it.displayName ?: it.username },
            artworkUrl = playlist.thumbnails.tileUrl(),
        )
    }

    private fun describeLocalAlbum(
        collection: QueueCollectionEntry.Album,
        playing: QueueEntry.LocalTrack,
    ): PlayedCollection {
        val album = localCollections.findAlbum(collection.id)
        return PlayedCollection(
            collection = collection,
            title = album?.name ?: playing.album ?: collection.id,
            subtitle = playing.artists.firstOrNull(),
            isLocal = true,
        )
    }

    private suspend fun describeAlbum(
        collection: QueueCollectionEntry.Album,
        playing: QueueEntry.StreamingTrack,
    ): PlayedCollection? {
        val album =
            playing.track.album?.takeIf { it.id == collection.id && it.title.isNotBlank() }
                ?: fetch { albums.getAlbumInfo(collection.id)?.first }
                ?: return null
        return PlayedCollection(
            collection = collection,
            title = album.title,
            subtitle = album.artists.joinToString { it.name }.ifBlank { null },
            artworkUrl = album.thumbnails.tileUrl() ?: playing.artworkUrl,
        )
    }

    private suspend fun <T> fetch(block: suspend () -> T?): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
}

/** One link has to do for good, so it is picked for the largest place history artwork is drawn at. */
private fun List<Thumbnail>.tileUrl(): String? = selectArtworkUrl(this, Size(TILE_PIXELS, TILE_PIXELS), Scale.FILL)

private const val TILE_PIXELS = 300
