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

package org.spotube.spotube.modules.library.playlist.transfer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlaylistTransferFormatsTest {
    private val samplePlaylist = TransferPlaylist(
        title = "Road Trip, Vol. 1",
        description = "Late night drives",
        tracks = listOf(
            TransferTrack(
                title = "Blinding Lights",
                artists = listOf("The Weeknd"),
                album = "After Hours",
                durationMs = 200_000L,
                isrc = "USUG11904206",
                uri = "https://open.spotify.com/track/0VjIjW4GlUZAMYd2vXMi3b",
                path = "/music/The Weeknd/Blinding Lights.flac"
            ),
            TransferTrack(
                title = "Hello, \"World\"",
                artists = listOf("Artist A", "Artist B"),
                album = "Quotes & Commas",
                durationMs = 185_000L,
                path = "/music/hello.mp3"
            )
        )
    )

    @Test
    fun m3u8RoundTripPreservesPlaylistAndTracks() {
        val encoded = PlaylistTransferCodec.encode(samplePlaylist, PlaylistTransferFormat.M3U8)
        assertTrue(encoded.startsWith("#EXTM3U"))
        assertTrue(encoded.contains("#PLAYLIST:Road Trip, Vol. 1"))

        val (format, decoded) = PlaylistTransferCodec.decode(encoded, "road_trip.m3u8")
        assertEquals(PlaylistTransferFormat.M3U8, format)
        assertEquals("Road Trip, Vol. 1", decoded.title)
        assertEquals(2, decoded.tracks.size)
        assertEquals("Blinding Lights", decoded.tracks[0].title)
        assertEquals(listOf("The Weeknd"), decoded.tracks[0].artists)
        assertEquals(200_000L, decoded.tracks[0].durationMs)
        assertEquals("/music/The Weeknd/Blinding Lights.flac", decoded.tracks[0].path)
    }

    @Test
    fun jspfRoundTripPreservesMetadataAndIsrc() {
        val encoded = PlaylistTransferCodec.encode(samplePlaylist, PlaylistTransferFormat.JSPF)
        val (format, decoded) = PlaylistTransferCodec.decode(encoded, "road_trip.jspf")
        assertEquals(PlaylistTransferFormat.JSPF, format)
        assertEquals("Road Trip, Vol. 1", decoded.title)
        assertEquals("Late night drives", decoded.description)
        assertEquals(2, decoded.tracks.size)
        assertEquals("USUG11904206", decoded.tracks[0].isrc)
        assertEquals("After Hours", decoded.tracks[0].album)
        assertEquals("https://open.spotify.com/track/0VjIjW4GlUZAMYd2vXMi3b", decoded.tracks[0].uri)
        assertEquals("/music/The Weeknd/Blinding Lights.flac", decoded.tracks[0].path)
    }

    @Test
    fun csvRoundTripHandlesCommasAndQuotes() {
        val encoded = PlaylistTransferCodec.encode(samplePlaylist, PlaylistTransferFormat.CSV)
        val (format, decoded) = PlaylistTransferCodec.decode(encoded, "road_trip.csv")
        assertEquals(PlaylistTransferFormat.CSV, format)
        assertEquals(2, decoded.tracks.size)
        assertEquals("Blinding Lights", decoded.tracks[0].title)
        assertEquals("USUG11904206", decoded.tracks[0].isrc)
        assertEquals("Hello, \"World\"", decoded.tracks[1].title)
        assertEquals(listOf("Artist A", "Artist B"), decoded.tracks[1].artists)
    }

    @Test
    fun decodesExportifyCsvWithBomAndCrLf() {
        val exportify = "\uFEFFTrack URI,Track Name,Artist Name(s),Album Name,Track Duration (ms),ISRC\r\n" +
            "spotify:track:123,Starboy,\"The Weeknd, Daft Punk\",Starboy,230453,USUG11600976\r\n"
        val (format, decoded) = PlaylistTransferCodec.decode(exportify, "Liked Songs.csv")
        assertEquals(PlaylistTransferFormat.CSV, format)
        assertEquals("Liked Songs", decoded.title)
        assertEquals(1, decoded.tracks.size)
        assertEquals("Starboy", decoded.tracks[0].title)
        assertEquals(listOf("The Weeknd", "Daft Punk"), decoded.tracks[0].artists)
        assertEquals("USUG11600976", decoded.tracks[0].isrc)
        assertEquals("spotify:track:123", decoded.tracks[0].uri)
    }

    @Test
    fun decodesUppercaseUrnIsrcInJspf() {
        val jspf = """
            {"playlist":{"title":"Upper","track":[{"title":"Song","creator":"Artist","identifier":["URN:ISRC:GBAYE0601498"]}]}}
        """.trimIndent()
        val (_, decoded) = PlaylistTransferCodec.decode(jspf, "upper.jspf")
        assertEquals("GBAYE0601498", decoded.tracks.single().isrc)
    }
}
