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

package org.spotube.plugin_interfaces.plugin_apis.lyrics

/**
 * Parser for LRC lyrics, shared by the app and by plugins.
 *
 * Understands:
 * - plain line timestamps: `[mm:ss]`, `[mm:ss.xx]`, `[mm:ss.xxx]`, several per line
 *   (`[00:10.00][01:20.00]chorus`);
 * - the `[offset:±ms]` tag (a positive offset shows lyrics earlier);
 * - enhanced (A2) word timing: `[00:12.00]<00:12.00>Never <00:12.40>gonna <00:12.90>give<00:13.50>`.
 *   Text between two word stamps is one syllable; when it touches the next one without
 *   whitespace (`<..>beau<..>ti<..>ful`) the pieces are marked [LyricsSyllable.isPartOfWord];
 * - duet voice prefixes `v1:` / `v2:` (`v2:` is [LyricsLine.oppositeAligned]).
 *
 * Other ID tags (`[ar:...]`, `[ti:...]`, ...) and lines without a timestamp are ignored.
 * Each line's [LyricsLine.endTime] is the next line's start (the last line ends at its last
 * word, or stays null).
 */
object LrcParser {
    private val lineStamp = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?\]""")
    private val wordStamp = Regex("""<(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?>""")
    private val offsetTag = Regex("""^\[offset:\s*([+-]?\d+)\s*\]""", RegexOption.IGNORE_CASE)
    private val voicePrefix = Regex("""^\s*(v\d{1,2})\s*:\s*""", RegexOption.IGNORE_CASE)

    /** Parses [lrc]; returns an empty list when it has no timed line. */
    fun parse(lrc: String): List<LyricsLine> {
        var offset = 0L
        val raw = mutableListOf<LyricsLine>()

        for (rawLine in lrc.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val offsetMatch = offsetTag.find(line)
            if (offsetMatch != null) {
                offset = offsetMatch.groupValues[1].toLongOrNull() ?: 0L
                continue
            }

            // Leading run of line stamps.
            val times = mutableListOf<Long>()
            var rest = line
            while (true) {
                val match = lineStamp.matchAt(rest, 0) ?: break
                times += stampMillis(match)
                rest = rest.substring(match.range.last + 1)
            }
            if (times.isEmpty()) continue

            var opposite = false
            voicePrefix.find(rest)?.takeIf { it.range.first == 0 }?.let { match ->
                opposite = match.groupValues[1].equals("v2", ignoreCase = true)
                rest = rest.substring(match.range.last + 1)
            }

            for (time in times) {
                raw += parseBody(time, rest, opposite)
            }
        }

        val sorted = raw
            .map { it.shifted(-offset) }
            .sortedBy { it.time }

        return sorted.mapIndexed { index, line ->
            val nextStart = sorted.getOrNull(index + 1)?.time
            val lastWordEnd = line.syllables?.lastOrNull()?.endTime
            line.copy(endTime = nextStart?.let { maxOf(it, line.time) } ?: lastWordEnd)
        }
    }

    private fun parseBody(time: Long, body: String, opposite: Boolean): LyricsLine {
        val stamps = wordStamp.findAll(body).toList()
        if (stamps.isEmpty()) {
            return LyricsLine(time = time, text = body.trim(), oppositeAligned = opposite)
        }

        // Pieces: (start, text) for each stamp; text runs until the next stamp.
        data class Piece(val start: Long, val text: String)
        val pieces = stamps.mapIndexed { i, match ->
            val textEnd = stamps.getOrNull(i + 1)?.range?.first ?: body.length
            Piece(stampMillis(match), body.substring(match.range.last + 1, textEnd))
        }
        val leading = body.substring(0, stamps.first().range.first)

        val syllables = mutableListOf<LyricsSyllable>()
        // Untimed text before the first stamp is sung from the line start.
        if (leading.isNotBlank()) {
            syllables += LyricsSyllable(
                time = time,
                endTime = pieces.first().start,
                text = leading.trim(),
                isPartOfWord = !leading.last().isWhitespace() &&
                    pieces.first().text.firstOrNull()?.isWhitespace() == false
            )
        }
        for ((i, piece) in pieces.withIndex()) {
            if (piece.text.isBlank()) continue // a closing stamp only marks an end time
            val next = pieces.getOrNull(i + 1)
            val end = next?.start ?: piece.start
            val joinsNext = next != null &&
                next.text.isNotBlank() &&
                !piece.text.last().isWhitespace() &&
                !next.text.first().isWhitespace()
            syllables += LyricsSyllable(
                time = piece.start,
                endTime = maxOf(end, piece.start),
                text = piece.text.trim(),
                isPartOfWord = joinsNext
            )
        }

        val text = syllablesToText(syllables)
        return LyricsLine(
            time = time,
            text = text,
            syllables = syllables.takeIf { it.isNotEmpty() },
            oppositeAligned = opposite
        )
    }

    private fun stampMillis(match: MatchResult): Long {
        val minutes = match.groupValues[1].toLong()
        val seconds = match.groupValues[2].toLong()
        val fraction = match.groupValues[3]
        val millis = when (fraction.length) {
            0 -> 0L
            1 -> fraction.toLong() * 100
            2 -> fraction.toLong() * 10
            else -> fraction.take(3).toLong()
        }
        return minutes * 60_000 + seconds * 1_000 + millis
    }

    private fun LyricsLine.shifted(by: Long): LyricsLine {
        if (by == 0L) return this
        return copy(
            time = (time + by).coerceAtLeast(0),
            syllables = syllables?.map {
                it.copy(
                    time = (it.time + by).coerceAtLeast(0),
                    endTime = (it.endTime + by).coerceAtLeast(0)
                )
            }
        )
    }
}

/** Joins syllables into display text, putting a space after every word end. */
fun syllablesToText(syllables: List<LyricsSyllable>): String = buildString {
    syllables.forEachIndexed { i, syllable ->
        append(syllable.text)
        if (!syllable.isPartOfWord && i != syllables.lastIndex) append(' ')
    }
}
