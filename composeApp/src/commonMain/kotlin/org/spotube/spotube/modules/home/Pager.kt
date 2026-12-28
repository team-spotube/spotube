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

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationResult
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationStrategy

/** A list that is loaded page by page. */
data class Paged<T>(
    val items: List<T> = emptyList(),
    /** The first page is on its way; [items] may still hold what was shown before. */
    val isLoading: Boolean = true,
    val error: String? = null,
    val hasMore: Boolean = false,
    val isLoadingMore: Boolean = false,
    val loadMoreFailed: Boolean = false,
)

/**
 * Loads a plugin's list page by page. Some plugins promise another page forever or repeat the one they gave, so a
 * page that adds nothing new is the end. Call it from the main thread.
 *
 * @param previous shown until the first page is in
 */
class Pager<T>(
    private val scope: CoroutineScope,
    private val key: (T) -> Any,
    previous: List<T> = emptyList(),
    private val fetch: suspend (PaginationStrategy?) -> PaginationResult<T>?,
) {
    private val logger = Logger.withTag("Pager")
    private val _state = MutableStateFlow(Paged(previous))
    val state: StateFlow<Paged<T>> = _state.asStateFlow()

    private var next: PaginationStrategy? = null
    private var job: Job? = null
    private var target = 0

    init {
        load()
    }

    fun load() = load(atLeast = 0)

    /** Loads everything again as far as it was loaded, showing the old items until then. */
    fun reload() = load(atLeast = _state.value.items.size)

    /** Loads page after page until there are [count] items, without waiting for anyone to scroll. */
    fun loadUpTo(count: Int) {
        target = count
        loadTowardsTarget()
    }

    private fun load(atLeast: Int) {
        job?.cancel()
        _state.update { it.copy(isLoading = true, error = null, isLoadingMore = false, loadMoreFailed = false) }
        job =
            scope.launch {
                val items = LinkedHashMap<Any, T>()
                var page: PaginationStrategy? = null
                do {
                    val result =
                        fetchPage(page).getOrElse { failure ->
                            next = page
                            _state.value =
                                if (page == null) {
                                    Paged(isLoading = false, error = failure.message ?: failure.toString())
                                } else {
                                    Paged(items.values.toList(), isLoading = false, hasMore = true, loadMoreFailed = true)
                                }
                            return@launch
                        }
                    val known = items.size
                    result?.items.orEmpty().forEach { item -> items.getOrPut(key(item)) { item } }
                    val following = result?.nextPagination.takeIf { items.size > known && it != page }
                    page = following
                } while (page != null && items.size < atLeast)
                next = page
                _state.value = Paged(items.values.toList(), isLoading = false, hasMore = next != null)
                loadTowardsTarget()
            }
    }

    private fun loadTowardsTarget() {
        if (_state.value.items.size < target && !_state.value.loadMoreFailed) loadMore()
    }

    /** Loads on when the end comes near. A failed page waits for the user's retry ([loadMore]). */
    fun onItemsVisible(
        lastVisibleIndex: Int?,
        totalItems: Int,
        ahead: Int = PRELOAD_ITEMS,
    ) {
        if (lastVisibleIndex == null || totalItems == 0 || lastVisibleIndex < totalItems - ahead) return
        if (!_state.value.loadMoreFailed) loadMore()
    }

    fun loadMore() {
        val page = next ?: return
        val current = _state.value
        if (current.isLoading || current.isLoadingMore) return
        _state.update { it.copy(isLoadingMore = true, loadMoreFailed = false) }
        job =
            scope.launch {
                fetchPage(page).fold(
                    onSuccess = { result ->
                        val known = _state.value.items.mapTo(HashSet(), key)
                        val added = result?.items.orEmpty().filter { known.add(key(it)) }
                        next = result?.nextPagination.takeIf { added.isNotEmpty() && it != page }
                        _state.update { it.copy(items = it.items + added, isLoadingMore = false, hasMore = next != null) }
                        loadTowardsTarget()
                    },
                    onFailure = { _state.update { it.copy(isLoadingMore = false, loadMoreFailed = true) } },
                )
            }
    }

    fun cancel() {
        job?.cancel()
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun fetchPage(page: PaginationStrategy?): Result<PaginationResult<T>?> {
        val result =
            try {
                Result.success(fetch(page))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.e(e) { "Failed to load a page" }
                Result.failure(e)
            }
        // Plugin calls may finish although cancelled; that answer is no longer wanted.
        currentCoroutineContext().ensureActive()
        return result
    }

    companion object {
        const val PRELOAD_ITEMS = 8
    }
}
