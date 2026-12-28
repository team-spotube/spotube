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

import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationResult
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationStrategy
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.spotube.spotube.core.audioplayer.QueueEntry
import kotlin.random.Random

/**
 * Progress of a lazily-loaded collection backing the current queue, exposed to the Queue UI
 * (e.g. "50 / 1,240 tracks" + subtle loading indicator).
 */
data class LazyQueueProgress(
    val loadedCount: Int,
    val totalCount: Int?,
    val hasMore: Boolean,
    val isLoadingMore: Boolean = false
)

/**
 * Incremental track source attached to [org.spotube.spotube.core.audioplayer.AudioPlayerQueue].
 * Implementations are stateful and invoked sequentially under the queue's paging lock.
 */
interface LazyQueuePager {
    /** Total tracks in the backing collection when known; null if indeterminate. */
    val totalCount: Int?

    /** True if additional tracks may still be fetched. */
    val hasMore: Boolean

    /** Fetches the next batch of filtered [QueueEntry] items (at least [minItems] unless exhausted). */
    suspend fun nextBatch(minItems: Int = DEFAULT_BATCH_SIZE): List<QueueEntry>

    companion object {
        const val DEFAULT_BATCH_SIZE: Int = 20
    }
}

/**
 * Walks a paginated collection sequentially page by page on demand.
 */
class SequentialLazyQueuePager(
    initialNextPagination: PaginationStrategy?,
    override val totalCount: Int?,
    initialSeenIds: Set<String> = emptySet(),
    private val isBlacklisted: (MetadataTrack) -> Boolean = { false },
    private val fetchPage: suspend (PaginationStrategy) -> PaginationResult<MetadataTrack>?
) : LazyQueuePager {

    private var nextPagination: PaginationStrategy? = initialNextPagination
    private val seenIds = initialSeenIds.toMutableSet()

    override val hasMore: Boolean
        get() = nextPagination != null

    override suspend fun nextBatch(minItems: Int): List<QueueEntry> {
        val target = minItems.coerceAtLeast(1)
        val collected = mutableListOf<QueueEntry>()
        while (collected.size < target) {
            val strategy = nextPagination ?: break
            val page = fetchPage(strategy)
            if (page == null) {
                nextPagination = null
                break
            }
            nextPagination = page.nextPagination
            for (track in page.items) {
                if (isBlacklisted(track)) continue
                if (track.id.isNotBlank() && !seenIds.add(track.id)) continue
                collected.add(QueueEntry.StreamingTrack(track = track, url = ""))
            }
            if (page.items.isEmpty() && page.nextPagination == strategy) {
                // Guard against a misbehaving plugin returning the exact same pagination token forever.
                nextPagination = null
                break
            }
        }
        return collected
    }
}

/**
 * How a random-access [PaginationStrategy] maps a 0-based `pageIndex` to a plugin request.
 */
sealed interface RandomAccessProjection {
    val pageSize: Int

    fun strategyForPage(pageIndex: Int): PaginationStrategy

    data class ByOffset(override val pageSize: Int) : RandomAccessProjection {
        override fun strategyForPage(pageIndex: Int): PaginationStrategy =
            PaginationStrategy.Offset(offset = pageIndex * pageSize, limit = pageSize)
    }

    /**
     * [firstPageNumber] is 0 for 0-indexed page APIs (where page 0's `nextPagination` is `Page(1, …)`)
     * or 1 for 1-indexed page APIs (where page 1's `nextPagination` is `Page(2, …)`).
     */
    data class ByPage(
        override val pageSize: Int,
        val firstPageNumber: Int
    ) : RandomAccessProjection {
        override fun strategyForPage(pageIndex: Int): PaginationStrategy =
            PaginationStrategy.Page(page = firstPageNumber + pageIndex, pageSize = pageSize)
    }

    companion object {
        /**
         * Infers a random-access projection from the first page's [nextPagination] and item count,
         * or returns null if the plugin uses sequential-only pagination (`Cursor`/`Continuation`).
         */
        fun fromFirstPage(
            firstPageSize: Int,
            nextPagination: PaginationStrategy?
        ): RandomAccessProjection? = when (nextPagination) {
            is PaginationStrategy.Offset -> {
                val pageSize = nextPagination.offset.takeIf { it > 0 }
                    ?: nextPagination.limit.takeIf { it > 0 }
                    ?: firstPageSize
                if (pageSize > 0) ByOffset(pageSize) else null
            }

            is PaginationStrategy.Page -> {
                val pageSize = nextPagination.pageSize.takeIf { it > 0 } ?: firstPageSize
                // If page 0 returned next=Page(1, …), pages are 0-based; if next=Page(2, …), 1-based.
                val firstPageNumber = (nextPagination.page - 1).coerceAtLeast(0)
                if (pageSize > 0) ByPage(pageSize, firstPageNumber) else null
            }

            is PaginationStrategy.Cursor,
            is PaginationStrategy.Continuation,
            null -> null
        }
    }
}

/**
 * Shuffle pager using **projected pagination** for random-access collections (`Offset` / `Page`).
 *
 * Instead of downloading all `N` tracks upfront to shuffle them, this maintains a lazy partial
 * Fisher-Yates permutation over integer indices `[0 until totalCount]`. Each draw picks a random
 * global index `i`, projects it onto `pageIndex = i / pageSize`, fetches *only* that page (if not
 * already cached), caches all items from that page for future hits, and yields `page[i % pageSize]`.
 *
 * Starting shuffle playback on a 10,000-track playlist requires at most **1 projected page fetch**
 * instead of 200+ sequential fetches.
 */
class ProjectedShuffleQueuePager(
    initialTotalCount: Int,
    private val projection: RandomAccessProjection,
    initialPageCache: Map<Int, List<MetadataTrack>> = emptyMap(),
    initialSeenIds: Set<String> = emptySet(),
    private val isBlacklisted: (MetadataTrack) -> Boolean = { false },
    private val random: Random = Random.Default,
    private val fetchPage: suspend (PaginationStrategy) -> PaginationResult<MetadataTrack>?
) : LazyQueuePager {

    private val indices = IntArray(initialTotalCount.coerceAtLeast(0)) { it }
    private var cursor = 0
    private val pageCache = initialPageCache.toMutableMap()
    private val emptyPages = mutableSetOf<Int>()
    private val seenIds = initialSeenIds.toMutableSet()

    override val totalCount: Int = initialTotalCount.coerceAtLeast(0)

    override val hasMore: Boolean
        get() = cursor < indices.size

    /** Number of distinct pages currently cached in memory (useful for diagnostics & tests). */
    val cachedPageCount: Int
        get() = pageCache.size

    /**
     * Draws a single shuffled track, fetching at most the single projected page it belongs to
     * (or 0 fetches on a page-cache hit). Skips out-of-bounds indices, duplicates, and
     * blacklisted tracks until a valid track is found or all indices are exhausted.
     */
    suspend fun drawOne(): QueueEntry? {
        while (cursor < indices.size) {
            val swapIdx = random.nextInt(cursor, indices.size)
            val globalIndex = indices[swapIdx]
            indices[swapIdx] = indices[cursor]
            indices[cursor] = globalIndex
            cursor++

            val pageIndex = globalIndex / projection.pageSize
            val localIndex = globalIndex % projection.pageSize

            if (pageIndex in emptyPages) continue

            val pageItems = pageCache[pageIndex] ?: run {
                val fetched = fetchPage(projection.strategyForPage(pageIndex))?.items
                if (fetched.isNullOrEmpty()) {
                    emptyPages.add(pageIndex)
                    return@run null
                }
                pageCache[pageIndex] = fetched
                fetched
            } ?: continue

            val track = pageItems.getOrNull(localIndex) ?: continue
            if (isBlacklisted(track)) continue
            if (track.id.isNotBlank() && !seenIds.add(track.id)) continue

            return QueueEntry.StreamingTrack(track = track, url = "")
        }
        return null
    }

    override suspend fun nextBatch(minItems: Int): List<QueueEntry> {
        val target = minItems.coerceAtLeast(1)
        val collected = mutableListOf<QueueEntry>()
        while (collected.size < target && hasMore) {
            val entry = drawOne() ?: break
            collected.add(entry)
        }
        return collected
    }
}

/**
 * Fallback shuffle pager for sequential-only plugins (`Cursor` / `Continuation`) that cannot jump
 * to arbitrary offsets. Fetches a small window of pages per batch, shuffles the window, and yields
 * those tracks so playback still begins immediately from page 0 without waiting for the entire list.
 */
class WindowedShuffleQueuePager(
    initialNextPagination: PaginationStrategy?,
    override val totalCount: Int?,
    initialSeenIds: Set<String> = emptySet(),
    private val isBlacklisted: (MetadataTrack) -> Boolean = { false },
    private val pagesPerWindow: Int = 2,
    private val random: Random = Random.Default,
    private val fetchPage: suspend (PaginationStrategy) -> PaginationResult<MetadataTrack>?
) : LazyQueuePager {

    private var nextPagination: PaginationStrategy? = initialNextPagination
    private val seenIds = initialSeenIds.toMutableSet()
    private val buffer = ArrayDeque<QueueEntry>()

    override val hasMore: Boolean
        get() = buffer.isNotEmpty() || nextPagination != null

    override suspend fun nextBatch(minItems: Int): List<QueueEntry> {
        val target = minItems.coerceAtLeast(1)
        while (buffer.size < target && nextPagination != null) {
            val window = mutableListOf<QueueEntry>()
            var fetchedPages = 0
            while (fetchedPages < pagesPerWindow) {
                val strategy = nextPagination ?: break
                val page = fetchPage(strategy)
                if (page == null) {
                    nextPagination = null
                    break
                }
                nextPagination = page.nextPagination
                fetchedPages++
                for (track in page.items) {
                    if (isBlacklisted(track)) continue
                    if (track.id.isNotBlank() && !seenIds.add(track.id)) continue
                    window.add(QueueEntry.StreamingTrack(track = track, url = ""))
                }
                if (page.items.isEmpty() && page.nextPagination == strategy) {
                    nextPagination = null
                    break
                }
            }
            window.shuffle(random)
            buffer.addAll(window)
        }
        val out = mutableListOf<QueueEntry>()
        while (out.size < target && buffer.isNotEmpty()) {
            out.add(buffer.removeFirst())
        }
        return out
    }
}

/**
 * Wraps an already-fetched initial batch of entries followed by an optional [delegate] pager.
 * Used when queueing a second lazy collection behind an already-active lazy queue pager.
 */
class PreloadedLazyQueuePager(
    initialEntries: List<QueueEntry>,
    private val delegate: LazyQueuePager?
) : LazyQueuePager {
    private val pending = ArrayDeque(initialEntries)

    override val totalCount: Int?
        get() {
            if (delegate == null) return initialCount
            val dTotal = delegate.totalCount ?: return null
            // `delegate.totalCount` already includes the collection's full count (including page 0).
            return dTotal.coerceAtLeast(initialCount)
        }

    private val initialCount: Int = initialEntries.size

    override val hasMore: Boolean
        get() = pending.isNotEmpty() || (delegate?.hasMore == true)

    override suspend fun nextBatch(minItems: Int): List<QueueEntry> {
        val target = minItems.coerceAtLeast(1)
        val out = mutableListOf<QueueEntry>()
        while (out.size < target && pending.isNotEmpty()) {
            out.add(pending.removeFirst())
        }
        if (out.size < target && delegate?.hasMore == true) {
            out.addAll(delegate.nextBatch(target - out.size))
        }
        return out
    }
}

/**
 * Chains multiple [LazyQueuePager]s in FIFO order so appending a huge playlist to a queue that
 * is already lazily loading another playlist stays 100% lazy and preserves exact playback order.
 */
class ChainedLazyQueuePager(
    initialPagers: List<LazyQueuePager>
) : LazyQueuePager {
    // StateFlow.update is atomic on every target: enqueue and nextBatch can safely run from
    // different coroutines without touching a shared ArrayDeque.
    private val pagers = MutableStateFlow(initialPagers.filter { it.hasMore })

    /** Appends another pager to be drained after all previously queued pagers finish. */
    fun enqueue(pager: LazyQueuePager) {
        if (pager.hasMore) pagers.update { it + pager }
    }

    override val totalCount: Int?
        get() {
            val list = pagers.value
            if (list.isEmpty()) return 0
            var sum = 0
            for (p in list) {
                val t = p.totalCount ?: return null
                sum += t
            }
            return sum
        }

    override val hasMore: Boolean
        get() = pagers.value.any { it.hasMore }

    override suspend fun nextBatch(minItems: Int): List<QueueEntry> {
        val target = minItems.coerceAtLeast(1)
        val collected = mutableListOf<QueueEntry>()
        while (collected.size < target) {
            val list = pagers.value
            val head = list.firstOrNull() ?: break
            if (!head.hasMore) {
                pagers.update { current -> if (current.firstOrNull() === head) current.drop(1) else current }
                continue
            }
            val batch = head.nextBatch(target - collected.size)
            collected.addAll(batch)
            if (!head.hasMore) {
                pagers.update { current -> if (current.firstOrNull() === head) current.drop(1) else current }
            } else if (batch.isEmpty()) {
                // A pager that claims more but produced nothing would spin forever; drop it.
                pagers.update { current -> if (current.firstOrNull() === head) current.drop(1) else current }
            }
        }
        return collected
    }
}
