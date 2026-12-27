/* Copyright (C) 2026 Kingkor Roy Tirtho and Spotube Contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.spotube.spotube.modules

import androidx.compose.runtime.SideEffect
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.use
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.QueueCollectionEntry
import org.spotube.spotube.core.playback.CollectionPlaybackState
import org.spotube.spotube.core.ui.component.ErrorKind
import org.spotube.spotube.core.ui.component.TrackListItem
import org.spotube.spotube.core.ui.component.TrackOptionsState
import org.spotube.spotube.core.ui.component.TrackSortOption
import org.spotube.spotube.core.ui.component.buildTrackMenuItems
import org.spotube.spotube.core.ui.component.contrast
import org.spotube.spotube.core.ui.component.errorKind
import org.spotube.spotube.core.ui.component.filterAndSortTracks
import org.spotube.spotube.core.ui.component.previewTracks
import org.spotube.spotube.core.ui.component.readableTintStrength
import org.spotube.spotube.core.ui.component.releaseYear
import org.spotube.spotube.core.ui.component.trackListItems
import org.spotube.spotube.modules.artist.topTracksPlaybackState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class)
class CollectionLogicTest {
    private val tracks = previewTracks()

    @Test
    fun releaseYearIgnoresMissingOrUnknownDates() {
        assertEquals("2023", releaseYear("2023-05-01"))
        assertEquals("2023", releaseYear("2023"))
        for (date in listOf(null, "", "null", "0000-00-00", "May 2023", "23")) assertNull(releaseYear(date), "$date")
    }

    @Test
    fun discHeadersOnlyWhenThereIsMoreThanOneDisc() {
        assertTrue(trackListItems(tracks, groupByDisc = true).all { it is TrackListItem.Row })

        val twoDiscs = tracks.mapIndexed { i, track -> track.copy(discNumber = if (i < 2) 1 else 2) }
        val items = trackListItems(twoDiscs, groupByDisc = true)
        assertEquals(
            listOf("disc 1", "row 1", "row 2", "disc 2", "row 3"),
            items.map {
                when (it) {
                    is TrackListItem.Disc -> "disc ${it.number}"
                    is TrackListItem.Row -> "row ${it.position}"
                }
            },
        )
        assertTrue(trackListItems(twoDiscs, groupByDisc = false).all { it is TrackListItem.Row })
    }

    @Test
    fun filterMatchesTitleAlbumAndArtist() {
        fun titles(query: String) = filterAndSortTracks(tracks, query, TrackSortOption.None).map { it.title }
        assertEquals(listOf("Static Horizon"), titles(" static "))
        assertEquals(tracks.size, titles("night drive").size)
        assertEquals(listOf("Signal Bloom"), titles("echo drift"))
        assertEquals(
            listOf("Last Train Echo", "Signal Bloom", "Static Horizon"),
            filterAndSortTracks(tracks, "", TrackSortOption.Title).map { it.title },
        )
    }

    @Test
    fun tintNeverMakesTextUnreadable() {
        val looks = listOf(Color.Black to Color(0xFFA0A0A8), Color.White to Color(0xFF66666E))
        val covers = listOf(Color.Yellow, Color.White, Color.Black, Color.Red, Color.Blue, Color(0xFF7F7F7F))
        for ((background, text) in looks) {
            for (cover in covers) {
                val strength = readableTintStrength(cover, background, text, 0.6f)
                val behind = cover.copy(alpha = strength).compositeOver(background)
                assertTrue(contrast(text, behind) >= 4.5f, "$cover on $background at $strength")
            }
        }
    }

    @Test
    fun errorsAreToldApart() {
        assertEquals(ErrorKind.Offline, errorKind("500 Internal Server Error", isOnline = false))
        assertEquals(ErrorKind.Connection, errorKind("java.net.UnknownHostException: api", isOnline = true))
        assertEquals(ErrorKind.Other, errorKind("500 Internal Server Error", isOnline = true))
    }

    @Test
    fun topTracksCountAsPlayingOnlyWhenTheQueueIsThem() {
        val top = setOf("a", "b")

        fun state(
            queue: List<String?>,
            collection: QueueCollectionEntry? = null,
            player: PlayerState = PlayerState.PLAYING,
            loading: Boolean = false,
        ) = topTracksPlaybackState(top, queue, collection, player, loading)

        assertEquals(CollectionPlaybackState.Playing, state(listOf("b", "a")))
        assertEquals(CollectionPlaybackState.Paused, state(listOf("a", "b"), player = PlayerState.PAUSED))
        assertEquals(CollectionPlaybackState.Idle, state(listOf("a", "b", "c")))
        assertEquals(CollectionPlaybackState.Idle, state(listOf("a", "a")))
        assertEquals(CollectionPlaybackState.Idle, state(listOf("a", "b"), QueueCollectionEntry.Album("x")))
        assertEquals(CollectionPlaybackState.Loading, state(emptyList(), loading = true))
    }

    private fun menu(
        track: MetadataTrack,
        state: TrackOptionsState,
        isJamGuest: Boolean = false,
    ): List<List<String>> {
        var groups = emptyList<List<String>>()
        ImageComposeScene(100, 100, Density(1f)) {
            val items =
                buildTrackMenuItems(
                    track = track,
                    state = state,
                    onAction = {},
                    onAlbumClick = {},
                    isJamGuest = isJamGuest,
                    onArtistClick = {},
                )
            SideEffect {
                val result = mutableListOf<MutableList<String>>()
                for (item in items) {
                    if (result.isEmpty() || item.dividerBefore) result.add(mutableListOf())
                    result.last().add(item.label)
                }
                groups = result
            }
        }.use { it.render().close() }
        return groups
    }

    @Test
    fun trackMenuIsGroupedAndOmitsEntriesThatDoNothing() {
        // The preview track has no link, so there is nothing to share.
        val groups = menu(tracks.first(), TrackOptionsState())
        assertEquals(4, groups.size)
        assertEquals(listOf("Play next", "Add to queue", "Start radio"), groups[0])
        assertTrue(groups.flatten().none { it == "Share" })

        val linked = tracks.first().copy(externalUri = "https://example.com/t", album = null)
        val labels = menu(linked, TrackOptionsState()).flatten()
        assertTrue("Share" in labels)
        assertTrue("Go to album" !in labels)

        val guest = menu(linked, TrackOptionsState(), isJamGuest = true).flatten()
        assertTrue("Play next" !in guest && "Add to queue" !in guest)
    }
}
