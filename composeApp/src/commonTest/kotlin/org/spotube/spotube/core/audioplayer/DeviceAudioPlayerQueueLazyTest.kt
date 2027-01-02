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

package org.spotube.spotube.core.audioplayer

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.spotube.plugin_interfaces.plugin_apis.audio.StreamProtocol
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationResult
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationStrategy
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.playback.SequentialLazyQueuePager
import org.spotube.spotube.core.server.ProxyPort
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class DeviceAudioPlayerQueueLazyTest {
    private lateinit var fakePlayer: FakeAudioPlayer
    private lateinit var fakeSettings: FakeSettingsProvider
    private lateinit var fakeRepo: FakeAudioPlayerQueueRepository
    private lateinit var fakePlugin: FakePluginProvider
    private lateinit var fakeBlacklist: FakeBlacklistRepository

    @BeforeTest
    fun setup() {
        startKoin {
            modules(
                module {
                    factory { (tag: String?) -> Logger.withTag(tag ?: "test") }
                },
            )
        }
        fakePlayer = FakeAudioPlayer()
        fakeSettings = FakeSettingsProvider()
        fakeRepo = FakeAudioPlayerQueueRepository()
        fakePlugin = FakePluginProvider()
        fakeBlacklist = FakeBlacklistRepository()
    }

    @AfterTest
    fun teardown() {
        stopKoin()
    }

    private fun createQueue() =
        DeviceAudioPlayerQueue(
            fakePlayer,
            fakeSettings,
            fakeRepo,
            fakePlugin,
            fakeBlacklist,
            ProxyPort().apply { update(ProxyPort.State.Bound(14769)) },
        )

    private fun track(id: String) =
        MetadataTrack(
            id = id,
            title = "Track $id",
            durationMs = 200_000L,
            trackNumber = 1,
            discNumber = 1,
            artists = emptyList(),
            album = null,
            thumbnails = null,
            explicit = false,
            popularity = 50,
            isrcCode = null,
            externalUri = null,
        )

    private fun entry(id: String) =
        QueueEntry.StreamingTrack(
            track = track(id),
            url = "http://127.0.0.1:14769/stream/$id",
            protocol = StreamProtocol.PROGRESSIVE,
        )

    private suspend fun awaitCondition(
        timeoutMs: Long = 2_000,
        predicate: () -> Boolean,
    ) {
        withContext(Dispatchers.IO) {
            withTimeout(timeoutMs.milliseconds) {
                while (!predicate()) {
                    delay(15.milliseconds)
                }
            }
        }
    }

    @Test
    fun `loadLazy starts playing immediately and tops up lookahead buffer when initial batch is small`() =
        runTest {
            val queue = createQueue()
            val pager =
                SequentialLazyQueuePager(
                    initialNextPagination = PaginationStrategy.Offset(1, 20),
                    totalCount = 60,
                    initialSeenIds = setOf("t0"),
                    fetchPage = { strategy ->
                        val offset = (strategy as PaginationStrategy.Offset).offset
                        val end = (offset + 20).coerceAtMost(60)
                        val next = if (end < 60) PaginationStrategy.Offset(end, 20) else null
                        PaginationResult((offset until end).map { track("t$it") }, 60, next)
                    },
                )

            queue.loadLazy(
                entries = listOf(entry("t0")),
                autoPlay = true,
                startPosition = 0,
                collectionEntry = QueueCollectionEntry.Playlist("pl-1"),
                pager = pager,
            )

            // Initial track was loaded immediately with a single load() call
            assertEquals(1, fakePlayer.loadCallCount)
            assertEquals("Track t0", fakePlayer.lastLoadPlaylist?.firstOrNull()?.title)

            // Background lookahead automatically appends the next 20 tracks
            awaitCondition { fakePlayer.playlistFlow.value.size == 21 }
            val progress = queue.lazyQueueProgressFlow.value
            assertNotNull(progress)
            assertEquals(21, progress.loadedCount)
            assertEquals(60, progress.totalCount)
            assertTrue(progress.hasMore)
        }

    @Test
    fun `only one batch is loaded at a time`() =
        runTest {
            repeat(100) {
                fakePlayer = FakeAudioPlayer()
                fakeRepo = FakeAudioPlayerQueueRepository() // or the last round's queue is restored
                val queue = createQueue()
                val pager =
                    SequentialLazyQueuePager(
                        initialNextPagination = PaginationStrategy.Offset(1, 20),
                        totalCount = 61,
                        initialSeenIds = setOf("t0"),
                        fetchPage = { strategy ->
                            val offset = (strategy as PaginationStrategy.Offset).offset
                            val next = if (offset + 20 < 61) PaginationStrategy.Offset(offset + 20, 20) else null
                            PaginationResult((offset until offset + 20).map { track("t$it") }, 61, next)
                        },
                    )
                queue.loadLazy(listOf(entry("t0")), autoPlay = true, startPosition = 0, pager = pager)
                withContext(Dispatchers.IO) { delay(30.milliseconds) }
                awaitCondition { fakePlayer.playlistFlow.value.size >= 21 }
                assertEquals((0..20).map { "Track t$it" }, fakePlayer.playlistFlow.value.map { it.title })
            }
        }

    @Test
    fun `adding a collection while a batch loads loses no tracks`() =
        runTest {
            val queue = createQueue()
            val fetching = CompletableDeferred<Unit>()
            val answer = CompletableDeferred<Unit>()
            val pager =
                SequentialLazyQueuePager(
                    initialNextPagination = PaginationStrategy.Offset(1, 5),
                    totalCount = 11,
                    initialSeenIds = setOf("a0"),
                    fetchPage = { strategy ->
                        val offset = (strategy as PaginationStrategy.Offset).offset
                        if (offset == 6) {
                            fetching.complete(Unit)
                            answer.await()
                        }
                        val next = if (offset == 1) PaginationStrategy.Offset(6, 5) else null
                        PaginationResult((offset until offset + 5).map { track("a$it") }, 11, next)
                    },
                )
            queue.loadLazy(listOf(entry("a0")), autoPlay = true, startPosition = 0, pager = pager)
            fetching.await()
            queue.addAllToQueueLazy((0..2).map { entry("b$it") }, QueueCollectionEntry.Playlist("pl-b"), pager = null)
            answer.complete(Unit)

            // Ten tracks after the current one still count as low, so the second collection follows.
            awaitCondition { fakePlayer.playlistFlow.value.size >= 14 }
            assertEquals(
                (0..10).map { "Track a$it" } + (0..2).map { "Track b$it" },
                fakePlayer.playlistFlow.value.map { it.title },
            )
        }

    @Test
    fun `requestMoreIfNeeded loads next page when scrolled near bottom and clears progress when exhausted`() =
        runTest {
            val queue = createQueue()
            val initialEntries = (0 until 20).map { entry("t$it") }
            val pager =
                SequentialLazyQueuePager(
                    initialNextPagination = PaginationStrategy.Offset(20, 20),
                    totalCount = 40,
                    initialSeenIds = (0 until 20).map { "t$it" }.toSet(),
                    fetchPage = { strategy ->
                        val offset = (strategy as PaginationStrategy.Offset).offset
                        PaginationResult((offset until 40).map { track("t$it") }, 40, null)
                    },
                )

            queue.loadLazy(
                entries = initialEntries,
                autoPlay = true,
                startPosition = 0,
                collectionEntry = QueueCollectionEntry.Playlist("pl-2"),
                pager = pager,
            )

            // 20 tracks loaded, currentIndex=0 -> above lookahead threshold, so page 2 not fetched yet
            assertEquals(20, fakePlayer.playlistFlow.value.size)

            // Scrolling near the top should NOT trigger a fetch
            queue.requestMoreIfNeeded(visibleLastIndex = 3)
            withContext(Dispatchers.IO) { delay(50.milliseconds) }
            assertEquals(20, fakePlayer.playlistFlow.value.size)

            // Scrolling near the bottom triggers the remaining 20 tracks
            queue.requestMoreIfNeeded(visibleLastIndex = 15)
            awaitCondition { fakePlayer.playlistFlow.value.size == 40 }
            awaitCondition { queue.lazyQueueProgressFlow.value == null }
            assertNull(queue.lazyQueueProgressFlow.value)
        }

    @Test
    fun `loading a new queue detaches active lazy pager so stale batches never leak`() =
        runTest {
            val queue = createQueue()
            val pager =
                SequentialLazyQueuePager(
                    initialNextPagination = PaginationStrategy.Offset(1, 20),
                    totalCount = 100,
                    initialSeenIds = setOf("old0"),
                    fetchPage = {
                        withContext(Dispatchers.IO) { delay(150.milliseconds) }
                        PaginationResult((1..20).map { track("old$it") }, 100, null)
                    },
                )

            queue.loadLazy(
                entries = listOf(entry("old0")),
                autoPlay = true,
                startPosition = 0,
                pager = pager,
            )

            // Immediately switch to a different single-track queue before the slow page arrives
            queue.load(listOf(entry("new0")), autoPlay = true, startPosition = 0)
            withContext(Dispatchers.IO) { delay(250.milliseconds) }

            assertEquals(1, fakePlayer.playlistFlow.value.size)
            assertEquals(
                "Track new0",
                fakePlayer.playlistFlow.value
                    .first()
                    .title,
            )
            assertNull(queue.lazyQueueProgressFlow.value)
        }

    @Test
    fun `addAllToQueueLazy chains behind an already-active lazy pager in exact order`() =
        runTest {
            val queue = createQueue()
            val initialA = (0 until 15).map { entry("a$it") }
            val pagerA =
                SequentialLazyQueuePager(
                    initialNextPagination = PaginationStrategy.Offset(15, 5),
                    totalCount = 20,
                    initialSeenIds = (0 until 15).map { "a$it" }.toSet(),
                    fetchPage = {
                        PaginationResult((15 until 20).map { track("a$it") }, 20, null)
                    },
                )
            val pagerB =
                SequentialLazyQueuePager(
                    initialNextPagination = PaginationStrategy.Offset(2, 3),
                    totalCount = 5,
                    initialSeenIds = setOf("b0", "b1"),
                    fetchPage = {
                        PaginationResult((2 until 5).map { track("b$it") }, 5, null)
                    },
                )

            queue.loadLazy(initialA, autoPlay = true, startPosition = 0, pager = pagerA)
            assertEquals(15, fakePlayer.playlistFlow.value.size)

            // Add playlist B lazily while playlist A still has unloaded tail tracks
            queue.addAllToQueueLazy(
                entries = listOf(entry("b0"), entry("b1")),
                collectionEntry = QueueCollectionEntry.Playlist("pl-b"),
                pager = pagerB,
            )
            // B's entries must NOT jump ahead of A's remaining tail
            assertEquals(15, fakePlayer.playlistFlow.value.size)

            // Scroll near the end: pulls A's remaining 5 + B's 5 = 25 total in exact order
            queue.requestMoreIfNeeded(visibleLastIndex = 12)
            awaitCondition { fakePlayer.playlistFlow.value.size == 25 }
            val titles = fakePlayer.playlistFlow.value.map { it.title }
            assertEquals("Track a19", titles[19])
            assertEquals("Track b0", titles[20])
            assertEquals("Track b4", titles[24])
        }
}
