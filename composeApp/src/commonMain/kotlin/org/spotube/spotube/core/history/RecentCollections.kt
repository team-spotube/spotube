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

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.QueueCollectionEntry
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.core.playback.CollectionPlayback
import org.spotube.spotube.core.playback.CollectionPlaybackState
import org.spotube.spotube.modules.home.MetadataSource
import org.spotube.spotube.modules.library.local.LocalMediaAlbum
import org.spotube.spotube.modules.library.local.LocalMediaCollectionsRepository
import org.spotube.spotube.modules.library.local.LocalPlaylist
import org.spotube.spotube.modules.library.local.LocalPlaylistRepository
import org.spotube.spotube.modules.library.local.decodeLocalCoverBase64
import org.spotube.spotube.modules.library.local.indexByReferencePath
import org.spotube.spotube.modules.library.local_tracks.media.LocalMediaTrack

/** A recently played collection, ready to draw. */
data class RecentCollection(
    val played: PlayedCollection,
    val title: String = played.title,
    /** A link, or the cover bytes of an on-device collection. */
    val artwork: Any? = played.artworkUrl,
    val playback: CollectionPlaybackState = CollectionPlaybackState.Idle,
) {
    /** The liked songs have no title of their own: the screen names them. */
    val isSavedTracks: Boolean get() = played.collection == QueueCollectionEntry.SavedTracks

    val isAlbum: Boolean get() = played.collection is QueueCollectionEntry.Album

    val key: String get() = "${played.pluginId}:${played.isLocal}:${played.collection}"
}

/** The history as Home and Search need it. */
interface RecentPlays {
    /** Null until the history has been read. */
    fun recent(limit: Int): Flow<List<RecentCollection>?>

    fun open(item: RecentCollection)

    fun toggle(item: RecentCollection)
}

/**
 * The played collections that can be opened now, with what a tile does (Koin single). Another plugin's are left
 * out, since its ids mean nothing to the current one, and so are on-device ones that are gone.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RecentCollections(
    private val history: ListeningHistoryRepository,
    private val localPlaylists: LocalPlaylistRepository,
    private val localCollections: LocalMediaCollectionsRepository,
    private val queue: AudioPlayerQueue,
    private val playback: CollectionPlayback,
    private val navigation: NavigationCommands,
    private val source: Flow<MetadataSource>,
) : RecentPlays {
    override fun recent(limit: Int): Flow<List<RecentCollection>?> =
        combine(
            history.history.map { it?.collections }.distinctUntilChanged(),
            source.map { it.pluginId }.distinctUntilChanged(),
            localPlaylists.playlistsFlow.distinctUntilChanged(),
            localCollections.albums,
            localCollections.tracks,
        ) { played, pluginId, playlists, albums, tracks ->
            played?.let { showableCollections(it, pluginId, playlists, albums, tracks).take(limit) }
        }.distinctUntilChanged()
            .flatMapLatest { items ->
                if (items.isNullOrEmpty()) return@flatMapLatest flowOf(items)
                combine(items.map { playback.state(it.played.collection) }) { states ->
                    items.mapIndexed { i, item -> item.copy(playback = states[i]) }
                }
            }.flowOn(Dispatchers.Default)

    override fun open(item: RecentCollection) {
        navigation.navigateTo(item.played.route())
    }

    override fun toggle(item: RecentCollection) {
        val collection = item.played.collection
        if (!item.played.isLocal) {
            playback.toggle(collection, item.title)
            return
        }
        playback.toggle(collection) {
            val entries = localTracks(collection).map { it.toQueueEntry() }
            if (entries.isNotEmpty()) queue.load(entries, collectionEntry = collection)
        }
    }

    private suspend fun localTracks(collection: QueueCollectionEntry): List<LocalMediaTrack> =
        when (collection) {
            is QueueCollectionEntry.Album -> {
                localCollections.findAlbum(collection.id)?.tracks.orEmpty()
            }

            is QueueCollectionEntry.Playlist -> {
                val index = localCollections.tracks.value.indexByReferencePath()
                localPlaylists.playlistsFlow
                    .first()
                    .firstOrNull { it.id == collection.id }
                    ?.trackPaths
                    .orEmpty()
                    .mapNotNull { index[it] }
            }

            QueueCollectionEntry.SavedTracks -> {
                emptyList()
            }

            QueueCollectionEntry.Jam -> {
                emptyList()
            }
        }

    private fun PlayedCollection.route(): Routes =
        when (collection) {
            is QueueCollectionEntry.Playlist -> {
                if (isLocal) Routes.LocalPlaylist(collection.id) else Routes.Playlist(collection.id)
            }

            is QueueCollectionEntry.Album -> {
                if (isLocal) Routes.LocalAlbum(collection.id) else Routes.Album(collection.id)
            }

            QueueCollectionEntry.SavedTracks -> {
                Routes.SavedTracks
            }

            QueueCollectionEntry.Jam -> {
                Routes.Jam
            }
        }
}

internal fun showableCollections(
    played: List<PlayedCollection>,
    pluginId: String?,
    playlists: List<LocalPlaylist>,
    albums: List<LocalMediaAlbum>,
    tracks: List<LocalMediaTrack>,
): List<RecentCollection> =
    played.mapNotNull { item ->
        when {
            !item.isLocal -> {
                RecentCollection(item).takeIf { pluginId != null && item.pluginId == pluginId }
            }

            item.collection is QueueCollectionEntry.Playlist -> {
                playlists.firstOrNull { it.id == item.collection.id }?.let { playlist ->
                    RecentCollection(item, title = playlist.name, artwork = playlist.cover(tracks))
                }
            }

            else -> {
                val album = albums.firstOrNull { it.key == item.collection.id }
                // An empty index is one that hasn't been read yet, not one that lost the album.
                if (album == null && albums.isNotEmpty()) {
                    null
                } else {
                    RecentCollection(item, title = album?.name ?: item.title, artwork = album?.coverBytes)
                }
            }
        }
    }

private fun LocalPlaylist.cover(tracks: List<LocalMediaTrack>): ByteArray? {
    decodeLocalCoverBase64(coverBase64)?.let { return it }
    val paths = trackPaths.toSet()
    return tracks
        .firstOrNull { track -> track.coverBytes?.isNotEmpty() == true && track.referencePaths.any { it in paths } }
        ?.coverBytes
}

private fun LocalMediaTrack.toQueueEntry() =
    QueueEntry.LocalTrack(
        name = name,
        artists = artists,
        duration = durationMs,
        album = album,
        coverBytes = coverBytes,
        url = path,
    )
