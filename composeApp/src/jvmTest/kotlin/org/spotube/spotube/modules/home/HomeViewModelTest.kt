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

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseGenre
import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseItem
import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseSection
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationResult
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationStrategy
import org.spotube.plugin_interfaces.plugin_apis.metadata.playlist.MetadataPlaylist
import org.spotube.spotube.core.audioplayer.QueueCollectionEntry
import org.spotube.spotube.core.history.PlayedCollection
import org.spotube.spotube.core.history.RecentCollection
import org.spotube.spotube.core.history.RecentPlays
import org.spotube.spotube.core.history.showableCollections
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.core.playback.CollectionPlaybackState
import org.spotube.spotube.modules.library.local.LocalMediaAlbum
import org.spotube.spotube.modules.library.local.LocalPlaylist
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModelTest {
    private val source = MutableStateFlow<MetadataSource>(MetadataSource.Ready("p", isLoggedIn = true))
    private val recent = MutableStateFlow<List<RecentCollection>?>(emptyList())
    private val browse = FakeBrowse()

    @BeforeTest
    fun setMain() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun resetMain() = Dispatchers.resetMain()

    private fun TestScope.home(): HomeScreenViewModel {
        val viewModel = HomeScreenViewModel(browse, source, FakeRecents(recent), NoActions, NavigationCommands())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
        return viewModel
    }

    private val HomeScreenViewModel.data get() = assertIs<HomeBrowse.Data>(uiState.value.browse)

    @Test
    fun carouselLeadsOnlyWithoutHistory() =
        runTest(UnconfinedTestDispatcher()) {
            browse.featured = listOf(item("f"))
            val viewModel = home()
            assertEquals(0, viewModel.data.carouselAfter)
            recent.value = listOf(played("a"))
            assertEquals(2, viewModel.data.carouselAfter)
            viewModel.selectGenre("pop")
            assertNull(viewModel.data.carouselAfter)
        }

    @Test
    fun noPluginShowsHistoryAndTheSetup() =
        runTest(UnconfinedTestDispatcher()) {
            source.value = MetadataSource.Missing(hasInstalledPlugins = false)
            recent.value = listOf(played("a"))
            val state = home().uiState.value
            assertEquals(1, state.recent?.size)
            assertEquals(HomeBrowse.NoPlugin(hasInstalledPlugins = false), state.browse)
        }

    @Test
    fun aPluginThatFailedToStartIsNotAnEndlessSkeleton() =
        runTest(UnconfinedTestDispatcher()) {
            source.value = MetadataSource.Failed("p")
            assertTrue(assertIs<HomeBrowse.NoPlugin>(home().uiState.value.browse).didNotStart)
        }

    @Test
    fun aFailureCanBeRetried() =
        runTest(UnconfinedTestDispatcher()) {
            browse.failure = IllegalStateException("offline")
            val viewModel = home()
            assertEquals(HomeBrowse.Error("offline"), viewModel.uiState.value.browse)
            browse.failure = null
            viewModel.retry()
            assertEquals(3, viewModel.data.sections?.size)
        }

    @Test
    fun aFailedPageKeepsTheRowsAndWaitsForRetry() =
        runTest(UnconfinedTestDispatcher()) {
            browse.next = PaginationStrategy.Offset(20, 20)
            val viewModel = home()
            browse.failure = IllegalStateException("offline")
            viewModel.onItemsVisible(9, 10)
            assertEquals(3, viewModel.data.sections?.size)
            assertTrue(viewModel.data.loadMoreFailed)
            val calls = browse.listCalls
            viewModel.onItemsVisible(9, 10)
            assertEquals(calls, browse.listCalls)
        }

    @Test
    fun aPageThatRepeatsItselfEndsThePaging() =
        runTest(UnconfinedTestDispatcher()) {
            browse.next = PaginationStrategy.Offset(20, 20)
            val viewModel = home()
            viewModel.loadMore()
            val calls = browse.listCalls
            viewModel.loadMore()
            assertEquals(calls, browse.listCalls)
            assertEquals(3, viewModel.data.sections?.size)
        }

    @Test
    fun aSlowGenreDoesNotReplaceTheOneChosenAfterIt() =
        runTest(UnconfinedTestDispatcher()) {
            val viewModel = home()
            val slow = CompletableDeferred<Unit>()
            browse.gates["pop"] = slow
            viewModel.selectGenre("pop")
            assertNull(viewModel.data.sections)
            viewModel.selectGenre("rock")
            slow.complete(Unit)
            assertEquals("rock", viewModel.data.selectedGenreId)
            assertEquals(
                "rock row 0",
                viewModel.data.sections
                    ?.first()
                    ?.title,
            )
        }

    @Test
    fun switchingPluginsStartsOver() =
        runTest(UnconfinedTestDispatcher()) {
            val viewModel = home()
            viewModel.selectGenre("pop")
            source.value = MetadataSource.Ready("q", isLoggedIn = false)
            assertEquals("all", viewModel.data.selectedGenreId)
        }

    @Test
    fun refreshKeepsTheGenreAndTheRowsMeanwhile() =
        runTest(UnconfinedTestDispatcher()) {
            val viewModel = home()
            viewModel.selectGenre("pop")
            val slow = CompletableDeferred<Unit>()
            browse.gates["pop"] = slow
            viewModel.refresh()
            assertTrue(viewModel.uiState.value.isRefreshing)
            assertEquals(
                "pop row 0",
                viewModel.data.sections
                    ?.first()
                    ?.title,
            )
            slow.complete(Unit)
            assertEquals(false, viewModel.uiState.value.isRefreshing)
            assertEquals("pop", viewModel.data.selectedGenreId)
        }

    @Test
    fun seeAllIsOfferedOnlyWithSomethingBehindIt() {
        val sections =
            listOf(
                MetadataBrowseSection("A", items = listOf(item("1")), moreLink = "link"),
                MetadataBrowseSection("B", items = listOf(item("2")), moreLink = " "),
                MetadataBrowseSection("C", items = listOf(item("3"))),
                MetadataBrowseSection("Empty", items = emptyList(), moreLink = "x"),
            ).toHomeSections("g")
        assertEquals(listOf("A", "B", "C"), sections.map { it.title })
        assertEquals(listOf(Routes.BrowseSection("g", "link", "A"), null, null), sections.map { it.seeAll })
    }

    @Test
    fun seeAllStopsWhenAPageAddsNothing() =
        runTest(UnconfinedTestDispatcher()) {
            browse.sublistPages = listOf(listOf(item("1"), item("2")), listOf(item("2"), item("3")), listOf(item("3")))
            val viewModel = BrowseSectionViewModel(Routes.BrowseSection("g", "link", "A"), browse)
            repeat(5) { viewModel.pager.loadMore() }
            assertEquals(
                listOf("1", "2", "3"),
                viewModel.pager.state.value.items
                    .map { it.title },
            )
            assertEquals(3, browse.sublistCalls)
        }

    @Test
    fun onlyWhatCanBeOpenedIsShown() {
        fun entry(
            id: String,
            pluginId: String?,
            isLocal: Boolean = false,
            album: Boolean = false,
        ) = PlayedCollection(if (album) QueueCollectionEntry.Album(id) else QueueCollectionEntry.Playlist(id), id, isLocal = isLocal, pluginId = pluginId)
        val played =
            listOf(
                entry("mine", "p"),
                entry("other", "q"),
                entry("local:1", null, isLocal = true),
                entry("local:gone", null, isLocal = true),
                entry("discovery", null, isLocal = true, album = true),
                entry("deleted", null, isLocal = true, album = true),
            )
        val playlists = listOf(LocalPlaylist("local:1", "Renamed"))
        val albums = listOf(LocalMediaAlbum("discovery", "Discovery", emptyList(), null))
        assertEquals(
            listOf("mine", "Renamed", "Discovery"),
            showableCollections(played, "p", playlists, albums, emptyList()).map { it.title },
        )
        assertEquals(
            listOf("Renamed", "Discovery"),
            showableCollections(played, null, playlists, albums, emptyList()).map { it.title },
        )
        // The index hasn't been read yet: albums keep the title they were remembered with.
        assertEquals(
            listOf("Renamed", "discovery", "deleted"),
            showableCollections(played, null, playlists, emptyList(), emptyList()).map { it.title },
        )
    }

    private fun played(id: String) = RecentCollection(PlayedCollection(QueueCollectionEntry.Playlist(id), id))

    internal class FakeRecents(
        private val items: Flow<List<RecentCollection>?>,
    ) : RecentPlays {
        override fun recent(limit: Int) = items

        override fun open(item: RecentCollection) = Unit

        override fun toggle(item: RecentCollection) = Unit
    }

    internal object NoActions : BrowseItemActions {
        override fun playback(item: MetadataBrowseItem) = flowOf(CollectionPlaybackState.Idle)

        override fun togglePlay(item: MetadataBrowseItem) = Unit

        override fun open(item: MetadataBrowseItem) = Unit
    }

    internal class FakeBrowse : BrowseSource {
        var featured: List<MetadataBrowseItem> = emptyList()
        var failure: Exception? = null
        var next: PaginationStrategy? = null
        var listCalls = 0
        var sublistCalls = 0
        var sublistPages: List<List<MetadataBrowseItem>> = emptyList()
        val gates = mutableMapOf<String, CompletableDeferred<Unit>>()

        override suspend fun featuredItems() = failure?.let { throw it } ?: featured

        var genreIds = listOf("all", "pop", "rock")

        override suspend fun genres() = genreIds.map { MetadataBrowseGenre(it, it) }

        override suspend fun list(
            genreId: String,
            paginationStrategy: PaginationStrategy?,
        ): PaginationResult<MetadataBrowseSection> {
            listCalls++
            gates[genreId]?.await()
            failure?.let { throw it }
            return PaginationResult(List(3) { MetadataBrowseSection("$genreId row $it", items = listOf(item("$it"))) }, 3, next)
        }

        override suspend fun sublist(
            genreId: String,
            parentId: String,
            paginationStrategy: PaginationStrategy?,
        ): PaginationResult<MetadataBrowseItem> = PaginationResult(sublistPages[sublistCalls], 0, PaginationStrategy.Offset(++sublistCalls, 20))

        override fun invalidateCaches() = Unit
    }

    private companion object {
        fun item(id: String) = MetadataBrowseItem.Playlist(MetadataPlaylist(id, id, null, emptyList(), 1, null, null))
    }
}
