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

package org.spotube.spotube.modules.library.artist

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.spotube.plugin_interfaces.plugin_apis.metadata.artist.MetadataArtist
import org.spotube.spotube.core.history.ListeningHistoryRepository
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.modules.home.MetadataSource
import org.spotube.spotube.modules.library.LibraryEntry
import org.spotube.spotube.modules.library.LibraryRepository
import org.spotube.spotube.modules.library.LibraryState
import org.spotube.spotube.modules.library.LibraryTab
import org.spotube.spotube.modules.library.LibraryTabContent
import org.spotube.spotube.modules.library.LibraryTabState
import org.spotube.spotube.modules.library.local.LocalMediaArtist
import org.spotube.spotube.modules.library.local.LocalMediaCollectionsRepository
import org.spotube.spotube.modules.library.mapItems

/** An artist saved with the plugin, or one named in on-device tracks. */
sealed interface LibraryArtistEntry : LibraryEntry {
    override fun matches(query: String) = title.contains(query, ignoreCase = true)

    data class Online(
        val artist: MetadataArtist.Basic,
    ) : LibraryArtistEntry {
        override val id: String get() = artist.id
        override val title: String get() = artist.name
        override val isLocal: Boolean get() = false
    }

    data class Local(
        val artist: LocalMediaArtist,
    ) : LibraryArtistEntry {
        override val id: String get() = artist.key
        override val title: String get() = artist.name
        override val isLocal: Boolean get() = true
    }
}

class LibraryArtistsViewModel(
    private val repository: LibraryRepository,
    source: Flow<MetadataSource>,
    private val libraryState: LibraryState,
    collections: LocalMediaCollectionsRepository,
    history: ListeningHistoryRepository,
    private val navigation: NavigationCommands,
) : ViewModel() {
    private val content =
        LibraryTabContent<LibraryArtistEntry>(
            LibraryTab.Artists,
            viewModelScope,
            libraryState,
            source,
            repository.artistChanges,
            local = collections.artists.map { artists -> artists.map(LibraryArtistEntry::Local) },
            history = history.history,
            pins = flowOf(emptyList()),
        ) { page ->
            repository.savedArtists(page)?.mapItems {
                LibraryArtistEntry.Online(MetadataArtist.Basic(it.id, it.name, it.thumbnails, it.externalUri))
            }
        }

    val uiState: StateFlow<LibraryTabState<LibraryArtistEntry>> = content.state

    fun onItemsVisible(
        lastVisibleIndex: Int?,
        totalItems: Int,
    ) = content.onItemsVisible(lastVisibleIndex, totalItems)

    fun loadMore() = content.loadMore()

    fun refresh() = repository.invalidateCaches()

    fun clearFilter() = libraryState.closeSearch()

    fun openPlugins() = navigation.navigateTo(Routes.Plugins)
}
