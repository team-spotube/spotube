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

package org.spotube.spotube.core.audioplayer.crossfade

import org.spotube.spotube.core.audioplayer.LoopState
import org.spotube.spotube.core.audioplayer.QueueEntry
import kotlin.test.Test
import kotlin.test.assertEquals

class QueueNeighboursTest {
    private fun entry(name: String) = QueueEntry.LocalTrack(name, listOf("Artist"), 1_000, "Album", null, "file:///$name")

    private val a = entry("a")
    private val b = entry("b")
    private val c = entry("c")
    private val queue = listOf(a, b, c)

    @Test
    fun theTracksAroundTheCurrentOne() = assertEquals(QueueNeighbours(a, c), queueNeighbours(queue, b, LoopState.NONE))

    @Test
    fun theQueueEndsUnlessItLoops() {
        assertEquals(QueueNeighbours(null, b), queueNeighbours(queue, a, LoopState.NONE))
        assertEquals(QueueNeighbours(b, null), queueNeighbours(queue, c, LoopState.NONE))
        assertEquals(QueueNeighbours(b, a), queueNeighbours(queue, c, LoopState.ALL))
        assertEquals(QueueNeighbours(), queueNeighbours(listOf(a), a, LoopState.ALL))
    }

    @Test
    fun aTrackQueuedTwiceKeepsItsPlace() {
        // Both copies are the same object in the real queue.
        val twice = listOf(a, c, a, b)
        assertEquals(QueueNeighbours(c, b), queueNeighbours(twice, a, LoopState.NONE, currentIndex = 2))
        assertEquals(QueueNeighbours(null, c), queueNeighbours(twice, a, LoopState.NONE, currentIndex = 0))
    }

    @Test
    fun anIndexAheadOfTheQueueIsIgnored() {
        assertEquals(QueueNeighbours(a, c), queueNeighbours(queue, b, LoopState.NONE, currentIndex = 2))
        assertEquals(QueueNeighbours(a, c), queueNeighbours(queue, b, LoopState.NONE, currentIndex = 9))
    }

    @Test
    fun nothingWithoutACurrentTrack() {
        assertEquals(QueueNeighbours(), queueNeighbours(queue, null, LoopState.ALL))
        assertEquals(QueueNeighbours(), queueNeighbours(emptyList(), a, LoopState.ALL))
    }
}
