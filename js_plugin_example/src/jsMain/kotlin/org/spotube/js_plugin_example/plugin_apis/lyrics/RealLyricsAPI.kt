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

package org.spotube.js_plugin_example.plugin_apis.lyrics

import org.spotube.plugin_interfaces.plugin_apis.lyrics.LyricsAPI
import org.spotube.plugin_interfaces.plugin_apis.lyrics.LyricsLine
import org.spotube.plugin_interfaces.plugin_apis.lyrics.LyricsResponse
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack

class RealLyricsAPI : LyricsAPI {
    override suspend fun getLyrics(track: MetadataTrack): LyricsResponse {
        val plainLyrics = """
            Dummy lyrics for track ${track.id}

            Verse 1:
            This is a placeholder line
            Singing through the test design

            Chorus:
            La la la, plugin sample song
            Everything compiles all along
        """.trimIndent()

        val syncedLyrics = listOf(
            LyricsLine(time = 0L, text = "[${track.id}] Intro"),
            LyricsLine(time = 10_000L, text = "This is a synced dummy lyric line"),
            LyricsLine(time = 20_000L, text = "Another line appears right on time"),
            LyricsLine(time = 30_000L, text = "Chorus: La la la, plugin sample song"),
            LyricsLine(time = 40_000L, text = "Outro: End of demo lyrics")
        )

        return LyricsResponse(
            syncedLyrics = syncedLyrics,
            plainLyrics = plainLyrics
        )
    }
}