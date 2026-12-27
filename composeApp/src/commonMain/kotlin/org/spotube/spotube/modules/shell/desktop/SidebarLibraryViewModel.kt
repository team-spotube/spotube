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

package org.spotube.spotube.modules.shell.desktop

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.stateIn
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.Thumbnail
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.QueueCollectionEntry
import org.spotube.spotube.core.library.CollectionKind
import org.spotube.spotube.core.library.PinnedCollection
import org.spotube.spotube.core.library.PinnedCollectionsRepository
import org.spotube.spotube.core.library.queueEntry
import org.spotube.spotube.core.library.route
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.playback.CollectionPlayback
import org.spotube.spotube.core.playback.CollectionPlaybackState
import org.spotube.spotube.core.playback.collectionPlaybackState
import org.spotube.spotube.modules.library.LibraryRepository
import org.spotube.spotube.modules.library.local.LocalMediaAlbum
import org.spotube.spotube.modules.library.local.LocalMediaCollectionsRepository
import org.spotube.spotube.modules.library.local.LocalPlaylist
import org.spotube.spotube.modules.library.local.LocalPlaylistRepository
import org.spotube.spotube.modules.library.local.decodeLocalCoverBase64
import org.spotube.spotube.modules.library.local.indexByReferencePath
import org.spotube.spotube.modules.library.local.isLocalPlaylistId
import org.spotube.spotube.modules.library.local_tracks.media.LocalMediaTrack
import kotlin.time.Duration.Companion.milliseconds

/** A playlist or album in the sidebar. */
data class SidebarCollection(
    val id: String,
    val kind: CollectionKind,
    val title: String,
    /** An image URL, or the bytes of an on-device cover. */
    val artwork: Any? = null,
    val isPinned: Boolean = false,
    val playback: CollectionPlaybackState = CollectionPlaybackState.Idle,
) {
    val key: String get() = "$kind:$id"

    /** On-device collections are loaded by their own page; from here they can only be paused and resumed. */
    val canPlay: Boolean
        get() = kind == CollectionKind.Playlist || kind == CollectionKind.Album || playback.isCurrent

    // Covers of on-device collections are new arrays each time the library is read.
    override fun equals(other: Any?): Boolean =
        other is SidebarCollection && id == other.id && kind == other.kind &&
            title == other.title && isPinned == other.isPinned && playback == other.playback && sameArtwork(artwork, other.artwork)

    override fun hashCode(): Int = 31 * id.hashCode() + kind.hashCode()
}

private fun sameArtwork(
    a: Any?,
    b: Any?,
): Boolean = if (a is ByteArray && b is ByteArray) a === b || a.contentEquals(b) else a == b

/**
 * Pins first, in the user's order; then what was played last; then the rest of the library, so the list is
 * useful before anything was pinned or played.
 */
internal fun sidebarCollections(
    pins: List<PinnedCollection>,
    history: List<QueueCollectionEntry>,
    library: List<SidebarCollection>,
    limit: Int,
): List<SidebarCollection> {
    val byKey = library.associateBy { it.key }
    val pinned =
        pins.map { pin ->
            byKey["${pin.kind}:${pin.id}"]?.copy(isPinned = true)
                ?: SidebarCollection(pin.id, pin.kind, pin.title, pin.imageUrl, isPinned = true)
        }
    val recent = history.mapNotNull { entry -> library.firstOrNull { it.kind.queueEntry(it.id) == entry } }
    return (pinned + recent + library).distinctBy { it.key }.take(maxOf(limit, pinned.size))
}

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class SidebarLibraryViewModel(
    queue: AudioPlayerQueue,
    player: AudioPlayerInterface,
    localPlaylists: LocalPlaylistRepository,
    localMedia: LocalMediaCollectionsRepository,
    private val library: LibraryRepository,
    private val pins: PinnedCollectionsRepository,
    private val playback: CollectionPlayback,
    private val navigation: NavigationCommands,
) : ViewModel() {
    private val logger = Logger.withTag("SidebarLibrary")

    private val online: Flow<List<SidebarCollection>> =
        combine(
            library.pluginManager.selectedMetadataPlugin
                .flatMapLatest { it?.loggedInFlow ?: flowOf(false) }
                .distinctUntilChanged(),
            library.savedPlaylistIdsFlow,
            library.savedAlbumIdsFlow,
        ) { loggedIn, _, _ -> loggedIn }
            // Fetching a page reports its ids, which would fetch again; both are answered from the cache then.
            .debounce(REFRESH_DEBOUNCE)
            .map { loggedIn -> if (loggedIn) fetchOnline() else emptyList() }
            .runningFold(emptyList<SidebarCollection>()) { previous, next -> next ?: previous }
            .distinctUntilChanged()

    private val local: Flow<List<SidebarCollection>> =
        combine(localPlaylists.playlistsFlow, localMedia.albums, localMedia.tracks) { playlists, albums, tracks ->
            val byPath = tracks.indexByReferencePath()
            playlists.map { it.toSidebar(byPath) } + albums.map { it.toSidebar() }
        }.onStart { emit(emptyList()) }

    // Clearing the queue also forgets its history; the sidebar shouldn't reshuffle because of it.
    private val history: Flow<List<QueueCollectionEntry>> =
        queue.collectionHistoryFlow
            .runningFold(emptyList()) { previous, next -> next.ifEmpty { previous } }

    val items: StateFlow<List<SidebarCollection>> =
        combine(
            combine(pins.pins, history, combine(online, local) { a, b -> a + b }) { pinned, recent, all ->
                sidebarCollections(pinned, recent, all, LIMIT)
            }.distinctUntilChanged(),
            queue.currentCollectionEntryFlow,
            player.playerStateFlow,
        ) { collections, current, state ->
            collections.map {
                it.copy(playback = collectionPlaybackState(it.kind.queueEntry(it.id), current, state, isLoading = false))
            }
        }.flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun open(item: SidebarCollection) = navigation.navigateTo(item.kind.route(item.id))

    fun togglePin(item: SidebarCollection) = pins.toggle(PinnedCollection(item.id, item.kind, item.title, item.artwork as? String))

    fun togglePlayback(item: SidebarCollection) {
        val collection = item.kind.queueEntry(item.id)
        when (item.kind) {
            CollectionKind.Playlist, CollectionKind.Album -> playback.toggle(collection, item.title)
            CollectionKind.LocalPlaylist, CollectionKind.LocalAlbum -> playback.toggle(collection) { open(item) }
        }
    }

    /** Null when it failed: what was there before stays. */
    private suspend fun fetchOnline(): List<SidebarCollection>? =
        runCatching {
            val playlists =
                library
                    .savedPlaylists()
                    ?.items
                    .orEmpty()
                    .map { SidebarCollection(it.id, CollectionKind.Playlist, it.title, it.thumbnails.small()) }
            val albums =
                library
                    .savedAlbums()
                    ?.items
                    .orEmpty()
                    .map { SidebarCollection(it.id, CollectionKind.Album, it.title, it.thumbnails.small()) }
            playlists + albums
        }.getOrElse { e ->
            if (e is CancellationException) throw e
            logger.w(e) { "Couldn't load the saved playlists and albums" }
            null
        }

    private companion object {
        const val LIMIT = 40
        val REFRESH_DEBOUNCE = 300.milliseconds
    }
}

/** The smallest picture that is still sharp at sidebar size. */
private fun List<Thumbnail>.small(): String? = (filter { it.width >= SHARP_PX }.minByOrNull { it.width } ?: maxByOrNull { it.width })?.url

private const val SHARP_PX = 96

private fun LocalPlaylist.toSidebar(tracks: Map<String, LocalMediaTrack>) =
    SidebarCollection(
        id = id,
        kind = CollectionKind.LocalPlaylist,
        title = name,
        artwork =
            decodeLocalCoverBase64(coverBase64)
                ?: trackPaths.firstNotNullOfOrNull { path -> tracks[path]?.coverBytes?.takeIf { it.isNotEmpty() } },
    )

private fun LocalMediaAlbum.toSidebar() = SidebarCollection(key, CollectionKind.LocalAlbum, name, coverBytes)
