/* Copyright (C) 2026 Kingkor Roy Tirtho and Spotube Contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.spotube.spotube.modules.library.playlist

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationResult
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationStrategy
import org.spotube.plugin_interfaces.plugin_apis.metadata.playlist.MetadataPlaylist
import org.spotube.spotube.modules.library.LibrarySourceFilter
import org.spotube.spotube.modules.library.local.LocalPlaylist
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryPlaylistLoaderTest {
    private val localPlaylist = LocalPlaylist(id = "local:one", name = "Road trip")
    private val nextPage = PaginationStrategy.Offset(20, 20)

    @Test
    fun localPlaylistsAreVisibleWhileOnlineRequestIsPendingAndAfterItFails() = runTest {
        val onlineRequest = CompletableDeferred<PaginationResult<MetadataPlaylist>?>()
        val library = Fixture(this) { onlineRequest.await() }

        library.loader.loadInitial(onlineAvailable = true)
        runCurrent()
        assertEquals(listOf("local:one"), library.ids)
        assertFalse(library.data.loading)
        assertTrue(library.data.loadingMore)

        library.filter.value = LibrarySourceFilter.Local
        runCurrent()
        assertEquals(listOf("local:one"), library.ids)
        assertFalse(library.data.loadingMore)

        onlineRequest.completeExceptionally(IllegalStateException("Network unavailable"))
        runCurrent()
        assertEquals(listOf("local:one"), library.ids)
        assertNull(library.data.onlineError)

        library.filter.value = LibrarySourceFilter.All
        runCurrent()
        assertEquals(listOf("local:one"), library.ids)
        assertEquals("Network unavailable", library.data.onlineError)

        library.filter.value = LibrarySourceFilter.Online
        runCurrent()
        assertTrue(library.ids.isEmpty())
        assertEquals("Network unavailable", library.data.onlineError)
    }

    @Test
    fun filtersAndSearchWorkWithBothSourcesLoaded() = runTest {
        val library = Fixture(this) { page("online:one") }
        library.loader.loadInitial(onlineAvailable = true)
        runCurrent()
        assertEquals(listOf("online:one", "local:one"), library.ids)
        assertFalse(library.data.loading)

        library.filter.value = LibrarySourceFilter.Online
        runCurrent()
        assertEquals(listOf("online:one"), library.ids)

        library.filter.value = LibrarySourceFilter.Local
        runCurrent()
        assertEquals(listOf("local:one"), library.ids)

        library.filter.value = LibrarySourceFilter.All
        library.query.value = "road"
        runCurrent()
        assertEquals(listOf("local:one"), library.ids)
    }

    @Test
    fun localChangesAreVisibleAfterOnlineFailureAndRetryRecovers() = runTest {
        var offline = true
        val library = Fixture(this) {
            check(!offline) { "Network unavailable" }
            page("online:one")
        }
        library.loader.loadInitial(onlineAvailable = true)
        runCurrent()
        assertEquals("Network unavailable", library.data.onlineError)

        library.local.value = listOf(
            localPlaylist.copy(name = "Renamed"),
            LocalPlaylist(id = "local:two", name = "New playlist")
        )
        runCurrent()
        assertEquals(listOf("Renamed", "New playlist"), library.data.items.map { it.title })

        offline = false
        library.loader.retry()
        runCurrent()
        assertEquals(listOf("online:one", "local:one", "local:two"), library.ids)
        assertNull(library.data.onlineError)
    }

    @Test
    fun unavailableOnlineSourceSkipsFetchAndLogoutClearsOnlineRows() = runTest {
        var requests = 0
        val library = Fixture(this) {
            requests++
            page("online:one")
        }
        library.loader.loadInitial(onlineAvailable = false)
        runCurrent()
        assertEquals(0, requests)
        assertFalse(library.data.onlineAvailable)
        assertEquals(listOf("local:one"), library.ids)

        library.loader.loadInitial(onlineAvailable = true)
        runCurrent()
        assertEquals(listOf("online:one", "local:one"), library.ids)

        library.loader.loadInitial(onlineAvailable = false)
        runCurrent()
        assertEquals(1, requests)
        assertFalse(library.data.onlineAvailable)
        assertEquals(listOf("local:one"), library.ids)
    }

    @Test
    fun failedPaginationKeepsEarlierRowsAndOnlyRetriesOnRequest() = runTest {
        val requests = mutableListOf<PaginationStrategy?>()
        var offline = true
        val library = Fixture(this) { cursor ->
            requests += cursor
            if (cursor == null) page("online:one", nextPage)
            else {
                check(!offline) { "Network unavailable" }
                page("online:two")
            }
        }

        library.loader.loadInitial(onlineAvailable = true)
        runCurrent()
        library.loader.loadMore()
        runCurrent()
        assertEquals(listOf("online:one", "local:one"), library.ids)
        assertEquals("Network unavailable", library.data.onlineError)

        library.loader.loadMore()
        runCurrent()
        assertEquals(listOf<PaginationStrategy?>(null, nextPage), requests)

        offline = false
        library.loader.retry()
        runCurrent()
        assertEquals(listOf<PaginationStrategy?>(null, nextPage, nextPage), requests)
        assertEquals(listOf("online:one", "online:two", "local:one"), library.ids)
        assertNull(library.data.onlineError)
    }

    @Test
    fun emptyLocalLibraryDoesNotWaitForOnlineOrShowAnOnlineError() = runTest {
        val request = CompletableDeferred<PaginationResult<MetadataPlaylist>?>()
        val library = Fixture(this) { request.await() }
        library.local.value = emptyList()
        library.loader.loadInitial(onlineAvailable = true)
        runCurrent()
        assertTrue(library.data.loading)

        library.filter.value = LibrarySourceFilter.Local
        runCurrent()
        assertTrue(library.ids.isEmpty())
        assertFalse(library.data.loading)

        request.completeExceptionally(IllegalStateException("Network unavailable"))
        runCurrent()
        assertNull(library.data.onlineError)
    }

    @Test
    fun changingAccountCancelsTheOldRequestWithoutPublishingItsResult() = runTest {
        var cancelled = false
        var requests = 0
        val library = Fixture(this) {
            if (++requests == 1) {
                try {
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
            }
            page("online:new")
        }
        library.loader.loadInitial(onlineAvailable = true)
        runCurrent()

        library.loader.loadInitial(onlineAvailable = true)
        runCurrent()
        assertTrue(cancelled)
        assertEquals(listOf("online:new", "local:one"), library.ids)
        assertNull(library.data.onlineError)
    }

    private inner class Fixture(
        scope: TestScope,
        fetch: suspend (PaginationStrategy?) -> PaginationResult<MetadataPlaylist>?
    ) {
        val query = MutableStateFlow("")
        val filter = MutableStateFlow(LibrarySourceFilter.All)
        val local = MutableStateFlow(listOf(localPlaylist))
        val loader = LibraryPlaylistLoader(scope.backgroundScope, fetch) { it.message.orEmpty() }
        private val state = loader.uiState(query, filter, local)
            .stateIn(scope.backgroundScope, SharingStarted.Eagerly, LibraryPlaylistsState.Loading)

        val data get() = state.value as LibraryPlaylistsState.Data
        val ids get() = data.items.map { it.id }
    }

    private fun page(id: String, next: PaginationStrategy? = null) = PaginationResult(
        items = listOf(MetadataPlaylist(id, id, null, emptyList(), 0, null, null)),
        totalCount = if (next == null) 1 else 2,
        nextPagination = next
    )
}
