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

package org.spotube.spotube.modules.jam

import org.spotube.spotube.core.audioplayer.LoopState
import org.spotube.spotube.core.jam.JamMediaItem
import org.spotube.spotube.core.jam.JamParticipant
import org.spotube.spotube.core.audioplayer.QueueEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class JamQueueItemsTest {
    private fun item(id: String, by: String) = JamMediaItem(
        url = "", trackId = id, title = id, artist = "Artist", album = "", durationMs = 1000,
        coverUrl = "", protocol = "PROGRESSIVE", addedBy = by, entryId = "e-$id")

    private val people = listOf(JamParticipant("h", "Host", true), JamParticipant("g", "Dina", false))
    private val room = listOf(item("a", "g"), item("b", "h"), item("c", "gone"))

    private fun playing(id: String, by: String): QueueEntry = QueueEntry.LocalTrack(
        name = id, artists = emptyList(), duration = 1000, album = null, coverBytes = null,
        url = "/$id.mp3", addedBy = by)

    @Test
    fun `shows every song of the room, played or not`() {
        val items = jamQueueItems(room, current = null, participants = people, selfId = "g", canRemoveAny = false)
        assertEquals(listOf("a", "b", "c"), items.map { it.title })
        assertEquals(listOf(0, 1, 2), items.map { it.index })
    }

    @Test
    fun `credits who added each song`() {
        val items = jamQueueItems(room, current = null, participants = people, selfId = "g", canRemoveAny = false)
        assertEquals(listOf("Dina", "Host", ""), items.map { it.addedBy })
    }

    @Test
    fun `a guest can remove only their own songs`() {
        val items = jamQueueItems(room, current = null, participants = people, selfId = "g", canRemoveAny = false)
        assertEquals(listOf(true, false, false), items.map { it.canRemove })
    }

    @Test
    fun `the host can remove every song`() {
        val items = jamQueueItems(room, current = null, participants = people, selfId = "h", canRemoveAny = true)
        assertEquals(listOf(true, true, true), items.map { it.canRemove })
    }

    @Test
    fun `marks the song this device is playing`() {
        val sameAsB = QueueEntry.StreamingTrack(
            track = org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack(
                id = "b", title = "b", durationMs = 1000, trackNumber = null, discNumber = null,
                artists = emptyList(), album = null, thumbnails = null, explicit = null,
                popularity = null, isrcCode = null, externalUri = null),
            url = "", addedBy = "h")
        val items = jamQueueItems(room, current = sameAsB, participants = people, selfId = "g", canRemoveAny = false)
        assertEquals(listOf(false, true, false), items.map { it.isCurrent })
        // Something that isn't from the room marks nothing.
        val other = jamQueueItems(room, current = playing("b", ""), participants = people, selfId = "g", canRemoveAny = false)
        assertEquals(listOf(false, false, false), other.map { it.isCurrent })
    }

    @Test
    fun `loop and shuffle settings map to the three room modes`() {
        assertEquals(JamPlayMode.Shuffle, jamPlayMode(LoopState.ALL, shuffle = true))
        assertEquals(JamPlayMode.LoopOne, jamPlayMode(LoopState.ONE, shuffle = false))
        assertEquals(JamPlayMode.PlayAll, jamPlayMode(LoopState.ALL, shuffle = false))
        assertNull(jamPlayMode(LoopState.NONE, shuffle = false))
    }
}
