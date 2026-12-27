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

package org.spotube.spotube.modules.shell.nowplaying

import androidx.compose.ui.graphics.Color
import org.spotube.plugin_interfaces.plugin_apis.metadata.album.MetadataAlbum
import org.spotube.plugin_interfaces.plugin_apis.metadata.album.MetadataAlbumType
import org.spotube.plugin_interfaces.plugin_apis.metadata.artist.MetadataArtist
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.audioplayer.QueueCollectionEntry
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.playback.PlayerControls
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NowPlayingLogicTest {
    private val album =
        MetadataAlbum.Detailed("2024", listOf("Pop"), 12, "al", "Paper Lanterns", null, emptyList(), MetadataAlbumType.Album, emptyList(), null)

    private fun track(
        vararg artists: String,
        uri: String? = "https://example.org/t",
    ) = MetadataTrack(
        "t",
        "Title",
        1000,
        1,
        1,
        artists.map { MetadataArtist.Basic(it, "Artist $it", emptyList(), null) },
        album,
        null,
        false,
        null,
        null,
        uri,
    )

    private val local = QueueEntry.LocalTrack("Title", listOf("Someone"), 1000, " Paper Lanterns ", null, "file:///a")

    // Tint

    @Test
    fun tintKeepsEveryTextReadable() {
        val covers = listOf(Color.Red, Color.Yellow, Color.Blue, Color(0xFF3BC9B8), Color.White, Color.Black)
        // background, texts
        val themes =
            listOf(
                Color(0xFFE3ECF4) to listOf(Color(0xFF14263B), Color(0xFF4A5F75)),
                Color.White to listOf(Color(0xFF0A0A0A), Color(0xFF737373)),
                Color(0xFF08090B) to listOf(Color.White, Color(0xFFA1A1AA)),
            )
        for ((background, texts) in themes) {
            for (cover in covers) {
                for (strength in listOf(0.34f, 0.55f, 1f)) {
                    val tint = readableTint(cover, background, texts, strength, 4.5f)
                    val shown =
                        Color(
                            background.red + (tint.red - background.red) * strength,
                            background.green + (tint.green - background.green) * strength,
                            background.blue + (tint.blue - background.blue) * strength,
                        )
                    for (text in texts) assertTrue(contrastRatio(text, shown) >= 4.5f, "$cover on $background at $strength")
                }
            }
        }
    }

    @Test
    fun tintIsLeftAloneWhenItIsReadableAlready() {
        val cover = Color(0xFFFFE0D0)
        assertEquals(cover, readableTint(cover, Color.White, listOf(Color.Black), 0.5f, 4.5f))
    }

    // Swipe

    private fun exit(
        offset: Float,
        velocity: Float = 0f,
    ) = swipeExit(offset, velocity, width = 400, thresholdFraction = 0.25f, flickVelocity = 1000f)

    @Test
    fun swipeSkipsPastTheThreshold() {
        assertEquals(-1, exit(-100f))
        assertEquals(1, exit(100f))
        assertEquals(0, exit(99f))
        assertEquals(0, exit(0f))
    }

    @Test
    fun flickDecidesOverDistance() {
        assertEquals(-1, exit(-20f, velocity = -1500f))
        // Dragged far, then thrown back.
        assertEquals(0, exit(-300f, velocity = 1500f))
        assertEquals(0, swipeExit(-300f, -1500f, width = 0, thresholdFraction = 0.25f, flickVelocity = 1000f))
    }

    // Menu

    @Test
    fun onlineTrackOffersEverything() {
        val options = nowPlayingOptions(PlayerControls(hasTrack = true, track = track("a"), canControlQueue = true, canOpenAlbum = true))
        assertEquals(
            listOf(
                NowPlayingOption.AddToPlaylist,
                NowPlayingOption.Download,
                NowPlayingOption.StartRadio,
                NowPlayingOption.GoToAlbum,
                NowPlayingOption.GoToArtist("a", null),
                NowPlayingOption.Share,
                NowPlayingOption.AlternativeSource,
                NowPlayingOption.SleepTimer,
                NowPlayingOption.Equalizer,
                NowPlayingOption.Details,
            ),
            options,
        )
    }

    @Test
    fun onDeviceTrackOffersOnlyWhatWorks() {
        val controls = PlayerControls(hasTrack = true, track = null, canControlQueue = true, canOpenAlbum = true)
        assertEquals(listOf(NowPlayingOption.GoToAlbum, NowPlayingOption.SleepTimer, NowPlayingOption.Equalizer), nowPlayingOptions(controls))
        assertFalse(NowPlayingOption.GoToAlbum in nowPlayingOptions(controls.copy(canOpenAlbum = false)))
    }

    @Test
    fun severalArtistsAreNamed() {
        val options = nowPlayingOptions(PlayerControls(hasTrack = true, track = track("a", "", "b", "a", uri = null), canControlQueue = false))
        assertEquals(
            listOf(NowPlayingOption.GoToArtist("a", "Artist a"), NowPlayingOption.GoToArtist("b", "Artist b")),
            options.filterIsInstance<NowPlayingOption.GoToArtist>(),
        )
        assertFalse(NowPlayingOption.Share in options)
        // A jam guest can't replace the host's queue.
        assertFalse(NowPlayingOption.StartRadio in options)
    }

    // Playing from

    @Test
    fun albumIsNamedOnlyForItsOwnTracks() {
        assertEquals(
            PlayingFrom.Album("Paper Lanterns"),
            playingFrom(QueueCollectionEntry.Album("paper lanterns"), local, emptyMap()),
        )
        assertNull(playingFrom(QueueCollectionEntry.Album("another"), local, emptyMap()))
        assertNull(playingFrom(QueueCollectionEntry.Album("paper lanterns"), null, emptyMap()))
        assertNull(playingFrom(null, local, emptyMap()))
    }

    @Test
    fun playlistsAreNamedWhenKnown() {
        val names = mapOf("local:1" to "Road trip")
        assertEquals(PlayingFrom.Playlist("Road trip"), playingFrom(QueueCollectionEntry.Playlist("local:1"), local, names))
        assertEquals(PlayingFrom.Playlist(null), playingFrom(QueueCollectionEntry.Playlist("online"), local, names))
    }
}
