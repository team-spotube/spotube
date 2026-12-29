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

package org.spotube.spotube.modules.lyrics

import kotlinx.coroutines.test.runTest
import org.spotube.spotube.core.audioplayer.QueueEntry
import okio.FileSystem
import okio.Path.Companion.toPath
import org.spotube.plugin_interfaces.plugin_apis.lyrics.LyricsLine
import org.spotube.plugin_interfaces.plugin_apis.lyrics.LyricsResponse
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class OfflineLyricsStoreTest {
    private val dir = Files.createTempDirectory("offline-lyrics").toString().toPath()
    private val store = OfflineLyricsStore(dir / "lyrics")
    private val lyrics = LyricsResponse(syncedLyrics = listOf(LyricsLine(1000, "hello")), plainLyrics = null)
    private val entry =
        OfflineLyrics(
            trackId = "yt:a/b",
            title = "Song",
            artists = listOf("One", "Two"),
            durationMs = 200_000,
            location = "content://downloads/7",
            fileName = "One_ Two - Song.m4a",
            lyrics = lyrics,
        )

    @AfterTest
    fun cleanUp() = FileSystem.SYSTEM.deleteRecursively(dir)

    private suspend fun find(
        location: String = "content://audio/99",
        name: String = "Song",
        artists: List<String> = listOf("Two; One"),
        durationMs: Long = 201_000,
    ) = store.findForLocalFile(location, name, artists, durationMs)

    @Test
    fun findsNothingBeforeAnythingIsSaved() =
        runTest {
            assertNull(find())
            assertNull(store.findByTrackId("yt:a/b"))
        }

    @Test
    fun findsByTrackIdAndBySavedLocation() =
        runTest {
            store.save(entry)
            assertEquals(lyrics, store.findByTrackId("yt:a/b"))
            assertEquals(lyrics, find(entry.location, "renamed", emptyList(), 0))
        }

    @Test
    fun findsAnotherAddressByTagsOrFileName() =
        runTest {
            store.save(entry)
            assertEquals(lyrics, find())
            assertEquals(lyrics, find(name = "One_ Two - Song", artists = emptyList()))
        }

    @Test
    fun matchesTheLengthOfTheSavedAudio() =
        runTest {
            store.save(entry.copy(fileDurationMs = 230_000))
            assertEquals(lyrics, find(durationMs = 231_000))
            assertNull(find(durationMs = 260_000))
        }

    @Test
    fun givesTheWidgetTheSavedLinesOfALocalFile() =
        runTest {
            store.save(entry)
            val local = QueueEntry.LocalTrack("Song", listOf("One", "Two"), 200_000, null, url = "content://audio/1")
            assertEquals(lyrics.syncedLyrics, syncedLinesFor(local, store) { error("a local file is not looked up") })
        }

    @Test
    fun refusesAnotherVersionOrArtist() =
        runTest {
            store.save(entry)
            assertNull(find(durationMs = 260_000))
            assertNull(find(durationMs = 0))
            assertNull(find(artists = listOf("Someone else")))
        }
}
