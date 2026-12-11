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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.spotube.plugin_interfaces.plugin_apis.audio.StreamProtocol
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class TrackPreloaderTest {

    @BeforeTest
    fun setup() {
        startKoin {
            modules(module {
                factory { (tag: String?) -> Logger.withTag(tag ?: "test") }
            })
        }
    }

    @AfterTest
    fun teardown() {
        stopKoin()
    }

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

    private fun media(id: String) = MediaItem(
        title = "Track $id",
        artist = "Artist",
        album = "Album",
        duration = 180.seconds,
        coverURL = "",
        url = "http://127.0.0.1:14769/stream/$id"
    )

    private fun streamingEntry(id: String) = QueueEntry.StreamingTrack(
        track = track(id),
        url = "http://127.0.0.1:14769/stream/$id",
        protocol = StreamProtocol.PROGRESSIVE
    )

    private fun localEntry(id: String) = QueueEntry.LocalTrack(
        name = "Local $id",
        artists = listOf("Local Artist"),
        duration = 180_000L,
        album = null,
        coverBytes = null,
        url = "file:///music/$id.mp3"
    )

    @Test
    fun `upcomingStreamingTracks respects loop modes and skips local tracks`() {
        val playlist = listOf(media("a"), media("local"), media("b"), media("c"))
        val entries = listOf(streamingEntry("a"), localEntry("local"), streamingEntry("b"), streamingEntry("c"))

        // Skips local track and returns next 2 streaming tracks
        assertEquals(
            listOf("b", "c"),
            upcomingStreamingTracks(playlist[0], playlist, LoopState.NONE, entries, 2).map { it.id }
        )

        // LoopState.ONE returns empty (repeats same track)
        assertEquals(
            emptyList(),
            upcomingStreamingTracks(playlist[0], playlist, LoopState.ONE, entries, 2)
        )

        // LoopState.ALL wraps around from last track to index 0
        assertEquals(
            listOf("a", "b"),
            upcomingStreamingTracks(playlist[3], playlist, LoopState.ALL, entries, 2).map { it.id }
        )

        // LoopState.NONE at last track returns empty
        assertEquals(
            emptyList(),
            upcomingStreamingTracks(playlist[3], playlist, LoopState.NONE, entries, 2)
        )
    }

    @Test
    fun `preloader resolves next 2 upcoming tracks after debounce and supports warmTrack`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val preloaderScope = TestScope(dispatcher)
        val player = FakeAudioPlayer()
        val entries = listOf(streamingEntry("t0"), streamingEntry("t1"), streamingEntry("t2"), streamingEntry("t3"))
        val queueFlow = MutableStateFlow<List<QueueEntry>>(entries)
        val fakeQueue = object : AudioPlayerQueue {
            override val queueFlow: StateFlow<List<QueueEntry>> = queueFlow
            override val currentQueueEntryFlow: StateFlow<QueueEntry?> = MutableStateFlow(entries[0])
            override val currentCollectionEntryFlow: StateFlow<QueueCollectionEntry?> = MutableStateFlow(null)
            override val collectionHistoryFlow: StateFlow<List<QueueCollectionEntry>> = MutableStateFlow(emptyList())
            override suspend fun load(entries: List<QueueEntry>, autoPlay: Boolean, startPosition: Int, collectionEntry: QueueCollectionEntry?) = Unit
            override suspend fun addToQueue(entry: QueueEntry) = Unit
            override suspend fun addAllToQueue(entries: List<QueueEntry>, collectionEntry: QueueCollectionEntry?) = Unit
            override suspend fun addAllAfterCurrent(entries: List<QueueEntry>) = Unit
            override suspend fun removeFromQueue(entry: QueueEntry) = Unit
            override suspend fun removeFromQueueByMediaUrl(mediaUrl: String) = Unit
            override suspend fun move(fromIndex: Int, toIndex: Int) = Unit
            override suspend fun jumpTo(index: Int, autoPlay: Boolean) = Unit
            override suspend fun reloadCurrent() = Unit
            override suspend fun clear() = Unit
            override suspend fun getQueue(): List<QueueEntry> = entries
            override suspend fun getCurrentQueueEntry(): QueueEntry? = entries[0]
            override suspend fun getCurrentCollectionEntry(): QueueCollectionEntry? = null
            override suspend fun getCollectionHistory(): List<QueueCollectionEntry> = emptyList()
        }

        val resolved = mutableListOf<String>()
        val preloader = TrackPreloader(
            audioPlayer = player,
            queue = fakeQueue,
            resolveTrack = { resolved.add(it.id) },
            scope = preloaderScope.backgroundScope,
            debounce = 400.milliseconds,
            lookaheadCount = 2
        )

        player.load(listOf(media("t0"), media("t1"), media("t2"), media("t3")), autoPlay = true, startPosition = 0)
        preloaderScope.runCurrent()

        // Before debounce elapses, nothing pre-resolved yet
        assertEquals(emptyList(), resolved)

        // After debounce, t1 and t2 are pre-resolved
        preloaderScope.advanceTimeBy(450)
        preloaderScope.runCurrent()
        assertEquals(listOf("t1", "t2"), resolved)

        // warmTrack resolves immediately without waiting for debounce
        preloader.warmTrack(track("t99"))
        preloaderScope.runCurrent()
        assertEquals(listOf("t1", "t2", "t99"), resolved)
    }
}
