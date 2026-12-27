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

package org.spotube.spotube.modules.library.album

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import org.spotube.plugin_interfaces.plugin_apis.metadata.album.MetadataAlbum
import org.spotube.spotube.core.history.ListeningHistoryRepository
import org.spotube.spotube.core.library.CollectionKind
import org.spotube.spotube.core.library.PinnedCollectionsRepository
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.modules.home.MetadataSource
import org.spotube.spotube.modules.library.LibraryEntry
import org.spotube.spotube.modules.library.LibraryRepository
import org.spotube.spotube.modules.library.LibraryState
import org.spotube.spotube.modules.library.LibraryTab
import org.spotube.spotube.modules.library.LibraryTabContent
import org.spotube.spotube.modules.library.LibraryTabState
import org.spotube.spotube.modules.library.local.LocalMediaAlbum
import org.spotube.spotube.modules.library.local.LocalMediaCollectionsRepository
import org.spotube.spotube.modules.library.mapItems

/** An album saved with the plugin, or one put together from on-device tracks. */
sealed interface LibraryAlbumEntry : LibraryEntry {
    data class Online(
        val album: MetadataAlbum.Detailed,
    ) : LibraryAlbumEntry {
        override val id: String get() = album.id
        override val title: String get() = album.title
        override val artistName: String? get() = album.artists.firstOrNull()?.name
        override val isLocal: Boolean get() = false
        override val kind get() = CollectionKind.Album

        override fun matches(query: String) = title.contains(query, ignoreCase = true) || album.artists.any { it.name.contains(query, ignoreCase = true) }
    }

    data class Local(
        val album: LocalMediaAlbum,
    ) : LibraryAlbumEntry {
        override val id: String get() = album.key
        override val title: String get() = album.name
        override val artistName: String? get() = album.tracks.firstNotNullOfOrNull { it.artists.firstOrNull() }
        override val isLocal: Boolean get() = true
        override val kind get() = CollectionKind.LocalAlbum

        override fun matches(query: String) =
            title.contains(query, ignoreCase = true) ||
                album.tracks.any { track -> track.artists.any { it.contains(query, ignoreCase = true) } }
    }
}

class LibraryAlbumsViewModel(
    private val repository: LibraryRepository,
    source: Flow<MetadataSource>,
    private val libraryState: LibraryState,
    collections: LocalMediaCollectionsRepository,
    history: ListeningHistoryRepository,
    pins: PinnedCollectionsRepository,
    private val navigation: NavigationCommands,
) : ViewModel() {
    private val content =
        LibraryTabContent<LibraryAlbumEntry>(
            LibraryTab.Albums,
            viewModelScope,
            libraryState,
            source,
            repository.albumChanges,
            local = collections.albums.map { albums -> albums.map(LibraryAlbumEntry::Local) },
            history = history.history,
            pins = pins.pins,
        ) { page -> repository.savedAlbums(page)?.mapItems(LibraryAlbumEntry::Online) }

    val uiState: StateFlow<LibraryTabState<LibraryAlbumEntry>> = content.state

    fun onItemsVisible(
        lastVisibleIndex: Int?,
        totalItems: Int,
    ) = content.onItemsVisible(lastVisibleIndex, totalItems)

    fun loadMore() = content.loadMore()

    fun refresh() = repository.invalidateCaches()

    fun clearFilter() = libraryState.closeSearch()

    fun openPlugins() = navigation.navigateTo(Routes.Plugins)
}
