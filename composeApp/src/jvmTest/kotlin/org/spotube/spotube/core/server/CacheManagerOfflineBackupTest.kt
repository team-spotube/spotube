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

package org.spotube.spotube.core.server

import kotlinx.coroutines.runBlocking
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.paths.Paths
import org.spotube.spotube.modules.settings.UserSettings
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class CacheManagerOfflineBackupTest {
    private fun track(id: String) =
        MetadataTrack(
            id = id,
            title = "Song $id",
            durationMs = 200_000,
            trackNumber = 1,
            discNumber = 1,
            artists = emptyList(),
            album = null,
            thumbnails = null,
            explicit = false,
            popularity = null,
            isrcCode = null,
            externalUri = null,
        )

    private fun manager(dir: String) =
        CacheManager(
            Paths(),
            FakeUserSettingsSource(UserSettings(cacheFolder = dir)),
        )

    @Test
    fun committedTrackMetadataIsPublishedAndReloadedFromDisk() {
        runBlocking {
            val dir = Files.createTempDirectory("spotube-cache-test").toString()
            val manager = manager(dir)
            Files.writeString(Path.of(dir, "song.audio"), "data")

            manager.commitCacheEntry("t1", "song.audio", 4L, "audio/mpeg", track = track("t1"))

            val stored = manager.entriesFlow.value.single()
            assertEquals("t1", stored.trackId)
            assertEquals("Song t1", stored.track?.title)
            assertTrue(manager.fileExists(stored))
            assertNotNull(manager.findCachedEntry("t1"))

            // A fresh manager (next app launch) restores the list from cache_index.json.
            val reloaded = manager(dir)
            assertEquals(listOf("t1"), reloaded.entriesFlow.value.map { it.trackId })
            assertEquals(
                "Song t1",
                reloaded.entriesFlow.value
                    .single()
                    .track
                    ?.title,
            )
        }
    }

    @Test
    fun clearAllCacheDeletesFilesAndEmptiesTheIndex() {
        runBlocking {
            val dir = Files.createTempDirectory("spotube-cache-test").toString()
            val manager = manager(dir)
            listOf("a" to "a.audio", "b" to "b.audio").forEach { (id, filename) ->
                Files.writeString(Path.of(dir, filename), "data")
                manager.commitCacheEntry(id, filename, 4L, "audio/mpeg", track = track(id))
            }
            assertEquals(2, manager.entriesFlow.value.size)

            manager.clearAllCache()

            assertTrue(manager.entriesFlow.value.isEmpty())
            assertTrue(manager.readCacheIndex().entries.isEmpty())
            assertFalse(Files.exists(Path.of(dir, "a.audio")))
            assertFalse(Files.exists(Path.of(dir, "b.audio")))
            assertFalse(manager.fileExists(CacheEntry(trackId = "a", filename = "a.audio", sizeBytes = 4L, createdAtMs = 0L)))
        }
    }

    @Test
    fun invalidatingOneEntryKeepsTheRestOfTheList() {
        runBlocking {
            val dir = Files.createTempDirectory("spotube-cache-test").toString()
            val manager = manager(dir)
            listOf("a" to "a.audio", "b" to "b.audio").forEach { (id, filename) ->
                Files.writeString(Path.of(dir, filename), "data")
                manager.commitCacheEntry(id, filename, 4L, "audio/mpeg", track = track(id))
            }

            manager.invalidateCacheEntry("a")

            assertEquals(listOf("b"), manager.entriesFlow.value.map { it.trackId })
            assertFalse(Files.exists(Path.of(dir, "a.audio")))
            assertTrue(Files.exists(Path.of(dir, "b.audio")))
        }
    }
}
