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

package org.spotube.spotube.modules.shell.desktop

import org.spotube.spotube.modules.shell.player_queue.QueueItemUi
import org.spotube.spotube.modules.shell.player_queue.queueRows
import kotlin.test.Test
import kotlin.test.assertEquals

class QueueRowsTest {
    private fun items(
        count: Int,
        current: Int?,
    ) = List(count) { i ->
        QueueItemUi("id$i", "Track $i", "Artist", "3:00", isCurrent = i == current, artwork = null, originalIndex = i)
    }

    private fun keys(
        count: Int,
        current: Int?,
        filtered: Boolean = false,
    ) = queueRows(items(count, current), filtered).map { it.key }

    @Test
    fun headingsSplitPlayedPlayingAndUpcoming() = assertEquals(listOf("section:Played", "id0", "id1", "section:NowPlaying", "id2", "section:NextUp", "id3"), keys(4, current = 2))

    @Test
    fun emptySectionsHaveNoHeading() {
        assertEquals(listOf("section:NowPlaying", "id0"), keys(1, current = 0))
        assertEquals(listOf("section:NowPlaying", "id0", "section:NextUp", "id1"), keys(2, current = 0))
        assertEquals(listOf("section:Played", "id0", "section:NowPlaying", "id1"), keys(2, current = 1))
    }

    @Test
    fun searchResultsAndIdleQueuesArePlainLists() {
        assertEquals(listOf("id0", "id1", "id2"), keys(3, current = 1, filtered = true))
        assertEquals(listOf("id0", "id1"), keys(2, current = null))
        assertEquals(emptyList(), keys(0, current = null))
    }
}
