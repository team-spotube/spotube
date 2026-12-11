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

package org.spotube.spotube.core.playback

import kotlinx.coroutines.test.runTest
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationResult
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationStrategy
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.audioplayer.QueueEntry
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LazyCollectionQueueSourceTest {

    private fun track(id: String) = MetadataTrack(
        id = id,
        title = "Track $id",
        durationMs = 180_000L,
        trackNumber = 1,
        discNumber = 1,
        artists = emptyList(),
        album = null,
        thumbnails = null,
        explicit = false,
        popularity = 50,
        isrcCode = null,
        externalUri = null
    )

    private fun QueueEntry.trackId(): String = (this as QueueEntry.StreamingTrack).track.id

    // ---------- RandomAccessProjection ----------

    @Test
    fun `infers ByOffset projection from Offset pagination`() {
        val proj = RandomAccessProjection.fromFirstPage(
            firstPageSize = 50,
            nextPagination = PaginationStrategy.Offset(offset = 50, limit = 50)
        )
        assertEquals(RandomAccessProjection.ByOffset(50), proj)
        assertEquals(PaginationStrategy.Offset(0, 50), proj?.strategyForPage(0))
        assertEquals(PaginationStrategy.Offset(700, 50), proj?.strategyForPage(14))
    }

    @Test
    fun `infers 0-based and 1-based ByPage projections accurately`() {
        val zeroBased = RandomAccessProjection.fromFirstPage(
            firstPageSize = 25,
            nextPagination = PaginationStrategy.Page(page = 1, pageSize = 25)
        )
        assertEquals(RandomAccessProjection.ByPage(pageSize = 25, firstPageNumber = 0), zeroBased)
        assertEquals(PaginationStrategy.Page(page = 3, pageSize = 25), zeroBased?.strategyForPage(3))

        val oneBased = RandomAccessProjection.fromFirstPage(
            firstPageSize = 25,
            nextPagination = PaginationStrategy.Page(page = 2, pageSize = 25)
        )
        assertEquals(RandomAccessProjection.ByPage(pageSize = 25, firstPageNumber = 1), oneBased)
        assertEquals(PaginationStrategy.Page(page = 4, pageSize = 25), oneBased?.strategyForPage(3))
    }

    @Test
    fun `returns null projection for Cursor and Continuation pagination`() {
        assertNull(RandomAccessProjection.fromFirstPage(20, PaginationStrategy.Cursor("abc", 20)))
        assertNull(RandomAccessProjection.fromFirstPage(20, PaginationStrategy.Continuation("tok")))
        assertNull(RandomAccessProjection.fromFirstPage(20, null))
    }

    // ---------- SequentialLazyQueuePager ----------

    @Test
    fun `sequential pager fetches only the pages needed for each batch`() = runTest {
        val fetchedOffsets = mutableListOf<Int>()
        val pager = SequentialLazyQueuePager(
            initialNextPagination = PaginationStrategy.Offset(10, 10),
            totalCount = 40,
            initialSeenIds = (0 until 10).map { "t$it" }.toSet(),
            fetchPage = { strategy ->
                val offset = (strategy as PaginationStrategy.Offset).offset
                fetchedOffsets.add(offset)
                val items = (offset until (offset + 10).coerceAtMost(40)).map { track("t$it") }
                val next = if (offset + 10 < 40) PaginationStrategy.Offset(offset + 10, 10) else null
                PaginationResult(items = items, totalCount = 40, nextPagination = next)
            }
        )

        assertTrue(pager.hasMore)
        val batch1 = pager.nextBatch(minItems = 10)
        assertEquals(10, batch1.size)
        assertEquals(listOf(10), fetchedOffsets)
        assertEquals("t10", batch1.first().trackId())
        assertTrue(pager.hasMore)

        val batch2 = pager.nextBatch(minItems = 20)
        assertEquals(20, batch2.size)
        assertEquals(listOf(10, 20, 30), fetchedOffsets)
        assertFalse(pager.hasMore)
    }

    @Test
    fun `sequential pager skips blacklisted and duplicate tracks`() = runTest {
        val pager = SequentialLazyQueuePager(
            initialNextPagination = PaginationStrategy.Offset(0, 5),
            totalCount = 5,
            initialSeenIds = setOf("t1"),
            isBlacklisted = { it.id == "t2" },
            fetchPage = {
                PaginationResult(
                    items = listOf(track("t0"), track("t1"), track("t2"), track("t3"), track("t3")),
                    totalCount = 5,
                    nextPagination = null
                )
            }
        )

        val batch = pager.nextBatch(minItems = 10)
        assertEquals(listOf("t0", "t3"), batch.map { it.trackId() })
        assertFalse(pager.hasMore)
    }

    // ---------- ProjectedShuffleQueuePager ----------

    @Test
    fun `projected shuffle draws first track from 1000-track playlist with at most 1 page fetch`() = runTest {
        val total = 1_000
        val pageSize = 50
        val allTracks = (0 until total).map { track("t$it") }
        val fetchedPages = mutableListOf<Int>()

        val pager = ProjectedShuffleQueuePager(
            initialTotalCount = total,
            projection = RandomAccessProjection.ByOffset(pageSize),
            initialPageCache = mapOf(0 to allTracks.subList(0, pageSize)),
            random = Random(42),
            fetchPage = { strategy ->
                val offset = (strategy as PaginationStrategy.Offset).offset
                fetchedPages.add(offset / pageSize)
                PaginationResult(
                    items = allTracks.subList(offset, (offset + pageSize).coerceAtMost(total)),
                    totalCount = total,
                    nextPagination = null
                )
            }
        )

        val first = pager.drawOne()
        assertNotNull(first)
        assertTrue(fetchedPages.size <= 1, "Expected at most 1 projected page fetch, got ${fetchedPages.size}")
        assertTrue(pager.hasMore)
    }

    @Test
    fun `projected shuffle visits every track exactly once and never fetches any page twice`() = runTest {
        val total = 230
        val pageSize = 50
        val allTracks = (0 until total).map { track("t$it") }
        val fetchedPages = mutableListOf<Int>()

        val pager = ProjectedShuffleQueuePager(
            initialTotalCount = total,
            projection = RandomAccessProjection.ByOffset(pageSize),
            initialPageCache = mapOf(0 to allTracks.subList(0, pageSize)),
            random = Random(1337),
            fetchPage = { strategy ->
                val offset = (strategy as PaginationStrategy.Offset).offset
                val pageIdx = offset / pageSize
                fetchedPages.add(pageIdx)
                PaginationResult(
                    items = allTracks.subList(offset, (offset + pageSize).coerceAtMost(total)),
                    totalCount = total,
                    nextPagination = null
                )
            }
        )

        val collected = mutableListOf<String>()
        while (pager.hasMore) {
            collected.addAll(pager.nextBatch(minItems = 25).map { it.trackId() })
        }

        // Every track visited exactly once, in shuffled order
        assertEquals(total, collected.size)
        assertEquals(allTracks.map { it.id }.toSet(), collected.toSet())
        assertTrue(collected != allTracks.map { it.id }, "Expected shuffled order, not sequential")

        // Page 0 was pre-cached; pages 1..4 should each be fetched at most once (total 4 fetches)
        assertEquals(4, fetchedPages.size)
        assertEquals(setOf(1, 2, 3, 4), fetchedPages.toSet())
        assertEquals(5, pager.cachedPageCount)
    }

    @Test
    fun `projected shuffle handles overestimated totalCount and blacklisted tracks gracefully`() = runTest {
        // Plugin claims 120 tracks, but actually only has 75 tracks across 2 pages (50 + 25).
        val realTracks = (0 until 75).map { track("t$it") }
        val blacklisted = setOf("t5", "t50", "t74")
        val pager = ProjectedShuffleQueuePager(
            initialTotalCount = 120,
            projection = RandomAccessProjection.ByPage(pageSize = 50, firstPageNumber = 1),
            initialPageCache = mapOf(0 to realTracks.subList(0, 50)),
            isBlacklisted = { it.id in blacklisted },
            random = Random(7),
            fetchPage = { strategy ->
                val page = (strategy as PaginationStrategy.Page).page // 1-based
                val start = (page - 1) * 50
                val items = if (start < realTracks.size) {
                    realTracks.subList(start, (start + 50).coerceAtMost(realTracks.size))
                } else {
                    emptyList()
                }
                PaginationResult(items = items, totalCount = 120, nextPagination = null)
            }
        )

        val collected = mutableListOf<String>()
        while (pager.hasMore) {
            collected.addAll(pager.nextBatch(minItems = 15).map { it.trackId() })
        }

        val expectedIds = realTracks.map { it.id }.filterNot { it in blacklisted }.toSet()
        assertEquals(expectedIds, collected.toSet())
        assertEquals(expectedIds.size, collected.size)
    }

    // ---------- WindowedShuffleQueuePager ----------

    @Test
    fun `windowed shuffle pager handles cursor-only plugins incrementally`() = runTest {
        val fetchedCursors = mutableListOf<String?>()
        val pager = WindowedShuffleQueuePager(
            initialNextPagination = PaginationStrategy.Cursor("c1", 5),
            totalCount = 20,
            initialSeenIds = (0 until 5).map { "t$it" }.toSet(),
            pagesPerWindow = 2,
            random = Random(99),
            fetchPage = { strategy ->
                val cursor = (strategy as PaginationStrategy.Cursor).cursor
                fetchedCursors.add(cursor)
                when (cursor) {
                    "c1" -> PaginationResult((5 until 10).map { track("t$it") }, 20, PaginationStrategy.Cursor("c2", 5))
                    "c2" -> PaginationResult((10 until 15).map { track("t$it") }, 20, PaginationStrategy.Cursor("c3", 5))
                    "c3" -> PaginationResult((15 until 20).map { track("t$it") }, 20, null)
                    else -> null
                }
            }
        )

        // First batch fetches 2 pages (c1, c2) = 10 tracks, not c3 yet
        val batch1 = pager.nextBatch(minItems = 5)
        assertEquals(5, batch1.size)
        assertEquals(listOf<String?>("c1", "c2"), fetchedCursors)
        assertTrue(pager.hasMore)

        // Drain the rest
        val rest = mutableListOf<String>()
        while (pager.hasMore) {
            rest.addAll(pager.nextBatch(minItems = 5).map { it.trackId() })
        }
        val allYielded = (batch1.map { it.trackId() } + rest)
        assertEquals((5 until 20).map { "t$it" }.toSet(), allYielded.toSet())
        assertEquals(listOf<String?>("c1", "c2", "c3"), fetchedCursors)
    }

    // ---------- ChainedLazyQueuePager & PreloadedLazyQueuePager ----------

    @Test
    fun `chained pager drains first playlist completely before lazily fetching second playlist`() = runTest {
        var secondFetched = false
        val pager1 = SequentialLazyQueuePager(
            initialNextPagination = PaginationStrategy.Offset(2, 2),
            totalCount = 4,
            initialSeenIds = setOf("a0", "a1"),
            fetchPage = {
                PaginationResult(listOf(track("a2"), track("a3")), 4, null)
            }
        )
        val pager2Tail = SequentialLazyQueuePager(
            initialNextPagination = PaginationStrategy.Offset(1, 2),
            totalCount = 3,
            initialSeenIds = setOf("b0"),
            fetchPage = {
                secondFetched = true
                PaginationResult(listOf(track("b1"), track("b2")), 3, null)
            }
        )
        val chained = ChainedLazyQueuePager(listOf(pager1))
        chained.enqueue(
            PreloadedLazyQueuePager(
                initialEntries = listOf(QueueEntry.StreamingTrack(track("b0"), "")),
                delegate = pager2Tail
            )
        )

        // First batch of 2 drains pager1 only — pager2Tail is NOT fetched yet
        val first = chained.nextBatch(minItems = 2)
        assertEquals(listOf("a2", "a3"), first.map { it.trackId() })
        assertFalse(secondFetched)
        assertTrue(chained.hasMore)

        // Next batch drains b0 then lazily fetches b1, b2
        val second = chained.nextBatch(minItems = 3)
        assertEquals(listOf("b0", "b1", "b2"), second.map { it.trackId() })
        assertTrue(secondFetched)
        assertFalse(chained.hasMore)
    }
}
