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

package org.spotube.spotube.core.share.playlist

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PlaylistShareCodecTest {
    private fun track(index: Int) = SharedPlaylistTrack(
        title = "Track $index \u00e9\u00e7\u00e3o",
        artists = listOf("Artist $index", "Guest $index"),
        durationMs = 180_000L + index,
        isrc = "BRABC${index}0000")

    private fun playlist(count: Int = 3) = SharedPlaylist(
        name = "  Minha Playlist  ",
        description = "  feita com carinho ",
        author = " Ronaldo ",
        tracks = List(count) { track(it) })

    @Test
    fun roundTripsThroughALink() {
        val encoded = PlaylistShareCodec.encode(playlist())
        assertEquals(3, encoded.includedTracks)
        assertEquals(0, encoded.droppedTracks)
        assertTrue(encoded.link.startsWith(PLAYLIST_SHARE_LINK_PREFIX), encoded.link.take(60))

        val decoded = assertIs<PlaylistShareCodec.DecodeResult.Success>(
            PlaylistShareCodec.decode(encoded.link)).playlist
        assertEquals("Minha Playlist", decoded.name)
        assertEquals("feita com carinho", decoded.description)
        assertEquals("Ronaldo", decoded.author)
        assertEquals(3, decoded.tracks.size)
        assertEquals("Track 1 \u00e9\u00e7\u00e3o", decoded.tracks[1].title)
        assertEquals(listOf("Artist 1", "Guest 1"), decoded.tracks[1].artists)
        assertEquals(180_001L, decoded.tracks[1].durationMs)
        assertEquals("BRABC10000", decoded.tracks[1].isrc)
    }

    @Test
    fun acceptsFragmentAndBareCode() {
        val link = PlaylistShareCodec.encode(playlist(1)).link
        val code = link.substringAfter("#p=")
        val fragment = "#p=$code"
        listOf(code, fragment, link, "  $link  ").forEach { input ->
            assertIs<PlaylistShareCodec.DecodeResult.Success>(
                PlaylistShareCodec.decode(input), input.take(40))
        }
    }

    @Test
    fun toleratesLineBreaksFromMessengers() {
        val link = PlaylistShareCodec.encode(playlist(5)).link
        val wrapped = link.chunked(40).joinToString("\r\n")
        assertIs<PlaylistShareCodec.DecodeResult.Success>(PlaylistShareCodec.decode(wrapped))
    }

    @Test
    fun emptyInputIsRejectedAsEmpty() {
        assertEquals(
            PlaylistShareCodec.DecodeResult.Failure(PlaylistShareCodec.Reason.Empty),
            PlaylistShareCodec.decode("   \n "))
    }

    @Test
    fun randomTextIsNotAShareLink() {
        assertEquals(
            PlaylistShareCodec.DecodeResult.Failure(PlaylistShareCodec.Reason.NotShareLink),
            PlaylistShareCodec.decode("https://example.com/playlist"))
    }

    @Test
    fun truncatedPayloadIsCorrupted() {
        val link = PlaylistShareCodec.encode(playlist(10)).link
        val result = PlaylistShareCodec.decode(link.substring(0, link.length - 12))
        assertEquals(
            PlaylistShareCodec.DecodeResult.Failure(PlaylistShareCodec.Reason.Corrupted),
            result)
    }

    @Test
    fun oversizedInputIsRejectedBeforeDecoding() {
        val huge = "1" + "A".repeat(MAX_PLAYLIST_SHARE_LINK_LENGTH)
        assertEquals(
            PlaylistShareCodec.DecodeResult.Failure(PlaylistShareCodec.Reason.TooLong),
            PlaylistShareCodec.decode(huge))
    }

    @Test
    fun veryLargePlaylistsAreTrimmedToFitTheLinkCap() {
        val encoded = PlaylistShareCodec.encode(
            playlist(MAX_SHARED_PLAYLIST_TRACKS).copy(name = "Grande"))
        assertTrue(encoded.includedTracks <= MAX_SHARED_PLAYLIST_TRACKS)
        assertEquals(0, encoded.droppedTracks)
        assertTrue(
            encoded.link.length <= MAX_PLAYLIST_SHARE_LINK_LENGTH,
            "link has ${encoded.link.length} chars")

        val decoded = assertIs<PlaylistShareCodec.DecodeResult.Success>(
            PlaylistShareCodec.decode(encoded.link)).playlist
        assertEquals(encoded.includedTracks, decoded.tracks.size)
    }

    @Test
    fun longTitlesStillProduceALinkUnderTheCap() {
        val huge = SharedPlaylist(
            name = "n".repeat(10_000),
            description = "d".repeat(50_000),
            tracks = List(MAX_SHARED_PLAYLIST_TRACKS) {
                SharedPlaylistTrack(
                    title = "t".repeat(5_000),
                    artists = List(20) { "a$it".repeat(200) })
            })
        val encoded = PlaylistShareCodec.encode(huge)
        assertTrue(encoded.link.length <= MAX_PLAYLIST_SHARE_LINK_LENGTH)
        assertIs<PlaylistShareCodec.DecodeResult.Success>(PlaylistShareCodec.decode(encoded.link))
    }

    @Test
    fun encodingRejectsAnEmptyPlaylist() {
        val result = runCatching { PlaylistShareCodec.encode(SharedPlaylist(name = "vazia")) }
        assertTrue(result.isFailure)
    }

    @Test
    fun blankTracksAreDroppedAndFieldsAreCapped() {
        val encoded = PlaylistShareCodec.encode(
            SharedPlaylist(
                name = "x".repeat(500),
                tracks = listOf(
                    SharedPlaylistTrack(title = "   "),
                    SharedPlaylistTrack(title = "  Boa  ", artists = listOf(" ", "A")))
            ))
        val decoded = assertIs<PlaylistShareCodec.DecodeResult.Success>(
            PlaylistShareCodec.decode(encoded.link)).playlist
        assertEquals(1, decoded.tracks.size)
        assertEquals("Boa", decoded.tracks.single().title)
        assertEquals(listOf("A"), decoded.tracks.single().artists)
        assertTrue(decoded.name.length <= 120)
    }

    @Test
    fun isrcIsNormalized() {
        val encoded = PlaylistShareCodec.encode(
            SharedPlaylist(
                name = "isrc",
                tracks = listOf(SharedPlaylistTrack(title = "Song", isrc = " br-abc-12-34567 "))))
        val decoded = assertIs<PlaylistShareCodec.DecodeResult.Success>(
            PlaylistShareCodec.decode(encoded.link)).playlist
        assertEquals("BR-ABC-12-34567", decoded.tracks.single().isrc)
    }
}
