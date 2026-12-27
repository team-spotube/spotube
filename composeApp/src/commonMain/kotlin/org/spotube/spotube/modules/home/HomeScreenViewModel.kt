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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseGenre
import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseItem
import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseSection
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationStrategy
import org.spotube.spotube.core.history.RecentCollection
import org.spotube.spotube.core.history.RecentPlays
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.core.playback.CollectionPlaybackState

/** Something playable, with what the player is doing with it. */
data class FeaturedItem(
    val item: MetadataBrowseItem,
    val playback: CollectionPlaybackState,
)

data class HomeSection(
    val key: String,
    val title: String,
    val description: String?,
    val items: List<MetadataBrowseItem>,
    /** Where "See all" leads; null when the plugin has nothing more behind this row. */
    val seeAll: Routes.BrowseSection?,
)

sealed interface HomeBrowse {
    data object Loading : HomeBrowse

    /** No plugin to browse with. [didNotStart] is one that is selected but failed. */
    data class NoPlugin(
        val hasInstalledPlugins: Boolean,
        val didNotStart: Boolean = false,
    ) : HomeBrowse

    data class Error(
        val message: String,
    ) : HomeBrowse

    data class Data(
        val featured: List<FeaturedItem> = emptyList(),
        val genres: List<MetadataBrowseGenre> = emptyList(),
        val selectedGenreId: String? = null,
        /** Null while the genre's first rows are loading. */
        val sections: List<HomeSection>? = null,
        /** How many rows come before the carousel; 0 puts it above the genres, null leaves it out. */
        val carouselAfter: Int? = null,
        val genreError: String? = null,
        val isLoadingMore: Boolean = false,
        val loadMoreFailed: Boolean = false,
    ) : HomeBrowse
}

data class HomeUiState(
    /** Null until the history has been read. */
    val recent: List<RecentCollection>? = null,
    val browse: HomeBrowse = HomeBrowse.Loading,
    val isRefreshing: Boolean = false,
)

@OptIn(ExperimentalCoroutinesApi::class)
class HomeScreenViewModel(
    private val browse: BrowseSource,
    private val source: Flow<MetadataSource>,
    private val recents: RecentPlays,
    private val actions: BrowseItemActions,
    private val navigation: NavigationCommands,
) : ViewModel() {
    private val logger = Logger.withTag("HomeScreenViewModel")

    private data class GenrePage(
        val sections: List<MetadataBrowseSection>? = null,
        val next: PaginationStrategy? = null,
        val error: String? = null,
        val isLoadingMore: Boolean = false,
        val loadMoreFailed: Boolean = false,
    )

    private sealed interface Pages {
        data object Loading : Pages

        data class NoPlugin(
            val state: HomeBrowse.NoPlugin,
        ) : Pages

        data class Error(
            val message: String,
        ) : Pages

        data class Loaded(
            val featured: List<MetadataBrowseItem>,
            val genres: List<MetadataBrowseGenre>,
            val selectedGenreId: String?,
            val byGenre: Map<String, GenrePage>,
        ) : Pages
    }

    private val pages = MutableStateFlow<Pages>(Pages.Loading)
    private val isRefreshing = MutableStateFlow(false)
    private var loadJob: Job? = null

    private val featured: Flow<List<FeaturedItem>> =
        pages
            .map { (it as? Pages.Loaded)?.featured.orEmpty() }
            .distinctUntilChanged()
            .flatMapLatest { items ->
                if (items.isEmpty()) return@flatMapLatest flowOf(emptyList())
                combine(items.map(actions::playback)) { states -> items.mapIndexed { i, item -> FeaturedItem(item, states[i]) } }
            }

    val uiState: StateFlow<HomeUiState> =
        combine(recents.recent(MAX_RECENT), pages, featured, isRefreshing) { recent, pages, featured, refreshing ->
            HomeUiState(recent, pages.toBrowse(featured, hasHistory = !recent.isNullOrEmpty()), refreshing)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState())

    init {
        viewModelScope.launch {
            source.distinctUntilChanged().collect { source ->
                loadJob?.cancel()
                isRefreshing.value = false
                pages.value = Pages.Loading
                when (source) {
                    is MetadataSource.Starting -> {
                        Unit
                    }

                    is MetadataSource.Missing -> {
                        pages.value = Pages.NoPlugin(HomeBrowse.NoPlugin(source.hasInstalledPlugins))
                    }

                    is MetadataSource.Failed -> {
                        pages.value = Pages.NoPlugin(HomeBrowse.NoPlugin(hasInstalledPlugins = true, didNotStart = true))
                    }

                    is MetadataSource.Ready -> {
                        load()
                    }
                }
            }
        }
    }

    fun retry() = load()

    /** Reloads from the network, keeping what is on screen until the answer is in. */
    fun refresh() {
        if (pages.value !is Pages.Loaded) {
            if (pages.value is Pages.Error) load()
            return
        }
        browse.invalidateCaches()
        load(keepShown = true)
    }

    fun selectGenre(genreId: String) {
        val loaded = pages.value as? Pages.Loaded ?: return
        if (loaded.selectedGenreId == genreId) return
        pages.value = loaded.copy(selectedGenreId = genreId)
        if (loaded.byGenre[genreId]?.sections == null) loadGenre(genreId)
    }

    fun retryGenre() {
        (pages.value as? Pages.Loaded)?.selectedGenreId?.let(::loadGenre)
    }

    fun onItemsVisible(
        lastVisibleIndex: Int?,
        totalItems: Int,
    ) {
        if (lastVisibleIndex == null || totalItems == 0 || lastVisibleIndex < totalItems - PRELOAD_ROWS) return
        val loaded = pages.value as? Pages.Loaded ?: return
        // A failed page waits for the user's retry instead of failing again on every scroll.
        if (loaded.byGenre[loaded.selectedGenreId]?.loadMoreFailed != true) loadMore()
    }

    fun loadMore() {
        val loaded = pages.value as? Pages.Loaded ?: return
        val genreId = loaded.selectedGenreId ?: return
        val page = loaded.byGenre[genreId] ?: return
        val next = page.next ?: return
        if (page.isLoadingMore) return
        updateGenre(genreId) { it.copy(isLoadingMore = true, loadMoreFailed = false) }
        viewModelScope.launch {
            val result = attempt("load more rows") { browse.list(genreId, next) }
            updateGenre(genreId) { current ->
                // Refreshed in the meantime: this answer belongs to the rows that are gone.
                if (current.next != next || !current.isLoadingMore) return@updateGenre current
                result.fold(
                    onSuccess = { more ->
                        val added = more?.items.orEmpty().filter { it !in current.sections.orEmpty() }
                        // Some plugins always promise another page, so one that adds nothing is the end.
                        current.copy(
                            sections = current.sections.orEmpty() + added,
                            next = more?.nextPagination.takeIf { added.isNotEmpty() && it != next },
                            isLoadingMore = false,
                        )
                    },
                    onFailure = { current.copy(isLoadingMore = false, loadMoreFailed = true) },
                )
            }
        }
    }

    fun openRecent(item: RecentCollection) = recents.open(item)

    fun toggleRecent(item: RecentCollection) = recents.toggle(item)

    fun openFeatured(item: FeaturedItem) = actions.open(item.item)

    fun toggleFeatured(item: FeaturedItem) = actions.togglePlay(item.item)

    fun seeAll(section: HomeSection) {
        section.seeAll?.let(navigation::navigateTo)
    }

    fun openPlugins() = navigation.navigateTo(Routes.Plugins)

    private fun load(keepShown: Boolean = false) {
        loadJob?.cancel()
        val selected = (pages.value as? Pages.Loaded)?.selectedGenreId
        if (keepShown) isRefreshing.value = true else pages.value = Pages.Loading
        loadJob =
            viewModelScope.launch {
                val result =
                    attempt("load Home") {
                        coroutineScope {
                            val featured = async { browse.featuredItems().orEmpty() }
                            val genres = browse.genres().orEmpty()
                            val genreId = genres.firstOrNull { it.id == selected }?.id ?: genres.firstOrNull()?.id
                            val page = genreId?.let { browse.list(it) }
                            Pages.Loaded(
                                featured = featured.await().filter { it.isPlayable() }.distinctBy { it.key },
                                genres = genres,
                                selectedGenreId = genreId,
                                byGenre =
                                    if (genreId == null) {
                                        emptyMap()
                                    } else {
                                        mapOf(genreId to GenrePage(page?.items.orEmpty(), page?.nextPagination))
                                    },
                            )
                        }
                    }
                result
                    .onSuccess { pages.value = it }
                    .onFailure { pages.value = Pages.Error(it.message ?: it.toString()) }
                isRefreshing.value = false
            }
    }

    private fun loadGenre(genreId: String) {
        updateGenre(genreId) { GenrePage() }
        viewModelScope.launch {
            val result = attempt("load genre") { browse.list(genreId) }
            updateGenre(genreId) {
                result.fold(
                    onSuccess = { page -> GenrePage(page?.items.orEmpty(), page?.nextPagination) },
                    onFailure = { e -> GenrePage(error = e.message ?: e.toString()) },
                )
            }
        }
    }

    private fun updateGenre(
        genreId: String,
        change: (GenrePage) -> GenrePage,
    ) = pages.update { current ->
        if (current !is Pages.Loaded) return@update current
        current.copy(byGenre = current.byGenre + (genreId to change(current.byGenre[genreId] ?: GenrePage())))
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun <T> attempt(
        what: String,
        block: suspend () -> T,
    ): Result<T> =
        try {
            Result.success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.e(e) { "Failed to $what" }
            Result.failure(e)
        }

    private fun Pages.toBrowse(
        featured: List<FeaturedItem>,
        hasHistory: Boolean,
    ): HomeBrowse =
        when (this) {
            Pages.Loading -> {
                HomeBrowse.Loading
            }

            is Pages.NoPlugin -> {
                state
            }

            is Pages.Error -> {
                HomeBrowse.Error(message)
            }

            is Pages.Loaded -> {
                val page = byGenre[selectedGenreId]
                val sections = if (selectedGenreId == null) emptyList() else page?.sections?.toHomeSections(selectedGenreId)
                HomeBrowse.Data(
                    featured = featured,
                    genres = genres,
                    selectedGenreId = selectedGenreId,
                    sections = sections,
                    carouselAfter =
                        when {
                            featured.isEmpty() -> null

                            !hasHistory -> 0

                            // It isn't about the genre, so it only joins the rows of the general one.
                            selectedGenreId != genres.firstOrNull()?.id -> null

                            else -> minOf(ROWS_BEFORE_CAROUSEL, sections?.size ?: ROWS_BEFORE_CAROUSEL)
                        },
                    genreError = page?.error,
                    isLoadingMore = page?.isLoadingMore == true,
                    loadMoreFailed = page?.loadMoreFailed == true,
                )
            }
        }

    private fun MetadataBrowseItem.isPlayable() = this is MetadataBrowseItem.Album || this is MetadataBrowseItem.Playlist || this is MetadataBrowseItem.Track

    companion object {
        const val MAX_RECENT = 8
        private const val ROWS_BEFORE_CAROUSEL = 2
        private const val PRELOAD_ROWS = 2
    }
}

internal fun List<MetadataBrowseSection>.toHomeSections(genreId: String): List<HomeSection> =
    mapIndexedNotNull { index, section ->
        if (section.items.isEmpty()) return@mapIndexedNotNull null
        HomeSection(
            key = "$genreId/$index",
            title = section.title,
            description = section.description?.takeIf { it.isNotBlank() },
            items = section.items,
            seeAll =
                section.moreLink
                    ?.takeIf { it.isNotBlank() }
                    ?.let { Routes.BrowseSection(genreId = genreId, sectionId = it, title = section.title) },
        )
    }
