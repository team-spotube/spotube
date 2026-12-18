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

/** The text of the line being sung at [positionMs]: null before the first line, or when that line is blank. */
fun List<LyricsLine>.textAt(positionMs: Long): String? =
    lastOrNull { it.time <= positionMs }?.text?.trim()?.takeIf { it.isNotEmpty() }

/** One row of the scrolling lyrics a car screen shows; [current] is the line being sung. */
data class LyricRow(val timeMs: Long, val text: String, val current: Boolean)

/** Shown for an instrumental gap, which synced lyrics mark with a blank line. */
const val LYRIC_GAP_TEXT = "♪"

/**
 * The lines around [positionMs]: [before] earlier ones, the line being sung and [after] later ones, like
 * Spotify's lyrics view. Car screens can't scroll to the current line, so the list is rebuilt on every
 * line change and the current line always sits at the second row, so the lines about to be sung are in view. Before the first line nothing is
 * current and the list starts at the first line.
 */
fun List<LyricsLine>.windowAt(positionMs: Long, before: Int = 1, after: Int = 8): List<LyricRow> {
    if (isEmpty()) return emptyList()
    val index = indexOfLast { it.time <= positionMs }
    val from = (index - before).coerceAtLeast(0)
    val to = (maxOf(index, 0) + after).coerceAtMost(lastIndex)
    return (from..to).map { i ->
        val line = this[i]
        LyricRow(line.time, line.text.trim().ifEmpty { LYRIC_GAP_TEXT }, current = i == index)
    }
}
