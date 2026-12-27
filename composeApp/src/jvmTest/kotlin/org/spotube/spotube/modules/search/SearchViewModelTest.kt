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

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import okio.Path.Companion.toPath
import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseGenre
import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseItem
import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseSection
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationResult
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationStrategy
import org.spotube.plugin_interfaces.plugin_apis.metadata.search.MetadataSupportedSearchType
import org.spotube.plugin_interfaces.plugin_apis.metadata.search.MetadataSupportedSearchType.ALBUM
import org.spotube.plugin_interfaces.plugin_apis.metadata.search.MetadataSupportedSearchType.ALL
import org.spotube.plugin_interfaces.plugin_apis.metadata.search.MetadataSupportedSearchType.TRACK
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.audioplayer.QueueCollectionEntry
import org.spotube.spotube.core.history.PlayedCollection
import org.spotube.spotube.core.history.RecentCollection
import org.spotube.spotube.core.history.RecentPlays
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.playback.CollectionPlaybackState
import org.spotube.spotube.core.ui.component.TrackOptionsAction
import org.spotube.spotube.modules.home.BrowseItemActions
import org.spotube.spotube.modules.home.BrowseSource
import org.spotube.spotube.modules.home.DiscoverRenders.album
import org.spotube.spotube.modules.home.DiscoverRenders.artist
import org.spotube.spotube.modules.home.DiscoverRenders.playlist
import org.spotube.spotube.modules.home.DiscoverRenders.track
import org.spotube.spotube.modules.home.MetadataSource
import org.spotube.spotube.modules.home.title
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelTest {
    private val source = MutableStateFlow<MetadataSource>(MetadataSource.Ready("p", isLoggedIn = true))
    private val search = FakeSearch()
    private val browse = FakeBrowse()
    private val tracks = FakeTrackActions()
    private val played = listOf(RecentCollection(PlayedCollection(QueueCollectionEntry.Playlist("a"), "a")))
    private lateinit var recent: RecentSearches

    @BeforeTest
    fun setMain() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun resetMain() = Dispatchers.resetMain()

    private fun TestScope.viewModel(): SearchScreenViewModel {
        val dir = Files.createTempDirectory("recent-searches").toString()
        recent =
            RecentSearches(PreferenceDataStoreFactory.createWithPath(scope = backgroundScope) { "$dir/s.preferences_pb".toPath() })
        val viewModel =
            SearchScreenViewModel(search, browse, source, recent, FakeRecents(flowOf(played)), NoActions, tracks, NavigationCommands())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
        runCurrent()
        return viewModel
    }

    private fun test(block: suspend TestScope.() -> Unit) = runTest(UnconfinedTestDispatcher(), testBody = block)

    private val SearchScreenViewModel.content get() = uiState.value.content

    private fun TestScope.type(
        viewModel: SearchScreenViewModel,
        query: String,
    ) {
        viewModel.onQueryChange(query)
        advanceTimeBy(SearchScreenViewModel.QUERY_DEBOUNCE_MS + 1)
        runCurrent()
    }

    @Test
    fun landingOffersCategoriesWithoutTheGeneralOne() =
        test {
            val landing = assertIs<SearchContent.Landing>(viewModel().content)
            assertEquals(listOf("pop", "rock"), landing.categories.map { it.id })
            assertEquals(emptyList(), landing.recentlyPlayed)
        }

    @Test
    fun landingFallsBackToWhatWasPlayed() =
        test {
            browse.genreIds = listOf("all")
            assertEquals(played, assertIs<SearchContent.Landing>(viewModel().content).recentlyPlayed)
        }

    @Test
    fun typingSuggestsMatchingRecentSearches() =
        test {
            val viewModel = viewModel()
            for (query in listOf("daft punk", "tame impala")) recent.add(query)
            runCurrent()
            assertEquals(emptyList(), viewModel.uiState.value.suggestions)
            type(viewModel, "Daf")
            assertEquals(listOf("daft punk"), viewModel.uiState.value.suggestions)
        }

    @Test
    fun typingSearchesOnceAndIsNotRemembered() =
        test {
            val viewModel = viewModel()
            for (query in listOf("d", "du", "dua")) viewModel.onQueryChange(query)
            assertTrue(viewModel.uiState.value.isSearching)
            type(viewModel, "dua l")
            assertEquals(listOf("dua l"), search.queries)
            assertEquals(emptyList(), recent.searches.first())
        }

    @Test
    fun submittingAndOpeningAResultAreRemembered() =
        test {
            val viewModel = viewModel()
            type(viewModel, "dua")
            viewModel.onSubmit()
            assertEquals(listOf("dua"), recent.searches.first { it.isNotEmpty() })
            type(viewModel, "abba")
            viewModel.onResultOpened()
            assertEquals(listOf("abba", "dua"), recent.searches.first { it.size == 2 })
            // The same search in another case moves up instead of appearing twice.
            recent.add("DUA ")
            assertEquals(listOf("DUA", "abba"), recent.searches.first())
            recent.remove("abba")
            assertEquals(listOf("DUA"), recent.searches.first())
        }

    @Test
    fun aSongPlaysThroughTheHandlerThatKeepsTheQueue() =
        test {
            val viewModel = viewModel()
            type(viewModel, "dua")
            val song = track(1, "Levitating", "Dua Lipa")
            viewModel.playTrack(song)
            assertEquals(listOf(song), tracks.played)
        }

    @Test
    fun aSlowAnswerNeverReplacesANewerOne() =
        test {
            val viewModel = viewModel()
            // Ignores being cancelled, as a plugin call does.
            val slow = CompletableDeferred<Unit>()
            search.gates["slow"] = slow
            type(viewModel, "slow")
            type(viewModel, "fast")
            slow.complete(Unit)
            runCurrent()
            assertEquals("fast", assertIs<SearchContent.All>(viewModel.content).top.item.title)
            assertEquals(false, viewModel.uiState.value.isSearching)
        }

    @Test
    fun olderResultsStayWhileTypingOn() =
        test {
            val viewModel = viewModel()
            type(viewModel, "one")
            val slow = CompletableDeferred<Unit>()
            search.gates["one two"] = slow
            type(viewModel, "one two")
            assertEquals("one", assertIs<SearchContent.All>(viewModel.content).top.item.title)
            assertTrue(viewModel.uiState.value.isSearching)
            // But another tab doesn't show what it found for an older search.
            viewModel.selectTab(TRACK)
            assertIs<SearchContent.Loading>(viewModel.content)
        }

    @Test
    fun aFailedSearchCanBeRetried() =
        test {
            val viewModel = viewModel()
            search.failure = IllegalStateException("offline")
            type(viewModel, "dua")
            assertEquals(SearchContent.Error("offline"), viewModel.content)
            search.failure = null
            viewModel.retry()
            assertIs<SearchContent.All>(viewModel.content)
        }

    @Test
    fun failingToLearnTheTypesCanBeRetriedToo() =
        test {
            search.failure = IllegalStateException("offline")
            val viewModel = viewModel()
            type(viewModel, "dua")
            assertEquals(SearchContent.Error("offline"), viewModel.content)
            search.failure = null
            viewModel.retry()
            assertIs<SearchContent.All>(viewModel.content)
        }

    @Test
    fun noResultsNamesTheAnsweredSearch() =
        test {
            val viewModel = viewModel()
            search.isEmpty = true
            type(viewModel, "zzz")
            assertEquals(SearchContent.NoResults("zzz", ALL, canSearchAll = false), viewModel.content)
            viewModel.selectTab(ALBUM)
            assertEquals(SearchContent.NoResults("zzz", ALBUM, canSearchAll = true), viewModel.content)
        }

    @Test
    fun aFailedPageKeepsTheResultsAndWaitsForRetry() =
        test {
            val viewModel = viewModel()
            search.next = PaginationStrategy.Offset(20, 20)
            type(viewModel, "dua")
            viewModel.selectTab(TRACK)
            search.failure = IllegalStateException("offline")
            viewModel.onItemsVisible(0, 1)
            val page = assertIs<SearchContent.Tracks>(viewModel.content).page
            assertEquals(1, page.items.size)
            assertTrue(page.loadMoreFailed)
            val calls = search.queries.size
            viewModel.onItemsVisible(0, 1)
            assertEquals(calls, search.queries.size)
        }

    @Test
    fun clearingTheFieldReturnsToTheLandingAndForgetsTheResults() =
        test {
            val viewModel = viewModel()
            type(viewModel, "dua")
            viewModel.onQueryChange("")
            assertIs<SearchContent.Landing>(viewModel.content)
            assertEquals(emptyList(), viewModel.uiState.value.tabs)
            viewModel.onQueryChange("abba")
            assertIs<SearchContent.Loading>(viewModel.content)
        }

    @Test
    fun onlyChangesThatWerentTypedReplaceTheField() =
        test {
            val viewModel = viewModel()
            type(viewModel, "dua")
            assertEquals(0, viewModel.uiState.value.queryRevision)
            viewModel.onRecentSearchClick("abba")
            assertEquals("abba" to 1, viewModel.uiState.value.run { query to queryRevision })
        }

    @Test
    fun kindsThePluginCannotSearchHaveNoTab() =
        test {
            val viewModel = viewModel()
            type(viewModel, "dua")
            viewModel.selectTab(MetadataSupportedSearchType.PLAYLIST)
            assertEquals(ALL, viewModel.uiState.value.selectedTab)
            assertEquals(listOf("dua"), search.queries)
        }

    @Test
    fun switchingPluginsSearchesAgain() =
        test {
            val viewModel = viewModel()
            type(viewModel, "dua")
            source.value = MetadataSource.Ready("q", isLoggedIn = false)
            runCurrent()
            assertEquals(listOf("dua", "dua"), search.queries)
        }

    @Test
    fun theTopResultIsTheOneMeant() {
        val lipa = MetadataBrowseItem.Artist(artist(1, "Dua Lipa"))
        val levitating = MetadataBrowseItem.Track(track(2, "Levitating", "Dua Lipa"))
        val remix = MetadataBrowseItem.Track(track(3, "Levitating (Remix)", "Dua Lipa"))
        val homonym = MetadataBrowseItem.Album(album(4, "Levitating", "Someone"))
        val mix = MetadataBrowseItem.Playlist(playlist(5, "This is Dua Lipa"))
        // Grouped by kind, songs first, the way plugins answer.
        val results = listOf(remix, levitating, lipa, homonym, mix)
        assertEquals(lipa, findTopResult("dua lipa", results))
        assertEquals(lipa, findTopResult(" DUA ", results))
        assertEquals(levitating, findTopResult("levitating", listOf(levitating, remix, lipa, homonym)))
        assertEquals(remix, findTopResult("dua lipa levitating remix", results))
        assertEquals(mix, findTopResult("this is dua", results))
        assertEquals(null, findTopResult("x", emptyList()))
    }

    private class FakeSearch : SearchSource {
        val queries = mutableListOf<String>()
        val gates = mutableMapOf<String, CompletableDeferred<Unit>>()
        var failure: Exception? = null
        var isEmpty = false
        var next: PaginationStrategy? = null

        override suspend fun supportedTypes(): List<MetadataSupportedSearchType> = failure?.let { throw it } ?: listOf(TRACK, ALBUM, ALL)

        override suspend fun search(
            query: String,
            type: MetadataSupportedSearchType,
            pagination: PaginationStrategy?,
        ): PaginationResult<MetadataBrowseItem> {
            queries += query
            withContext(NonCancellable) { gates[query]?.await() }
            failure?.let { throw it }
            if (isEmpty) return PaginationResult(emptyList(), 0, null)
            val found =
                if (type == ALBUM) {
                    MetadataBrowseItem.Album(album(1, query, "x"))
                } else {
                    MetadataBrowseItem.Track(track(1, query, "x"))
                }
            return PaginationResult(listOf(found), 1, next.takeIf { type != ALL })
        }
    }

    private class FakeTrackActions : SearchTrackActions {
        val played = mutableListOf<MetadataTrack>()
        override val context = flowOf(TrackListContext())

        override fun play(track: MetadataTrack) {
            played += track
        }

        override fun handle(
            track: MetadataTrack,
            action: TrackOptionsAction,
        ) = Unit

        override fun handleAll(
            tracks: List<MetadataTrack>,
            action: BulkTrackAction,
        ) = Unit

        override fun findSaved(ids: List<String>) = Unit
    }

    private class FakeRecents(
        private val items: Flow<List<RecentCollection>?>,
    ) : RecentPlays {
        override fun recent(limit: Int) = items

        override fun open(item: RecentCollection) = Unit

        override fun toggle(item: RecentCollection) = Unit
    }

    private object NoActions : BrowseItemActions {
        override fun playback(item: MetadataBrowseItem) = flowOf(CollectionPlaybackState.Idle)

        override fun togglePlay(item: MetadataBrowseItem) = Unit

        override fun open(item: MetadataBrowseItem) = Unit
    }

    private class FakeBrowse : BrowseSource {
        var genreIds = listOf("all", "pop", "rock")

        override suspend fun genres() = genreIds.map { MetadataBrowseGenre(it, it) }

        override suspend fun list(
            genreId: String,
            paginationStrategy: PaginationStrategy?,
        ): PaginationResult<MetadataBrowseSection> = PaginationResult(emptyList(), 0, null)
    }
}
