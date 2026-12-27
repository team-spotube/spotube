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

package org.spotube.spotube.modules.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes

/** One genre's rows on a page of their own, as opened from Search. */
class BrowseGenreViewModel(
    route: Routes.BrowseGenre,
    browse: BrowseSource,
    private val navigation: NavigationCommands,
) : ViewModel() {
    val title = route.name

    // The plugin's rows have no ids: the title and what it starts with tell them apart.
    private val pager =
        Pager(viewModelScope, { it.title to it.items.firstOrNull()?.key }) { page ->
            browse.list(route.genreId, page)
        }

    val uiState: StateFlow<Paged<HomeSection>> =
        pager.state
            .map { page ->
                Paged(
                    items = page.items.toHomeSections(route.genreId),
                    isLoading = page.isLoading,
                    error = page.error,
                    hasMore = page.hasMore,
                    isLoadingMore = page.isLoadingMore,
                    loadMoreFailed = page.loadMoreFailed,
                )
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), Paged())

    fun retry() = pager.load()

    fun loadMore() = pager.loadMore()

    fun onItemsVisible(
        lastVisibleIndex: Int?,
        totalItems: Int,
    ) = pager.onItemsVisible(lastVisibleIndex, totalItems, ahead = 2)

    fun seeAll(section: HomeSection) {
        section.seeAll?.let(navigation::navigateTo)
    }
}
