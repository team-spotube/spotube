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

package org.spotube.spotube.modules.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.spotube.plugin_interfaces.plugin_apis.metadata.artist.MetadataArtist
import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseGenre
import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseItem
import org.spotube.plugin_interfaces.plugin_apis.metadata.search.MetadataSupportedSearchType
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.history.RecentCollection
import org.spotube.spotube.core.history.RecentPlays
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.core.playback.CollectionPlaybackState
import org.spotube.spotube.core.ui.component.TrackOptionsAction
import org.spotube.spotube.modules.home.BrowseItemActions
import org.spotube.spotube.modules.home.BrowseSource
import org.spotube.spotube.modules.home.FeaturedItem
import org.spotube.spotube.modules.home.MetadataSource
import org.spotube.spotube.modules.home.Paged
import org.spotube.spotube.modules.home.Pager
import org.spotube.spotube.modules.home.key

/** One kind of result on the "All" tab. */
data class SearchRow(
    val type: MetadataSupportedSearchType,
    val items: List<MetadataBrowseItem>,
)

sealed interface SearchContent {
    /** Nothing typed yet. */
    data class Landing(
        val recentSearches: List<String> = emptyList(),
        val categories: List<MetadataBrowseGenre> = emptyList(),
        val recentlyPlayed: List<RecentCollection> = emptyList(),
    ) : SearchContent

    /** [type] is null until the plugin has said what it can search. */
    data class Loading(
        val type: MetadataSupportedSearchType?,
    ) : SearchContent

    data class Error(
        val message: String,
    ) : SearchContent

    /** The plugin can't search at all. */
    data object Unsupported : SearchContent

    /** [query] is the one that was answered, which may be a few letters behind the field. */
    data class NoResults(
        val query: String,
        val type: MetadataSupportedSearchType,
        val canSearchAll: Boolean,
    ) : SearchContent

    data class All(
        val top: FeaturedItem,
        val tracks: List<MetadataTrack>,
        val rows: List<SearchRow>,
    ) : SearchContent

    data class Tracks(
        val page: Paged<MetadataTrack>,
    ) : SearchContent

    data class Cards(
        val type: MetadataSupportedSearchType,
        val page: Paged<MetadataBrowseItem>,
    ) : SearchContent
}

data class SearchUiState(
    val query: String = "",
    /** Counts the changes of [query] that weren't typed, such as picking a recent search. */
    val queryRevision: Int = 0,
    /** Recent searches that match [query]. None while it is empty: the landing page lists them then. */
    val suggestions: List<String> = emptyList(),
    /** Results for [query] are on their way while older ones may still be shown. */
    val isSearching: Boolean = false,
    /** Empty until something is typed. */
    val tabs: List<MetadataSupportedSearchType> = emptyList(),
    val selectedTab: MetadataSupportedSearchType? = null,
    val content: SearchContent = SearchContent.Landing(),
    val tracks: TrackListContext = TrackListContext(),
    /** The artists of a song that has too many for its row, to pick one from. */
    val artistChoice: List<MetadataArtist.Basic> = emptyList(),
)

@OptIn(ExperimentalCoroutinesApi::class)
class SearchScreenViewModel(
    private val search: SearchSource,
    private val browse: BrowseSource,
    source: Flow<MetadataSource>,
    private val recentSearches: RecentSearches,
    private val recentPlays: RecentPlays,
    private val items: BrowseItemActions,
    private val trackActions: SearchTrackActions,
    private val navigation: NavigationCommands,
) : ViewModel() {
    private val logger = Logger.withTag("SearchScreenViewModel")

    private data class Model(
        val query: String = "",
        val queryRevision: Int = 0,
        /** Null until the plugin has answered. */
        val types: List<MetadataSupportedSearchType>? = null,
        val typesError: String? = null,
        val selected: MetadataSupportedSearchType? = null,
        val categories: List<MetadataBrowseGenre> = emptyList(),
        val artistChoice: List<MetadataArtist.Basic> = emptyList(),
    )

    private class Results(
        val query: String,
        val pager: Pager<MetadataBrowseItem>,
    )

    private data class Page(
        val query: String,
        val paged: Paged<MetadataBrowseItem>,
    )

    private data class Landing(
        val searches: List<String>,
        val plays: List<RecentCollection>,
    )

    private val model = MutableStateFlow(Model())

    /** What each tab found, and for which query. */
    private val results = MutableStateFlow<Map<MetadataSupportedSearchType, Results>>(emptyMap())
    private var queryJob: Job? = null
    private var pluginJob: Job? = null

    private val page: Flow<Page?> =
        combine(results, model.map { it.selected }) { results, selected -> results[selected] }
            .distinctUntilChanged()
            .flatMapLatest { found ->
                found?.pager?.state?.map { Page(found.query, it) } ?: flowOf(null)
            }

    private val top: Flow<FeaturedItem?> =
        combine(page, model.map { it.selected }) { page, selected ->
            page.takeIf { selected == MetadataSupportedSearchType.ALL }?.let { findTopResult(it.query, it.paged.items) }
        }.distinctUntilChanged().flatMapLatest { item ->
            if (item == null) flowOf(null) else items.playback(item).map { FeaturedItem(item, it) }
        }

    private val landing =
        combine(recentSearches.searches, recentPlays.recent(MAX_RECENT_PLAYS)) { searches, plays ->
            Landing(searches, plays.orEmpty())
        }

    val uiState: StateFlow<SearchUiState> =
        combine(model, page, top, landing, trackActions.context) { model, page, top, landing, tracks ->
            val isTyping = model.query.isNotBlank()
            val canSearch = model.typesError == null && model.types?.isEmpty() != true
            val isAnswered = page != null && !page.paged.isLoading && page.query == model.query.trim()
            SearchUiState(
                query = model.query,
                queryRevision = model.queryRevision,
                suggestions = if (isTyping) landing.searches.filter { it.contains(model.query.trim(), ignoreCase = true) } else emptyList(),
                isSearching = isTyping && canSearch && !isAnswered,
                tabs = if (isTyping) model.types.orEmpty() else emptyList(),
                selectedTab = model.selected,
                content = contentOf(model, page, top, landing),
                tracks = tracks,
                artistChoice = model.artistChoice,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SearchUiState())

    init {
        viewModelScope.launch {
            source.filterIsInstance<MetadataSource.Ready>().distinctUntilChanged().collect { loadPlugin() }
        }
    }

    fun onQueryChange(query: String) {
        if (query == model.value.query) return
        model.update { it.copy(query = query) }
        queryJob?.cancel()
        if (query.isBlank()) {
            clearResults()
            return
        }
        queryJob =
            viewModelScope.launch {
                delay(QUERY_DEBOUNCE_MS)
                search()
            }
    }

    /** The user asked for it, so it is worth remembering, unlike every pause while typing. */
    fun onSubmit() {
        queryJob?.cancel()
        remember()
        search()
    }

    fun onRecentSearchClick(query: String) {
        queryJob?.cancel()
        model.update { it.copy(query = query, queryRevision = it.queryRevision + 1) }
        onSubmit()
    }

    fun removeRecentSearch(query: String) {
        viewModelScope.launch { recentSearches.remove(query) }
    }

    fun clearRecentSearches() {
        viewModelScope.launch { recentSearches.clear() }
    }

    /** Does nothing for a [type] the plugin can't search, even if its mixed results contain some. */
    fun selectTab(type: MetadataSupportedSearchType) {
        if (model.value.types?.contains(type) == false) return
        model.update { it.copy(selected = type) }
        // Another query's results may stay up while typing, but not come back on another tab.
        if (results.value[type]?.query != model.value.query.trim()) drop(type)
        search()
    }

    fun retry() {
        if (model.value.typesError != null) loadPlugin() else currentResults()?.pager?.load()
    }

    fun loadMore() {
        currentResults()?.pager?.loadMore()
    }

    fun onItemsVisible(
        lastVisibleIndex: Int?,
        totalItems: Int,
    ) {
        currentResults()?.pager?.onItemsVisible(lastVisibleIndex, totalItems)
    }

    /** A card was opened or played; the cards do that themselves. */
    fun onResultOpened() = remember()

    fun openTopResult(item: FeaturedItem) {
        remember()
        items.open(item.item)
    }

    fun toggleTopResult(item: FeaturedItem) {
        remember()
        items.togglePlay(item.item)
    }

    fun playTrack(track: MetadataTrack) {
        remember()
        trackActions.play(track)
    }

    fun onTrackAction(
        track: MetadataTrack,
        action: TrackOptionsAction,
    ) = trackActions.handle(track, action)

    fun onBulkAction(
        tracks: List<MetadataTrack>,
        action: BulkTrackAction,
    ) = trackActions.handleAll(tracks, action)

    fun openArtist(artistId: String) {
        dismissArtists()
        remember()
        navigation.navigateTo(Routes.Artist(artistId))
    }

    fun openAlbum(albumId: String) {
        remember()
        navigation.navigateTo(Routes.Album(albumId))
    }

    fun showArtists(track: MetadataTrack) = model.update { it.copy(artistChoice = track.artists) }

    fun dismissArtists() = model.update { it.copy(artistChoice = emptyList()) }

    fun openCategory(genre: MetadataBrowseGenre) = navigation.navigateTo(Routes.BrowseGenre(genre.id, genre.name))

    fun openRecentPlay(item: RecentCollection) = recentPlays.open(item)

    fun toggleRecentPlay(item: RecentCollection) = recentPlays.toggle(item)

    /** Starts over: another plugin, or another account, answers differently. */
    private fun loadPlugin() {
        pluginJob?.cancel()
        clearResults()
        model.update { Model(query = it.query) }
        pluginJob =
            viewModelScope.launch {
                launch {
                    val genres = attempt("load the categories") { browse.genres() }.getOrNull().orEmpty()
                    // The first one is the plugin's general page, which is Home.
                    model.update { it.copy(categories = genres.drop(1)) }
                }
                attempt("load the search types") { search.supportedTypes() }.fold(
                    onSuccess = { supported ->
                        val types = TAB_ORDER.filter { it in supported }
                        model.update { it.copy(types = types, selected = types.firstOrNull()) }
                        search()
                    },
                    onFailure = { e -> model.update { it.copy(typesError = e.message ?: e.toString()) } },
                )
            }
    }

    private fun search() {
        val query = model.value.query.trim()
        val type = model.value.selected ?: return
        if (query.isEmpty()) return
        val current = results.value[type]
        if (current?.query == query && current.pager.state.value.error == null) return
        current?.pager?.cancel()
        val pager =
            Pager(
                scope = viewModelScope,
                key = { it.key },
                previous =
                    current
                        ?.pager
                        ?.state
                        ?.value
                        ?.items
                        .orEmpty(),
            ) { page ->
                search.search(query, type, page).also { found ->
                    trackActions.findSaved(found.items.mapNotNull { (it as? MetadataBrowseItem.Track)?.data?.id })
                }
            }
        results.update { it + (type to Results(query, pager)) }
    }

    private fun currentResults() = results.value[model.value.selected]

    private fun drop(type: MetadataSupportedSearchType) {
        results.value[type]?.pager?.cancel()
        results.update { it - type }
    }

    private fun clearResults() = results.value.keys.forEach(::drop)

    private fun remember() {
        val query = model.value.query
        viewModelScope.launch { recentSearches.add(query) }
    }

    private fun contentOf(
        model: Model,
        page: Page?,
        top: FeaturedItem?,
        landing: Landing,
    ): SearchContent {
        val type = model.selected
        val items = page?.paged?.items.orEmpty()
        return when {
            model.query.isBlank() -> {
                SearchContent.Landing(
                    recentSearches = landing.searches.take(MAX_RECENT_SEARCHES),
                    categories = model.categories,
                    recentlyPlayed = if (model.categories.isEmpty()) landing.plays else emptyList(),
                )
            }

            model.typesError != null -> {
                SearchContent.Error(model.typesError)
            }

            model.types?.isEmpty() == true -> {
                SearchContent.Unsupported
            }

            type == null || page == null || (page.paged.isLoading && items.isEmpty()) -> {
                SearchContent.Loading(type)
            }

            page.paged.error != null -> {
                SearchContent.Error(page.paged.error)
            }

            items.isEmpty() -> {
                SearchContent.NoResults(
                    query = page.query,
                    type = type,
                    canSearchAll =
                        type != MetadataSupportedSearchType.ALL &&
                            MetadataSupportedSearchType.ALL in model.types.orEmpty(),
                )
            }

            type == MetadataSupportedSearchType.ALL -> {
                val best = findTopResult(page.query, items) ?: items.first()
                val others = items.filter { it != best }
                SearchContent.All(
                    // [top] follows the page a moment later.
                    top = top?.takeIf { it.item == best } ?: FeaturedItem(best, CollectionPlaybackState.Idle),
                    tracks = others.tracks().take(MAX_TRACKS_IN_ALL),
                    rows =
                        ROW_ORDER.mapNotNull { kind ->
                            others
                                .filter { it.type == kind }
                                .take(MAX_CARDS_IN_ALL)
                                .takeIf { it.isNotEmpty() }
                                ?.let { SearchRow(kind, it) }
                        },
                )
            }

            type == MetadataSupportedSearchType.TRACK -> {
                with(page.paged) {
                    SearchContent.Tracks(Paged(items.tracks(), isLoading, error, hasMore, isLoadingMore, loadMoreFailed))
                }
            }

            else -> {
                SearchContent.Cards(type, page.paged)
            }
        }
    }

    private fun List<MetadataBrowseItem>.tracks() = mapNotNull { (it as? MetadataBrowseItem.Track)?.data }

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

    companion object {
        const val QUERY_DEBOUNCE_MS = 350L
        private const val MAX_RECENT_SEARCHES = 6
        private const val MAX_RECENT_PLAYS = 8
        private const val MAX_TRACKS_IN_ALL = 5
        private const val MAX_CARDS_IN_ALL = 12
        private val ROW_ORDER =
            listOf(
                MetadataSupportedSearchType.ARTIST,
                MetadataSupportedSearchType.ALBUM,
                MetadataSupportedSearchType.PLAYLIST,
                MetadataSupportedSearchType.USER,
            )
        private val TAB_ORDER =
            listOf(MetadataSupportedSearchType.ALL, MetadataSupportedSearchType.TRACK) + ROW_ORDER
    }
}
