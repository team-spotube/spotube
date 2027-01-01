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

package org.spotube.spotube.modules.lyrics

import org.spotube.plugin_interfaces.plugin_apis.lyrics.LyricsLine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LyricLineTest {
    private val lines = listOf(
        LyricsLine(time = 1_000, text = "first"),
        LyricsLine(time = 5_000, text = "  second  "),
        LyricsLine(time = 9_000, text = ""))

    @Test
    fun `no line before the first timestamp`() = assertNull(lines.textAt(999))

    @Test
    fun `picks the latest line that has started and trims it`() {
        assertEquals("first", lines.textAt(1_000))
        assertEquals("second", lines.textAt(8_999))
    }

    @Test
    fun `a blank line shows nothing`() = assertNull(lines.textAt(12_000))

    @Test
    fun `no lyrics shows nothing`() = assertNull(emptyList<LyricsLine>().textAt(5_000))

    private val song = (0..9).map { LyricsLine(time = it * 1_000L, text = "l$it") }

    @Test
    fun `window has lines before and after with the current one marked`() {
        val rows = song.windowAt(5_500, before = 2, after = 3)
        assertEquals(listOf("l3", "l4", "l5", "l6", "l7", "l8"), rows.map { it.text })
        assertEquals(listOf("l5"), rows.filter { it.current }.map { it.text })
    }

    @Test
    fun `window starts at the first line and has no current line before it begins`() {
        val rows = lines.windowAt(0, before = 2, after = 1)
        assertEquals(listOf("first", "second"), rows.map { it.text })
        assertEquals(0, rows.count { it.current })
    }

    @Test
    fun `window stops at the last line and names a blank line as a gap`() {
        val rows = lines.windowAt(12_000, before = 2)
        assertEquals(listOf("first", "second", LYRIC_GAP_TEXT), rows.map { it.text })
        assertEquals(LYRIC_GAP_TEXT, rows.single { it.current }.text)
    }

    @Test
    fun `default window keeps one line before so the upcoming lines are in view`() {
        val rows = song.windowAt(5_500)
        assertEquals("l4", rows.first().text)
        assertEquals("l5", rows[1].text)
        assertEquals(9, song.windowAt(0).size)
    }

    @Test
    fun `window of no lyrics is empty`() = assertEquals(emptyList(), emptyList<LyricsLine>().windowAt(1_000))
}
