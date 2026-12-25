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
import org.spotube.plugin_interfaces.plugin_apis.lyrics.LyricsSyllable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LyricsTimelineTest {

    private fun syl(text: String, start: Long, end: Long, joins: Boolean = false) =
        LyricsSyllable(time = start, endTime = end, text = text, isPartOfWord = joins)

    @Test
    fun groupsSyllablesIntoWords() {
        val line = LyricsLine(
            time = 1_000, text = "beautiful day",
            syllables = listOf(
                syl("beau", 1_000, 1_200, joins = true),
                syl("ti", 1_200, 1_400, joins = true),
                syl("ful", 1_400, 1_600),
                syl("day", 1_600, 2_000)
            )
        )
        val vocal = buildLyricsLines(listOf(line)).filterIsInstance<LyricsViewLine.Vocal>().single()
        assertEquals(2, vocal.words.size)
        assertEquals(listOf("beau", "ti", "ful"), vocal.words[0].pieces.map { it.text })
        assertEquals(2_000, vocal.end)
    }

    @Test
    fun addsIntroAndGapInterludes() {
        val lines = buildLyricsLines(
            listOf(
                LyricsLine(time = 5_000, text = "a", endTime = 6_000),
                LyricsLine(time = 6_500, text = "b", endTime = 7_000), // 0.5 s gap: no dots
                LyricsLine(time = 12_000, text = "c", endTime = 13_000) // 5 s gap: dots
            )
        )
        assertEquals(listOf("I", "V", "V", "I", "V"), lines.map { if (it is LyricsViewLine.Interlude) "I" else "V" })
        val intro = assertIs<LyricsViewLine.Interlude>(lines[0])
        assertEquals(0, intro.start)
        assertEquals(5_000, intro.end)
        // Three dots, the last one ending 550 ms before the next line.
        assertEquals(listOf(1_483L, 2_966L, 4_450L), intro.dotEnds)
        val gap = assertIs<LyricsViewLine.Interlude>(lines[3])
        assertEquals(7_000, gap.start)
        assertEquals(12_000, gap.end)
    }

    @Test
    fun lineWithoutEndRunsToNextLine() {
        val lines = buildLyricsLines(listOf(LyricsLine(1_000, "a"), LyricsLine(2_000, "b")), trackDurationMs = 10_000)
        val vocals = lines.filterIsInstance<LyricsViewLine.Vocal>()
        assertEquals(2_000, vocals[0].end)
        assertEquals(10_000, vocals[1].end)
    }

    @Test
    fun longSyllablesGetLetterTiming() {
        val letters = assertNotNull(emphasisLetters(syl("love", 0, 2_000)))
        assertEquals(listOf("l", "o", "v", "e"), letters.map { it.text })
        // Spread over the syllable minus a 250 ms tail.
        assertEquals(0, letters.first().start)
        assertEquals(1_750, letters.last().end)
        assertNull(emphasisLetters(syl("love", 0, 900)))
        assertNull(emphasisLetters(syl("a", 0, 2_000)))
    }

    @Test
    fun rtlLinesNeverSplitIntoLetters() {
        val line = LyricsLine(
            time = 0, text = "שלום",
            syllables = listOf(syl("שלום", 0, 3_000))
        )
        val vocal = buildLyricsLines(listOf(line)).filterIsInstance<LyricsViewLine.Vocal>().single()
        assertTrue(vocal.rtl)
        assertNull(vocal.words.single().pieces.single().letters)
    }

    @Test
    fun graphemesKeepCombiningMarksAndEmoji() {
        assertEquals(listOf("é", "a"), splitGraphemes("éa"))
        assertEquals(listOf("👍🏽", "!"), splitGraphemes("👍🏽!"))
    }

    @Test
    fun focusFollowsActiveLineAndInterlude() {
        val lines = buildLyricsLines(
            listOf(
                LyricsLine(time = 0, text = "a", endTime = 1_000),
                LyricsLine(time = 5_000, text = "b", endTime = 6_000)
            )
        )
        // [a, interlude 1000..5000, b]
        assertEquals(0, lyricsFocusIndex(lines, 500))
        assertEquals(1, lyricsFocusIndex(lines, 2_000))
        assertEquals(2, lyricsFocusIndex(lines, 5_500))
        assertEquals(setOf(2), lyricsActiveIndices(lines, 5_500))
        assertEquals(emptySet(), lyricsActiveIndices(lines, 7_000))
        assertEquals(2, lyricsFocusIndex(lines, 7_000))
    }

    @Test
    fun fallsBackToPlainLyricsWhenSyncedUnavailable() {
        val lines = buildLyricsLines(
            synced = null,
            plain = "\nFirst line\nSecond line\n\n\nThird line\n  שלום  \n"
        )
        assertEquals(
            listOf(
                LyricsViewLine.Plain("First line", rtl = false),
                LyricsViewLine.Plain("Second line", rtl = false),
                LyricsViewLine.Plain("", rtl = false),
                LyricsViewLine.Plain("Third line", rtl = false),
                LyricsViewLine.Plain("שלום", rtl = true),
            ),
            lines
        )
        assertEquals(-1, lyricsFocusIndex(lines, 1_000))
        assertEquals(emptySet(), lyricsActiveIndices(lines, 1_000))
    }

    @Test
    fun prefersSyncedOverPlainWhenBothPresent() {
        val lines = buildLyricsLines(
            synced = listOf(LyricsLine(time = 1_000, text = "Synced", endTime = 2_000)),
            plain = "Plain line"
        )
        assertEquals(1, lines.size)
        assertIs<LyricsViewLine.Vocal>(lines.single())
    }
}
