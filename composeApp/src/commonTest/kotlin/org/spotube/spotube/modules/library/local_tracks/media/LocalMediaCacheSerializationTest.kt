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

package org.spotube.spotube.modules.library.local_tracks.media

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LocalMediaCacheSerializationTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun coverBytesEncodesAsCompactBase64InsteadOfJsonNumberArray() {
        val cover = ByteArray(256) { it.toByte() }
        val track = LocalMediaTrack(
            path = "/music/song.mp3",
            name = "Song",
            artists = listOf("Artist"),
            durationMs = 180_000L,
            coverBytes = cover
        )

        val encoded = json.encodeToString(track)
        assertFalse(encoded.contains("[0,1,2"), "coverBytes must serialize as Base64, not a JSON int array (#3260)")
        val decoded = json.decodeFromString<LocalMediaTrack>(encoded)
        assertContentEquals(cover, decoded.coverBytes)
    }

    @Test
    fun coverBytesStillDecodesLegacyJsonNumberArrays() {
        val legacyJson = """
            {
              "path": "/music/legacy.mp3",
              "name": "Legacy",
              "artists": ["Artist"],
              "durationMs": 120000,
              "coverBytes": [1, 2, -1, 127]
            }
        """.trimIndent()

        val decoded = json.decodeFromString<LocalMediaTrack>(legacyJson)
        assertContentEquals(byteArrayOf(1, 2, -1, 127), decoded.coverBytes)
    }

    @Test
    fun normalizeCoverPreservesJpegAndPngHeaders() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00)
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D)
        assertContentEquals(jpeg, normalizeCoverForAudioTag(jpeg))
        assertContentEquals(png, normalizeCoverForAudioTag(png))
        assertNull(normalizeCoverForAudioTag(null))
        assertNull(normalizeCoverForAudioTag(byteArrayOf(1, 2)))
    }

    @Test
    fun boundPersistedCoversCapsTotalPersistedCoverBytes() {
        val cover = ByteArray(1024) { 7 }
        val tracks = List(5) { idx ->
            LocalMediaTrack(
                path = "/music/$idx.mp3",
                name = "Track $idx",
                artists = emptyList(),
                durationMs = 1000L,
                coverBytes = cover
            )
        }
        val cache = LocalMediaCache(
            folders = listOf(LocalMediaFolder("/music", "music", tracks)),
            indexedAtEpochMs = 42L
        )

        // Allow only 2 covers (2048 bytes) to be persisted.
        val trimmed = boundCacheCovers(cache, maxCoverBytes = 2048L)
        val keptCovers = trimmed.folders.single().tracks.count { it.coverBytes != null }
        assertEquals(2, keptCovers)
        assertEquals(5, trimmed.folders.single().tracks.size)
        assertNotNull(trimmed.folders.single().tracks[0].coverBytes)
        assertNotNull(trimmed.folders.single().tracks[1].coverBytes)
        assertTrue(trimmed.folders.single().tracks.drop(2).all { it.coverBytes == null })
    }
}
