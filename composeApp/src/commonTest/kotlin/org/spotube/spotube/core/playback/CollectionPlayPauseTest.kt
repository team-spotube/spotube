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

/** The Play/Pause and Shuffle buttons of a playlist, album or Liked Songs page. */
class CollectionPlayPauseTest {
    private lateinit var player: FakeAudioPlayer
    private lateinit var queue: DeviceAudioPlayerQueue

    private val playlist = QueueCollectionEntry.Playlist("id-1")

    @BeforeTest
    fun setup() {
        startKoin { modules(module { factory { (tag: String?) -> Logger.withTag(tag ?: "test") } }) }
        player = FakeAudioPlayer()
        queue = DeviceAudioPlayerQueue(
            player,
            FakeSettingsProvider(),
            FakeAudioPlayerQueueRepository(),
            FakePluginProvider(),
            FakeBlacklistRepository())
    }

    @AfterTest
    fun teardown() {
        stopKoin()
    }

    private suspend fun load(collection: QueueCollectionEntry) = queue.load(
        entries = listOf(
            QueueEntry.StreamingTrack(
                track = MetadataTrack(
                    id = "track", title = "Track", durationMs = 1000, trackNumber = null, discNumber = null,
                    artists = emptyList(), album = null, thumbnails = null, explicit = null,
                    popularity = null, isrcCode = null, externalUri = null),
                url = "")),
        autoPlay = true,
        startPosition = 0,
        collectionEntry = collection)

    private suspend fun givenPlaylist(state: PlayerState) {
        load(playlist)
        player.setPlayerState(state)
        player.resetCallCounts()
    }

    /** What RemotePlaybackController does for a page's buttons when no remote device is connected. */
    private suspend fun pressPlayPause(collection: QueueCollectionEntry) {
        if (!pauseIfPlaying(queue, player, collection)) press(collection, shuffle = false)
    }

    private suspend fun press(collection: QueueCollectionEntry, shuffle: Boolean) =
        resumeOrStart(queue, player, collection, shuffle) { load(collection) }

    private fun assertCalls(pause: Int = 0, play: Int = 0, load: Int = 0) =
        assertEquals(
            listOf(pause, play, load),
            listOf(player.pauseCallCount, player.playCallCount, player.loadCallCount),
            "pause, play and load calls")

    @Test
    fun `playing collection is paused`() = runTest {
        givenPlaylist(PlayerState.PLAYING)
        pressPlayPause(playlist)
        assertCalls(pause = 1)
    }

    @Test
    fun `paused collection is resumed without reloading`() = runTest {
        givenPlaylist(PlayerState.PAUSED)
        pressPlayPause(playlist)
        assertCalls(play = 1)
    }

    @Test
    fun `different collection is started`() = runTest {
        // An album may share the playlist's id; it is still a different collection.
        for (other in listOf(QueueCollectionEntry.Playlist("id-2"), QueueCollectionEntry.Album("id-1"))) {
            givenPlaylist(PlayerState.PLAYING)
            pressPlayPause(other)
            assertCalls(load = 1)
            assertEquals(other, queue.currentCollectionEntryFlow.value)
        }
    }

    @Test
    fun `shuffle reloads the current collection whether playing or paused`() = runTest {
        for (state in listOf(PlayerState.PLAYING, PlayerState.PAUSED)) {
            givenPlaylist(state)
            press(playlist, shuffle = true)
            assertCalls(load = 1)
        }
    }

    @Test
    fun `playing a collection that already plays leaves it alone`() = runTest {
        // A Play request that isn't the page's toggle, such as the Liked Songs card.
        givenPlaylist(PlayerState.PLAYING)
        press(playlist, shuffle = false)
        assertCalls()
    }
}
