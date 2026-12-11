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

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LrcParserTest {

    @Test
    fun parsesPlainLinesAndEndTimes() {
        val lines = LrcParser.parse(
            """
            [ar:Someone]
            [00:01.00]First line
            [00:03.50]Second line
            not a lyric
            """.trimIndent()
        )
        assertEquals(2, lines.size)
        assertEquals(1_000, lines[0].time)
        assertEquals("First line", lines[0].text)
        assertEquals(3_500, lines[0].endTime)
        assertNull(lines[0].syllables)
        assertNull(lines[1].endTime)
    }

    @Test
    fun repeatsLinesWithSeveralStampsAndSorts() {
        val lines = LrcParser.parse("[00:20.00][00:05.00]Chorus\n[00:10.000]Verse")
        assertEquals(listOf(5_000L, 10_000L, 20_000L), lines.map { it.time })
        assertEquals(listOf("Chorus", "Verse", "Chorus"), lines.map { it.text })
    }

    @Test
    fun appliesOffsetTag() {
        val lines = LrcParser.parse("[offset:+500]\n[00:02.00]<00:02.00>Hi <00:02.50>there<00:03.00>")
        assertEquals(1_500, lines.single().time)
        assertEquals(1_500, lines.single().syllables!!.first().time)
        assertEquals(2_500, lines.single().syllables!!.last().endTime)
    }

    @Test
    fun parsesEnhancedWordTiming() {
        val line = LrcParser.parse(
            "[00:12.00]<00:12.00>Never <00:12.40>gonna <00:12.90>give<00:13.50>"
        ).single()
        val words = line.syllables!!
        assertEquals(listOf("Never", "gonna", "give"), words.map { it.text })
        assertEquals(listOf(12_000L, 12_400L, 12_900L), words.map { it.time })
        assertEquals(listOf(12_400L, 12_900L, 13_500L), words.map { it.endTime })
        assertTrue(words.none { it.isPartOfWord })
        assertEquals("Never gonna give", line.text)
        assertEquals(13_500, line.endTime) // last line: ends at its last word
    }

    @Test
    fun marksSyllablesOfOneWord() {
        val line = LrcParser.parse(
            "[00:01.00]<00:01.00>beau<00:01.20>ti<00:01.40>ful <00:01.80>day<00:02.20>"
        ).single()
        val syllables = line.syllables!!
        assertEquals(listOf(true, true, false, false), syllables.map { it.isPartOfWord })
        assertEquals("beautiful day", line.text)
    }

    @Test
    fun readsDuetVoicePrefix() {
        val lines = LrcParser.parse("[00:01.00]v1: Me\n[00:02.00]v2: You")
        assertFalse(lines[0].oppositeAligned)
        assertTrue(lines[1].oppositeAligned)
        assertEquals("You", lines[1].text)
    }

    @Test
    fun olderPayloadsWithoutNewFieldsStillDecode() {
        // What a plugin built against API 0.2.0 sends.
        val json = """{"syncedLyrics":[{"time":1000,"text":"Hello"}],"plainLyrics":null}"""
        val response = Json.decodeFromString<LyricsResponse>(json)
        val line = response.syncedLyrics!!.single()
        assertNull(line.syllables)
        assertFalse(line.oppositeAligned)
        assertNull(response.attribution)
        assertFalse(response.hasWordTiming)
    }
}
