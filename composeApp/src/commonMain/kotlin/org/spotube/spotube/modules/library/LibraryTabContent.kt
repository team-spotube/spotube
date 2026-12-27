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

package org.spotube.spotube.modules.library

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationResult
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationStrategy
import org.spotube.spotube.core.history.ListeningHistory
import org.spotube.spotube.core.library.CollectionKind
import org.spotube.spotube.core.library.PinnedCollection
import org.spotube.spotube.modules.home.MetadataSource
import org.spotube.spotube.modules.home.Paged
import org.spotube.spotube.modules.home.Pager

/** What the user should know about the online half of a tab. */
sealed interface LibraryNotice {
    data object ChoosePlugin : LibraryNotice

    data object PluginFailed : LibraryNotice

    data object SignIn : LibraryNotice

    /** The online items couldn't be loaded; the ones on this device are shown. */
    data object LoadFailed : LibraryNotice

    /** A sort or filter that only covers the first [loaded] online items, for now or until the user loads more. */
    data class Partial(
        val loaded: Int,
        val progress: Progress,
    ) : LibraryNotice {
        enum class Progress { Loading, Failed, Paused }
    }
}

/** What a tab draws. */
data class LibraryTabState<E>(
    /** Nothing to show yet, but there may be soon. */
    val isLoading: Boolean = true,
    val items: List<E> = emptyList(),
    val pinned: Set<Pair<CollectionKind, String>> = emptySet(),
    val query: String = "",
    val sort: LibrarySort = LibrarySort.Default,
    val sourceFilter: LibrarySourceFilter = LibrarySourceFilter.All,
    val notice: LibraryNotice? = null,
    /** Signed in, so there are liked tracks and playlists can be made online. */
    val isOnline: Boolean = false,
    val showLikedTracks: Boolean = false,
    /** More items are coming at the end of the list. */
    val isLoadingMore: Boolean = false,
    val loadMoreFailed: Boolean = false,
    /** Set only when there is nothing else to show. */
    val error: String? = null,
) {
    fun isPinned(entry: LibraryEntry): Boolean = entry.kind?.let { it to entry.id in pinned } == true

    val isEmpty: Boolean get() = items.isEmpty() && !isLoading && error == null
}

/**
 * The Playlists, Albums and Artists tabs: the plugin's saved items, loaded page by page, merged with the ones on this
 * device. A sort or filter needs every item, so it loads the rest too, up to [LOAD_ALL_STEP] at a time.
 */
class LibraryTabContent<E : LibraryEntry>(
    private val tab: LibraryTab,
    scope: CoroutineScope,
    library: LibraryState,
    source: Flow<MetadataSource>,
    changes: StateFlow<Int>,
    local: Flow<List<E>>,
    history: Flow<ListeningHistory?>,
    pins: Flow<List<PinnedCollection>>,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val fetch: suspend (PaginationStrategy?) -> PaginationResult<E>?,
) {
    private data class Online<E>(
        val source: MetadataSource,
        val page: Paged<E>?,
    ) {
        val isSignedIn: Boolean get() = source is MetadataSource.Ready && source.isLoggedIn
    }

    private data class Options(
        val query: String,
        val sort: LibrarySort,
        val filter: LibrarySourceFilter,
        val loadLimit: Int,
    ) {
        val needsEverything: Boolean
            get() = (query.isNotBlank() || sort != LibrarySort.Default) && filter != LibrarySourceFilter.Local
    }

    private val online = MutableStateFlow(Online<E>(MetadataSource.Starting(), null))
    private val loadLimit = MutableStateFlow(LOAD_ALL_STEP)
    private var pager: Pager<E>? = null

    private val options =
        combine(library.queryFlow(tab), library.sortFlow(tab), library.sourceFilterFlow(tab), loadLimit) { query, sort, filter, limit ->
            Options(query.trim(), sort, filter, limit)
        }.stateIn(scope, SharingStarted.Eagerly, Options("", LibrarySort.Default, LibrarySourceFilter.All, LOAD_ALL_STEP))

    val state: StateFlow<LibraryTabState<E>> =
        combine(online, options, local, history, pins, ::merge)
            .flowOn(dispatcher)
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000), LibraryTabState())

    init {
        scope.launch {
            source.distinctUntilChanged().collectLatest { now ->
                pager = null
                online.value = Online(now, null)
                if (online.value.isSignedIn) loadFrom(now, changes)
            }
        }
    }

    private suspend fun loadFrom(
        source: MetadataSource,
        changes: StateFlow<Int>,
    ): Unit =
        coroutineScope {
            val loadedAt = changes.value
            val pager = Pager<E>(this, key = { it.id }, fetch = fetch)
            this@LibraryTabContent.pager = pager
            launch { changes.collect { if (it != loadedAt) pager.reload() } }
            launch { options.collect { pager.loadUpTo(if (it.needsEverything) it.loadLimit else 0) } }
            pager.state.collect { online.value = Online(source, it) }
        }

    fun onItemsVisible(
        lastVisibleIndex: Int?,
        totalItems: Int,
    ) {
        val current = state.value
        if (options.value.needsEverything || current.sourceFilter == LibrarySourceFilter.Local) return
        // Online items come first, so the next page belongs before the ones on this device.
        val localItems = current.items.count { it.isLocal }
        pager?.onItemsVisible(lastVisibleIndex, totalItems - localItems)
    }

    fun loadMore() {
        val pager = pager ?: return
        if (options.value.needsEverything && !pager.state.value.loadMoreFailed) {
            loadLimit.update { it + LOAD_ALL_STEP }
        } else {
            pager.loadMore()
        }
    }

    @Suppress("CyclomaticComplexMethod")
    private fun merge(
        online: Online<E>,
        options: Options,
        local: List<E>,
        history: ListeningHistory?,
        pins: List<PinnedCollection>,
    ): LibraryTabState<E> {
        val wantsOnline = options.filter != LibrarySourceFilter.Local
        val page = online.page.takeIf { wantsOnline }
        val items = page?.items.orEmpty() + if (options.filter == LibrarySourceFilter.Online) emptyList() else local
        val shown =
            items
                .filter { options.query.isEmpty() || it.matches(options.query) }
                .sortedFor(options.sort, tab, PlayOrder(history, online.source.pluginId))
                .pinnedFirst(pins)
        val notice = if (wantsOnline) notice(online, options) else null
        val isStarting =
            wantsOnline && page?.error == null &&
                when (online.source) {
                    is MetadataSource.Starting -> true
                    is MetadataSource.Ready -> online.isSignedIn && (page == null || (page.isLoading && page.items.isEmpty()))
                    else -> false
                }
        val isLookingFurther = notice is LibraryNotice.Partial && notice.progress == LibraryNotice.Partial.Progress.Loading
        return LibraryTabState(
            isLoading = shown.isEmpty() && (isStarting || isLookingFurther),
            items = shown,
            pinned = pins.mapTo(HashSet()) { it.kind to it.id },
            query = options.query,
            sort = options.sort,
            sourceFilter = options.filter,
            notice = notice.takeUnless { it == LibraryNotice.LoadFailed && items.isEmpty() },
            isOnline = online.isSignedIn,
            showLikedTracks = tab == LibraryTab.Playlists && online.isSignedIn && wantsOnline && options.query.isEmpty(),
            isLoadingMore = shown.isNotEmpty() && (isStarting || (page?.isLoadingMore == true && !options.needsEverything)),
            loadMoreFailed = page?.loadMoreFailed == true && !options.needsEverything,
            error = page?.error?.takeIf { items.isEmpty() },
        )
    }

    private fun notice(
        online: Online<E>,
        options: Options,
    ): LibraryNotice? =
        when (online.source) {
            is MetadataSource.Starting -> {
                null
            }

            is MetadataSource.Missing -> {
                LibraryNotice.ChoosePlugin
            }

            is MetadataSource.Failed -> {
                LibraryNotice.PluginFailed
            }

            is MetadataSource.Ready -> {
                when {
                    !online.isSignedIn -> {
                        LibraryNotice.SignIn
                    }

                    online.page?.error != null -> {
                        LibraryNotice.LoadFailed
                    }

                    online.page?.hasMore == true && options.needsEverything -> {
                        LibraryNotice.Partial(
                            loaded = online.page.items.size,
                            progress =
                                when {
                                    online.page.loadMoreFailed -> LibraryNotice.Partial.Progress.Failed
                                    online.page.items.size < options.loadLimit -> LibraryNotice.Partial.Progress.Loading
                                    else -> LibraryNotice.Partial.Progress.Paused
                                },
                        )
                    }

                    else -> {
                        null
                    }
                }
            }
        }

    companion object {
        const val LOAD_ALL_STEP = 1_000
    }
}

internal inline fun <T, R> PaginationResult<T>.mapItems(transform: (T) -> R): PaginationResult<R> = PaginationResult(items.map(transform), totalCount, nextPagination)
