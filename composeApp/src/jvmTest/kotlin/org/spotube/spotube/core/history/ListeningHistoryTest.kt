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

package org.spotube.spotube.core.history

import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toOkioPath
import org.spotube.plugin_interfaces.plugin_apis.metadata.album.MetadataAlbum
import org.spotube.plugin_interfaces.plugin_apis.metadata.album.MetadataAlbumType
import org.spotube.plugin_interfaces.plugin_apis.metadata.artist.MetadataArtist
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.Thumbnail
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.FakeAudioPlayer
import org.spotube.spotube.core.audioplayer.FakePluginProvider
import org.spotube.spotube.core.audioplayer.FakePluginService
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.QueueCollectionEntry
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.db.DatabaseKeys
import org.spotube.spotube.modules.library.local.LocalMediaAlbum
import org.spotube.spotube.modules.library.local.LocalPlaylist
import org.spotube.spotube.modules.settings.UserSettings
import org.spotube.spotube.modules.settings.UserSettingsSource
import java.io.File
import java.lang.reflect.Proxy
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalCoroutinesApi::class)
class ListeningHistoryTest {
    private val dir: File = createTempDirectory("history").toFile()

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun TestScope.store(name: String = "history"): DataStore<Preferences> =
        PreferenceDataStoreFactory.createWithPath(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
            scope = backgroundScope,
            produceFile = { File(dir, "$name.preferences_pb").toOkioPath() },
        )

    private fun TestScope.repository(store: DataStore<Preferences> = store()) = ListeningHistoryRepository(store, backgroundScope)

    private suspend fun ListeningHistoryRepository.current() = history.filterNotNull().first()

    @Test
    fun aPlaySurvivesAWriteAndRead() =
        runTest {
            val store = store()
            val repository = repository(store)
            val collection =
                PlayedCollection(QueueCollectionEntry.Album("al1"), "Discovery", "Daft Punk", "https://img/1", pluginId = "p", playedAtEpochMs = 5)
            repository.record(PlayedTrack(streaming("a"), "p", 5), collection)
            repository.record(PlayedTrack(local("/m/song.mp3"), null, 6), null)

            val read = ListeningHistoryRepository(store, backgroundScope).current()
            assertEquals(listOf("/m/song.mp3", "p:a"), read.tracks.map { it.key })
            assertEquals(listOf(collection), read.collections)
            assertEquals("Track a", (read.tracks[1].entry as QueueEntry.StreamingTrack).track.title)
        }

    @Test
    fun playingAgainMovesToTheFrontInsteadOfRepeating() {
        val a = PlayedCollection(QueueCollectionEntry.Playlist("a"), "A", playedAtEpochMs = 1)
        val b = PlayedCollection(QueueCollectionEntry.Playlist("b"), "B", playedAtEpochMs = 2)
        val history =
            ListeningHistory()
                .withPlay(PlayedTrack(streaming("1")), a)
                .withPlay(PlayedTrack(streaming("2")), b)
                .withPlay(PlayedTrack(streaming("1")), a.copy(title = "A renamed", playedAtEpochMs = 3))
        assertEquals(listOf("A renamed", "B"), history.collections.map { it.title })
        assertEquals(listOf(":1", ":2"), history.tracks.map { it.key })
    }

    @Test
    fun theSameIdFromAnotherSourceIsAnotherCollection() {
        val online = PlayedCollection(QueueCollectionEntry.Album("x"), "Online", pluginId = "p")
        val history =
            ListeningHistory()
                .withPlay(PlayedTrack(streaming("1")), online)
                .withPlay(PlayedTrack(streaming("1")), online.copy(pluginId = "q"))
                .withPlay(PlayedTrack(streaming("1")), online.copy(pluginId = null, isLocal = true))
        assertEquals(3, history.collections.size)
    }

    @Test
    fun historyIsCapped() {
        var history = ListeningHistory()
        repeat(300) { i ->
            history =
                history.withPlay(PlayedTrack(streaming("t$i")), PlayedCollection(QueueCollectionEntry.Playlist("c$i"), "C$i"))
        }
        assertEquals(ListeningHistory.MAX_TRACKS, history.tracks.size)
        assertEquals(ListeningHistory.MAX_COLLECTIONS, history.collections.size)
        assertEquals("C299", history.collections.first().title)
    }

    @Test
    fun aCorruptFileIsAnEmptyHistoryThatCanBeWrittenAgain() =
        runTest {
            File(dir, "history.preferences_pb").writeBytes(ByteArray(64) { 0x7F })
            val repository = repository()
            assertTrue(repository.current().isEmpty)
            repository.record(PlayedTrack(streaming("a")), null)
            assertEquals(
                1,
                repository.history
                    .first { it?.isEmpty == false }
                    ?.tracks
                    ?.size,
            )
        }

    @Test
    fun anUnreadableDocumentIsAnEmptyHistory() =
        runTest {
            val store = store()
            store.edit { it[DatabaseKeys.LISTENING_HISTORY_KEY] = """{"tracks":[{"nope":1}]}""" }
            assertTrue(repository(store).current().isEmpty)
        }

    @Test
    fun clearForgetsEverything() =
        runTest {
            val repository = repository()
            repository.record(PlayedTrack(streaming("a")), PlayedCollection(QueueCollectionEntry.SavedTracks, ""))
            repository.history.first { it?.isEmpty == false }
            repository.clear()
            assertTrue(repository.history.first { it?.isEmpty == true }!!.isEmpty)
        }

    @Test
    fun coversAndPlaybackLinksAreNotKept() {
        val local = local("/m/a.mp3").copy(coverBytes = byteArrayOf(1), addedBy = "me").forHistory() as QueueEntry.LocalTrack
        assertNull(local.coverBytes)
        assertEquals("", local.addedBy)
        assertEquals("", streaming("a").copy(url = "http://127.0.0.1:1/stream/a").forHistory().url)
    }

    @Test
    fun aTrackCountsAfterThirtySecondsOfListening() =
        recorderTest {
            start(streaming("a"), QueueCollectionEntry.Playlist("p1"))
            playSeconds(29)
            assertTrue(recorded().isEmpty)
            playSeconds(2)
            val history = recorded { !it.isEmpty }
            assertEquals("fake-plugin:a", history.tracks.single().key)
            assertEquals("Described p1", history.collections.single().title)
            assertEquals("fake-plugin", history.collections.single().pluginId)
        }

    @Test
    fun halfOfAShortTrackIsEnough() =
        recorderTest {
            start(streaming("a", durationMs = 20_000), null)
            playSeconds(11)
            assertEquals(1, recorded { !it.isEmpty }.tracks.size)
        }

    @Test
    fun pausesAndSeeksAreNotListening() =
        recorderTest {
            start(streaming("a"), null)
            playSeconds(10)
            seekTo(150)
            playSeconds(10)
            player.setPlayerState(PlayerState.PAUSED)
            playSeconds(30)
            assertTrue(recorded().isEmpty)
        }

    @Test
    fun aTrackIsRecordedOncePerPlay() =
        recorderTest {
            start(streaming("a"), QueueCollectionEntry.Playlist("p1"))
            playSeconds(100)
            recorded { !it.isEmpty }
            assertEquals(1, describedAt)
        }

    @Test
    fun onDeviceTracksCountAndCarryNoPlugin() =
        recorderTest {
            start(local("/m/a.mp3"), QueueCollectionEntry.Album("discovery"))
            playSeconds(31)
            val history = recorded { !it.isEmpty }
            assertNull(history.tracks.single().pluginId)
            assertTrue(history.collections.single().isLocal)
            assertNull(history.collections.single().pluginId)
        }

    @Test
    fun aCollectionThatCannotBeDescribedStillLeavesTheTrack() =
        recorderTest(describe = false) {
            start(streaming("a"), QueueCollectionEntry.Playlist("p1"))
            playSeconds(31)
            val history = recorded { !it.isEmpty }
            assertEquals(1, history.tracks.size)
            assertTrue(history.collections.isEmpty())
        }

    @Test
    fun nothingIsRecordedWhilePaused() =
        recorderTest {
            settings.value = UserSettings(listeningHistoryEnabled = false)
            start(streaming("a"), null)
            playSeconds(60)
            assertTrue(recorded().isEmpty)
            settings.value = UserSettings()
            start(streaming("b"), null)
            playSeconds(31)
            assertEquals("fake-plugin:b", recorded { !it.isEmpty }.tracks.single().key)
        }

    @Test
    fun thresholdFollowsTheTrackLength() {
        assertEquals(30_000, ListeningHistoryRecorder.thresholdMs(200_000))
        assertEquals(10_000, ListeningHistoryRecorder.thresholdMs(20_000))
        assertEquals(30_000, ListeningHistoryRecorder.thresholdMs(0))
        assertFalse(ListeningHistoryRecorder.thresholdMs(61_000) > 30_000)
    }

    private inner class Harness(
        private val repository: ListeningHistoryRepository,
    ) {
        val player = FakeAudioPlayer()
        val entry = MutableStateFlow<QueueEntry?>(null)
        val collection = MutableStateFlow<QueueCollectionEntry?>(null)
        val settings = MutableStateFlow(UserSettings())
        var describedAt = 0
        private var positionMs = 0L

        fun start(
            track: QueueEntry,
            from: QueueCollectionEntry?,
        ) {
            positionMs = 0
            player.setPosition(0.milliseconds)
            collection.value = from
            entry.value = track
            player.setPlayerState(PlayerState.PLAYING)
        }

        fun playSeconds(seconds: Int) =
            repeat(seconds) {
                positionMs += 1_000
                player.setPosition(positionMs.milliseconds)
            }

        fun seekTo(second: Int) {
            positionMs = second * 1_000L
            player.setPosition(positionMs.milliseconds)
        }

        suspend fun recorded(until: (ListeningHistory) -> Boolean = { true }): ListeningHistory = repository.history.filterNotNull().first(until)
    }

    private fun recorderTest(
        describe: Boolean = true,
        block: suspend Harness.() -> Unit,
    ) = runTest {
        val repository = repository()
        val harness = Harness(repository)
        ListeningHistoryRecorder(
            player = harness.player,
            queue = queueOf(harness.entry, harness.collection),
            history = repository,
            describer = { collection, playing ->
                harness.describedAt++
                if (describe) {
                    PlayedCollection(collection, "Described ${collection.id}", isLocal = playing is QueueEntry.LocalTrack)
                } else {
                    null
                }
            },
            settings =
                object : UserSettingsSource {
                    override val userSettings: StateFlow<UserSettings> = harness.settings
                },
            plugins = FakePluginProvider(FakePluginService()),
            nowEpochMs = { 1_000 },
            scope =
                kotlinx.coroutines.CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
        )
        harness.block()
    }

    /** Only the two flows the recorder reads; anything else is a mistake. */
    private fun queueOf(
        entry: StateFlow<QueueEntry?>,
        collection: StateFlow<QueueCollectionEntry?>,
    ): AudioPlayerQueue =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(AudioPlayerQueue::class.java)) { _, method, _ ->
            when (method.name) {
                "getCurrentQueueEntryFlow" -> entry
                "getCurrentCollectionEntryFlow" -> collection
                else -> error("${method.name} is not used")
            }
        } as AudioPlayerQueue

    private fun local(path: String) = QueueEntry.LocalTrack("Song", listOf("Someone"), 200_000, "Discovery", url = path)

    private fun streaming(
        id: String,
        durationMs: Long = 200_000,
    ) = QueueEntry.StreamingTrack(
        MetadataTrack(
            id = id,
            title = "Track $id",
            durationMs = durationMs,
            trackNumber = 1,
            discNumber = 1,
            artists = listOf(MetadataArtist.Basic("ar", "Artist", emptyList(), null)),
            album =
                MetadataAlbum.Detailed(
                    null,
                    listOf("pop"),
                    10,
                    "al",
                    "Album",
                    "About",
                    listOf(Thumbnail("https://img/$id", 300, 300)),
                    MetadataAlbumType.Album,
                    emptyList(),
                    null,
                ),
            thumbnails = null,
            explicit = null,
            popularity = null,
            isrcCode = null,
            externalUri = null,
        ),
        url = "",
    )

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
}
