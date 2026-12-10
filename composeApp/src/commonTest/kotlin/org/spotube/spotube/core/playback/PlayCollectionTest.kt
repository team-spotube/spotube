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

import co.touchlab.kermit.Logger
import kotlinx.coroutines.test.runTest
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.spotube.plugin_interfaces.plugin_apis.audio.StreamProtocol
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.audioplayer.DeviceAudioPlayerQueue
import org.spotube.spotube.core.audioplayer.FakeAudioPlayer
import org.spotube.spotube.core.audioplayer.FakeAudioPlayerQueueRepository
import org.spotube.spotube.core.audioplayer.FakeBlacklistRepository
import org.spotube.spotube.core.audioplayer.FakePluginProvider
import org.spotube.spotube.core.audioplayer.FakeSettingsProvider
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.QueueCollectionEntry
import org.spotube.spotube.core.audioplayer.QueueEntry
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The Play and Shuffle buttons of a playlist, album or Liked Songs page. */
class PlayCollectionTest {
    private lateinit var player: FakeAudioPlayer
    private lateinit var queue: DeviceAudioPlayerQueue
    private var fetchCount = 0

    private val playlist = QueueCollectionEntry.Playlist("pl-1")
    private val otherPlaylist = QueueCollectionEntry.Playlist("pl-2")
    private val tracks = listOf("a", "b", "c", "d").map(::entry)

    @BeforeTest
    fun setup() {
        startKoin {
            modules(module {
                factory { (tag: String?) -> Logger.withTag(tag ?: "test") }
            })
        }
        player = FakeAudioPlayer()
        queue = DeviceAudioPlayerQueue(
            player,
            FakeSettingsProvider(),
            FakeAudioPlayerQueueRepository(),
            FakePluginProvider(),
            FakeBlacklistRepository())
        fetchCount = 0
    }

    @AfterTest
    fun teardown() {
        stopKoin()
    }

    private fun entry(id: String) = QueueEntry.StreamingTrack(
        track = MetadataTrack(
            id = id, title = "Track $id", durationMs = 1000, trackNumber = null, discNumber = null,
            artists = emptyList(), album = null, thumbnails = null, explicit = null,
            popularity = null, isrcCode = null, externalUri = null),
        url = "http://127.0.0.1:14769/stream/$id",
        protocol = StreamProtocol.PROGRESSIVE)

    private suspend fun start(collection: QueueCollectionEntry, shuffle: Boolean) {
        startCollection(queue, player, collection, shuffle) {
            fetchCount++
            tracks
        }
    }

    private suspend fun startPlaylist() {
        start(playlist, shuffle = false)
        player.setPlayerState(PlayerState.PLAYING)
        player.resetCallCounts()
        fetchCount = 0
    }

    // ---- Page buttons (togglePlaybackOf / toggleShuffleOf) ----

    @Test
    fun pageButtonsDoNothingForACollectionThatIsNotPlaying() = runTest {
        startPlaylist()

        assertFalse(togglePlaybackOf(queue, player, otherPlaylist))
        assertFalse(toggleShuffleOf(queue, player, otherPlaylist))
        assertEquals(0, player.pauseCallCount)
        assertTrue(player.shuffleCalls.isEmpty())
    }

    @Test
    fun pauseOnThePlayingCollectionPauses() = runTest {
        startPlaylist()

        assertTrue(togglePlaybackOf(queue, player, playlist))

        assertEquals(1, player.pauseCallCount)
        assertEquals(0, player.loadCallCount)
    }

    @Test
    fun playOnThePausedCollectionResumes() = runTest {
        startPlaylist()
        player.setPlayerState(PlayerState.PAUSED)

        assertTrue(togglePlaybackOf(queue, player, playlist))

        assertEquals(1, player.playCallCount)
        assertEquals(0, player.pauseCallCount)
        assertEquals(0, player.loadCallCount)
    }

    @Test
    fun shuffleOnThePlayingCollectionTogglesShuffleMode() = runTest {
        startPlaylist()

        assertTrue(toggleShuffleOf(queue, player, playlist))
        assertTrue(player.shuffleModeFlow.value)
        assertTrue(toggleShuffleOf(queue, player, playlist))
        assertFalse(player.shuffleModeFlow.value)

        assertEquals(listOf(true, false), player.shuffleCalls)
        assertEquals(0, player.loadCallCount)
        assertEquals(0, player.pauseCallCount)
    }

    @Test
    fun whileLoadingTheButtonActsLikeThePlayerBar() = runTest {
        // Only PLAYING counts as playing, as for the player bar's play button: pausing a track
        // that is still opening isn't reliable on every platform.
        startPlaylist()
        player.setPlayerState(PlayerState.BUFFERING)

        assertFalse(collectionButtonsStateNow(queue, player, playlist).isPlaying)
        assertTrue(togglePlaybackOf(queue, player, playlist))

        assertEquals(0, player.pauseCallCount)
        assertEquals(1, player.playCallCount)
    }

    @Test
    fun anEmptiedQueueIsNoLongerActiveSoPlayLoadsTheCollectionAgain() = runTest {
        startPlaylist()
        player.setPlaylist(emptyList())

        assertEquals(CollectionButtonsState(), collectionButtonsStateNow(queue, player, playlist))
        assertFalse(togglePlaybackOf(queue, player, playlist))

        start(playlist, shuffle = false)
        assertEquals(1, player.loadCallCount)
    }

    @Test
    fun aFinishedQueueStaysActive() = runTest {
        // COMPLETED can't tell the end of the queue from the gap between two desktop tracks.
        startPlaylist()
        player.setPlayerState(PlayerState.COMPLETED)

        assertTrue(collectionButtonsStateNow(queue, player, playlist).isActive)
        start(playlist, shuffle = false)
        assertEquals(0, player.loadCallCount)
    }

    @Test
    fun buttonsShowWhatTheyActOn() {
        val album = QueueCollectionEntry.Album("pl-1")
        // An album with the playlist's id is a different collection.
        assertEquals(CollectionButtonsState(), collectionButtonsState(album, playlist, false, PlayerState.PLAYING, true))
        assertEquals(
            CollectionButtonsState(isActive = true, isPlaying = true, isShuffling = true),
            collectionButtonsState(playlist, playlist, false, PlayerState.PLAYING, true))
        assertEquals(
            CollectionButtonsState(isActive = true, isPlaying = false, isShuffling = false),
            collectionButtonsState(playlist, playlist, false, PlayerState.PAUSED, false))
        assertEquals(CollectionButtonsState(), collectionButtonsState(playlist, playlist, true, PlayerState.IDLE, true))
    }

    // ---- Starting a collection (cards, remote control, media session, page fallback) ----

    @Test
    fun playStartsTheCollectionInOrder() = runTest {
        start(playlist, shuffle = false)

        assertEquals(1, fetchCount)
        assertEquals(tracks.map { it.url }, player.lastLoadPlaylist?.map { it.url })
        assertEquals(0, player.lastLoadStartPosition)
        assertTrue(player.lastLoadAutoPlay)
        assertEquals(playlist, queue.currentCollectionEntryFlow.value)
        assertTrue(player.shuffleCalls.isEmpty())
    }

    @Test
    fun startingThePlayingCollectionNeverPausesOrRestartsIt() = runTest {
        startPlaylist()

        start(playlist, shuffle = false)

        assertEquals(0, player.pauseCallCount)
        assertEquals(0, player.playCallCount)
        assertEquals(0, player.loadCallCount)
        assertEquals(0, fetchCount)
    }

    @Test
    fun startingThePausedCollectionLeavesItPaused() = runTest {
        // e.g. Android's media session preparing the current collection without playing it.
        startPlaylist()
        player.setPlayerState(PlayerState.PAUSED)

        start(playlist, shuffle = false)

        assertEquals(0, player.playCallCount)
        assertEquals(0, player.loadCallCount)
    }

    @Test
    fun shuffleStartsAShuffledCopyEvenWhenTheCollectionIsPlaying() = runTest {
        // Unchanged start behaviour; toggling shuffle on the playing collection is the page
        // button's job (toggleShuffleOf).
        startPlaylist()

        start(playlist, shuffle = true)

        assertEquals(1, fetchCount)
        assertEquals(tracks.map { it.url }.sorted(), player.lastLoadPlaylist?.map { it.url }?.sorted())
        assertEquals(0, player.lastLoadStartPosition)
        assertTrue(player.lastLoadAutoPlay)
        assertTrue(player.shuffleCalls.isEmpty())
    }

    @Test
    fun anotherCollectionIsLoadedEvenWhileOneIsPlaying() = runTest {
        startPlaylist()

        start(otherPlaylist, shuffle = false)

        assertEquals(1, player.loadCallCount)
        assertEquals(0, player.pauseCallCount)
        assertEquals(otherPlaylist, queue.currentCollectionEntryFlow.value)
    }

    @Test
    fun emptyCollectionLeavesTheQueueAlone() = runTest {
        startCollection(queue, player, playlist, shuffle = true) { emptyList() }

        assertEquals(0, player.loadCallCount)
        assertTrue(player.shuffleCalls.isEmpty())
    }
}
