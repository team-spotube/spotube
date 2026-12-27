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
import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseItem
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationStrategy
import org.spotube.spotube.core.navigation.Routes

data class BrowseSectionUiState(
    val title: String,
    val items: List<MetadataBrowseItem> = emptyList(),
    val isLoading: Boolean = true,
    val error: String? = null,
    val isLoadingMore: Boolean = false,
    val loadMoreFailed: Boolean = false)

/** Everything behind one of Home's rows ("See all"). */
class BrowseSectionViewModel(
    private val route: Routes.BrowseSection,
    private val browse: BrowseSource) : ViewModel() {
    private val logger = Logger.withTag("BrowseSectionViewModel")

    private val _uiState = MutableStateFlow(BrowseSectionUiState(route.title))
    val uiState: StateFlow<BrowseSectionUiState> = _uiState.asStateFlow()

    private var next: PaginationStrategy? = null

    init {
        load()
    }

    fun load() {
        _uiState.update { it.copy(isLoading = true, error = null) }
        viewModelScope.launch {
            try {
                val page = browse.sublist(route.genreId, route.sectionId)
                val items = page?.items.orEmpty().distinctBy { it.key }
                next = page?.nextPagination.takeIf { items.isNotEmpty() }
                _uiState.update { it.copy(items = items, isLoading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.e(e) { "Failed to load the section" }
                _uiState.update { it.copy(isLoading = false, error = e.message ?: e.toString()) }
            }
        }
    }

    fun onItemsVisible(lastVisibleIndex: Int?, totalItems: Int) {
        if (lastVisibleIndex == null || totalItems == 0 || lastVisibleIndex < totalItems - PRELOAD_ITEMS) return
        if (!_uiState.value.loadMoreFailed) loadMore()
    }

    fun loadMore() {
        val page = next ?: return
        val state = _uiState.value
        if (state.isLoading || state.isLoadingMore) return
        _uiState.update { it.copy(isLoadingMore = true, loadMoreFailed = false) }
        viewModelScope.launch {
            try {
                val result = browse.sublist(route.genreId, route.sectionId, page)
                val known = _uiState.value.items.mapTo(HashSet()) { it.key }
                val added = result?.items.orEmpty().filter { known.add(it.key) }
                // Some plugins repeat the same page forever: one that adds nothing is the end.
                next = result?.nextPagination.takeIf { added.isNotEmpty() && it != page }
                _uiState.update { it.copy(items = it.items + added, isLoadingMore = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.e(e) { "Failed to load more of the section" }
                _uiState.update { it.copy(isLoadingMore = false, loadMoreFailed = true) }
            }
        }
    }

    private companion object {
        const val PRELOAD_ITEMS = 8
    }
}
