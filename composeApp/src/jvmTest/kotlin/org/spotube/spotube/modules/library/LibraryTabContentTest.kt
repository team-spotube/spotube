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

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationResult
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationStrategy
import org.spotube.spotube.core.audioplayer.QueueCollectionEntry
import org.spotube.spotube.core.history.ListeningHistory
import org.spotube.spotube.core.history.PlayedCollection
import org.spotube.spotube.core.library.CollectionKind
import org.spotube.spotube.core.library.PinnedCollection
import org.spotube.spotube.modules.home.MetadataSource
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryTabContentTest {
    private data class Item(
        override val id: String,
        override val isLocal: Boolean = false,
        override val artistName: String? = null,
        override val title: String = id,
    ) : LibraryEntry {
        override val kind get() = if (isLocal) CollectionKind.LocalAlbum else CollectionKind.Album

        override fun matches(query: String) = title.contains(query, ignoreCase = true)
    }

    private val source = MutableStateFlow<MetadataSource>(MetadataSource.Ready("p", isLoggedIn = true))
    private val changes = MutableStateFlow(0)
    private val local = MutableStateFlow(listOf(Item("mine", isLocal = true)))
    private val history = MutableStateFlow<ListeningHistory?>(ListeningHistory())
    private val pins = MutableStateFlow(emptyList<PinnedCollection>())
    private var pages = listOf(listOf(Item("delta"), Item("Bravo")), listOf(Item("alpha")), listOf(Item("charlie")))
    private var failAt: Int? = null
    private var gate: CompletableDeferred<Unit>? = null
    private val fetched = mutableListOf<Int>()
    private val library = LibraryState()

    @BeforeTest
    fun setMain() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun resetMain() = Dispatchers.resetMain()

    private fun TestScope.tab(tab: LibraryTab = LibraryTab.Albums): LibraryTabContent<Item> {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        library.onTabSelected(tab)
        val content =
            LibraryTabContent(tab, backgroundScope, library, source, changes, local, history, pins, dispatcher) { page ->
                val index = (page as? PaginationStrategy.Offset)?.offset ?: 0
                fetched += index
                if (index > 0) gate?.await()
                if (failAt == index) error("offline")
                PaginationResult(pages[index], -1, PaginationStrategy.Offset(index + 1, 1).takeIf { index < pages.lastIndex })
            }
        backgroundScope.launch(dispatcher) { content.state.collect {} }
        return content
    }

    private val LibraryTabContent<Item>.ids get() = state.value.items.map { it.id }

    @Test
    fun theDefaultOrderIsThePluginsOwnAndLoadsOnlyWhatIsSeen() =
        runTest(UnconfinedTestDispatcher()) {
            val tab = tab()
            assertEquals(listOf("delta", "Bravo", "mine"), tab.ids)
            assertEquals(listOf(0), fetched)
            assertNull(tab.state.value.notice)

            tab.onItemsVisible(0, 3)
            assertEquals(listOf("delta", "Bravo", "alpha", "mine"), tab.ids)
        }

    @Test
    fun aSortLoadsTheRestFirst() =
        runTest(UnconfinedTestDispatcher()) {
            val tab = tab()
            gate = CompletableDeferred()
            library.setSort(LibraryTab.Albums, LibrarySort.Title)
            assertEquals(listOf("Bravo", "delta", "mine"), tab.ids)
            assertEquals(LibraryNotice.Partial(2, LibraryNotice.Partial.Progress.Loading), tab.state.value.notice)

            gate!!.complete(Unit)
            assertEquals(listOf("alpha", "Bravo", "charlie", "delta", "mine"), tab.ids)
            assertNull(tab.state.value.notice)
        }

    @Test
    fun aSortThatCouldNotLoadTheRestSaysSoAndCanBeRetried() =
        runTest(UnconfinedTestDispatcher()) {
            failAt = 1
            val tab = tab()
            library.setSort(LibraryTab.Albums, LibrarySort.Title)
            assertEquals(LibraryNotice.Partial(2, LibraryNotice.Partial.Progress.Failed), tab.state.value.notice)

            failAt = null
            tab.loadMore()
            assertEquals(listOf("alpha", "Bravo", "charlie", "delta", "mine"), tab.ids)
            assertNull(tab.state.value.notice)
        }

    @Test
    fun aHugeLibraryPausesAndGoesOnWhenAsked() =
        runTest(UnconfinedTestDispatcher()) {
            val step = LibraryTabContent.LOAD_ALL_STEP
            pages = List(3) { page -> List(step) { Item("${page}x$it") } }
            val tab = tab()
            library.setSort(LibraryTab.Albums, LibrarySort.Title)
            assertEquals(LibraryNotice.Partial(step, LibraryNotice.Partial.Progress.Paused), tab.state.value.notice)
            tab.loadMore()
            assertEquals(LibraryNotice.Partial(2 * step, LibraryNotice.Partial.Progress.Paused), tab.state.value.notice)
        }

    @Test
    fun aFilterKeepsLookingBeforeSayingNothingMatches() =
        runTest(UnconfinedTestDispatcher()) {
            val tab = tab()
            gate = CompletableDeferred()
            library.setQuery(LibraryTab.Albums, "charl")
            androidx.compose.runtime.snapshots.Snapshot
                .sendApplyNotifications()
            assertTrue(tab.state.value.isLoading)
            assertFalse(tab.state.value.isEmpty)

            gate!!.complete(Unit)
            assertEquals(listOf("charlie"), tab.ids)
        }

    @Test
    fun recentlyPlayedIgnoresOtherPluginsAndKeepsTheRestInOrder() =
        runTest(UnconfinedTestDispatcher()) {
            fun played(
                id: String,
                plugin: String?,
            ) = PlayedCollection(QueueCollectionEntry.Album(id), id, isLocal = plugin == null, pluginId = plugin)
            history.value = ListeningHistory(collections = listOf(played("Bravo", "other"), played("mine", null), played("alpha", "p")))
            val tab = tab()
            library.setSort(LibraryTab.Albums, LibrarySort.RecentlyPlayed)
            assertEquals(listOf("mine", "alpha", "delta", "Bravo", "charlie"), tab.ids)
        }

    @Test
    fun albumsWithoutAnArtistComeLast() =
        runTest(UnconfinedTestDispatcher()) {
            pages = listOf(listOf(Item("one"), Item("two", artistName = "Zola"), Item("three", artistName = "abba")))
            val tab = tab()
            library.setSort(LibraryTab.Albums, LibrarySort.Artist)
            assertEquals(listOf("three", "two", "mine", "one"), tab.ids)
        }

    @Test
    fun pinnedItemsLeadInTheOrderTheyWerePinned() =
        runTest(UnconfinedTestDispatcher()) {
            pins.value =
                listOf(
                    PinnedCollection("mine", CollectionKind.LocalAlbum, ""),
                    PinnedCollection("gone", CollectionKind.Album, ""),
                    // A playlist that happens to share an album's id.
                    PinnedCollection("delta", CollectionKind.Playlist, ""),
                    PinnedCollection("Bravo", CollectionKind.Album, ""),
                )
            val tab = tab()
            assertEquals(listOf("mine", "Bravo", "delta"), tab.ids)
            assertEquals(
                setOf("mine", "Bravo"),
                tab.state.value.items
                    .filter(tab.state.value::isPinned)
                    .map { it.id }
                    .toSet(),
            )
        }

    @Test
    fun loadingAPageDoesNotStartOverButAChangeRefreshesInPlace() =
        runTest(UnconfinedTestDispatcher()) {
            val tab = tab()
            tab.onItemsVisible(0, 3)
            assertEquals(listOf(0, 1), fetched)

            pages = listOf(listOf(Item("new"), Item("delta")), listOf(Item("alpha")), listOf(Item("charlie")))
            changes.value++
            assertEquals(listOf("new", "delta", "alpha", "mine"), tab.ids)
            assertFalse(tab.state.value.isLoading)
        }

    @Test
    fun withoutAnAccountTheDevicesMusicStaysAndTheReasonIsGiven() =
        runTest(UnconfinedTestDispatcher()) {
            source.value = MetadataSource.Ready("p", isLoggedIn = false)
            val tab = tab(LibraryTab.Playlists)
            assertEquals(listOf("mine"), tab.ids)
            assertEquals(LibraryNotice.SignIn, tab.state.value.notice)
            assertFalse(tab.state.value.showLikedTracks)
            assertTrue(fetched.isEmpty())

            source.value = MetadataSource.Missing(hasInstalledPlugins = false)
            assertEquals(LibraryNotice.ChoosePlugin, tab.state.value.notice)
            library.setSourceFilter(LibraryTab.Playlists, LibrarySourceFilter.Local)
            assertNull(tab.state.value.notice)
        }

    @Test
    fun aFailureOnlyTakesOverWhenThereIsNothingElse() =
        runTest(UnconfinedTestDispatcher()) {
            failAt = 0
            val tab = tab()
            assertEquals(LibraryNotice.LoadFailed, tab.state.value.notice)
            assertNull(tab.state.value.error)
            local.value = emptyList()
            assertEquals("offline", tab.state.value.error)
            assertNull(tab.state.value.notice)
        }
}
