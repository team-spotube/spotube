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

import androidx.compose.runtime.Immutable
import org.spotube.plugin_interfaces.plugin_apis.lyrics.LyricsLine
import org.spotube.plugin_interfaces.plugin_apis.lyrics.LyricsSyllable

/*
 * Render model of the lyrics view, built once per track in the ViewModel. Handles word-synced,
 * line-synced, and plain lyrics in a single timeline. Timing rules follow Spicy Lyrics
 * (https://github.com/Spikerko/spicy-lyrics, AGPL-3.0): interludes for gaps of 3 s or more,
 * letter emphasis for syllables held 1 s or longer, three interlude dots ending 550 ms before
 * the next line.
 */

/** Gap (ms) between two lines, or before the first one, that gets interlude dots. */
const val INTERLUDE_GAP_MS = 3_000L

/** A syllable held this long (ms) is animated letter by letter. */
const val LETTER_EMPHASIS_MS = 1_000L

/** Letter emphasis is skipped for longer syllables: one layer per letter gets costly. */
const val LETTER_EMPHASIS_MAX_LETTERS = 12

private const val INTERLUDE_PAD_MS = -550L
private const val LETTER_WINDOW_TAIL_MS = 250L

@Immutable
data class LyricsLetter(val text: String, val start: Long, val end: Long)

/**
 * One timed piece: a syllable or whole word.
 *
 * @property joinsNext the next piece continues the same word (no gap is drawn).
 * @property letters per-letter timing when the piece is held long enough for letter emphasis.
 */
@Immutable
data class LyricsPiece(
    val text: String,
    val start: Long,
    val end: Long,
    val joinsNext: Boolean,
    val letters: List<LyricsLetter>? = null,
)

/** A word as laid out: its pieces never wrap apart. */
@Immutable
data class LyricsWord(val pieces: List<LyricsPiece>)

@Immutable
sealed interface LyricsViewLine {
    /** A line with playback timing (vocal or instrumental interlude). */
    sealed interface Timed : LyricsViewLine {
        val start: Long
        val end: Long
    }

    /** A sung line. [words] is empty for line-synced lyrics, which sweep the whole [text]. */
    @Immutable
    data class Vocal(
        override val start: Long,
        override val end: Long,
        val text: String,
        val words: List<LyricsWord>,
        val background: List<LyricsWord>,
        val oppositeAligned: Boolean,
        val rtl: Boolean,
        val romanized: String?,
        /** Index into the source lyrics list, for seeking. */
        val sourceIndex: Int,
    ) : Timed {
        val isWordSynced: Boolean get() = words.isNotEmpty()
    }

    /** Instrumental gap: three dots, each ending at [dotEnds]. */
    @Immutable
    data class Interlude(
        override val start: Long,
        override val end: Long,
        val dotEnds: List<Long>,
    ) : Timed

    /** An unsynced plain lyrics line; blank [text] represents a stanza break. */
    @Immutable
    data class Plain(
        val text: String,
        val rtl: Boolean,
    ) : LyricsViewLine
}

/**
 * Builds the render model from provider lyrics. Uses [synced] (word-by-word and/or line-by-line)
 * when available, falling back to [plain] when no synced lines exist.
 *
 * @param synced provider synced lines, sorted by time.
 * @param plain provider plain lyrics text, used when [synced] is null or empty.
 * @param trackDurationMs used as the end of a last synced line that has no end time.
 */
fun buildLyricsLines(
    synced: List<LyricsLine>?,
    plain: String? = null,
    trackDurationMs: Long = 0L,
): List<LyricsViewLine> {
    val timed = buildSyncedLines(synced.orEmpty(), trackDurationMs)
    if (timed.isNotEmpty()) return timed
    return buildPlainLines(plain)
}

private fun buildSyncedLines(lines: List<LyricsLine>, trackDurationMs: Long): List<LyricsViewLine.Timed> {
    val sorted = lines.withIndex()
        .filter { it.value.text.isNotBlank() || !it.value.syllables.isNullOrEmpty() }
        .sortedBy { it.value.time }
    if (sorted.isEmpty()) return emptyList()

    val vocals = sorted.mapIndexed { i, (sourceIndex, line) ->
        val nextStart = sorted.getOrNull(i + 1)?.value?.time
        val syllables = line.syllables.orEmpty().filter { it.text.isNotBlank() }
        val background = line.backgroundSyllables.orEmpty().filter { it.text.isNotBlank() }
        val timedEnd = listOfNotNull(
            line.endTime,
            syllables.maxOfOrNull { it.endTime },
            background.maxOfOrNull { it.endTime }
        ).maxOrNull()
        val end = timedEnd
            ?: nextStart
            ?: (trackDurationMs.takeIf { it > line.time } ?: (line.time + 5_000))
        val rtl = isRtlText(line.text)
        LyricsViewLine.Vocal(
            start = minOf(line.time, syllables.firstOrNull()?.time ?: line.time),
            end = maxOf(end, line.time + 1),
            text = line.text.trim(),
            words = groupWords(syllables, allowLetters = !rtl),
            background = groupWords(background, allowLetters = false),
            oppositeAligned = line.oppositeAligned,
            rtl = rtl,
            romanized = line.romanizedText?.trim()?.takeIf { it.isNotEmpty() && it != line.text.trim() },
            sourceIndex = sourceIndex
        )
    }

    return buildList {
        vocals.firstOrNull()?.let { first ->
            if (first.start >= INTERLUDE_GAP_MS) add(interlude(0L, first.start))
        }
        vocals.forEachIndexed { i, line ->
            add(line)
            val next = vocals.getOrNull(i + 1) ?: return@forEachIndexed
            if (next.start - line.end >= INTERLUDE_GAP_MS) add(interlude(line.end, next.start))
        }
    }
}

private fun buildPlainLines(plain: String?): List<LyricsViewLine.Plain> {
    if (plain.isNullOrBlank()) return emptyList()
    val trimmed = plain.lines().map { it.trim() }
        .dropWhile { it.isEmpty() }
        .dropLastWhile { it.isEmpty() }
    val out = mutableListOf<LyricsViewLine.Plain>()
    for (line in trimmed) {
        if (line.isEmpty()) {
            if (out.lastOrNull()?.text?.isNotEmpty() == true) {
                out += LyricsViewLine.Plain(text = "", rtl = false)
            }
        } else {
            out += LyricsViewLine.Plain(text = line, rtl = isRtlText(line))
        }
    }
    return out
}

private fun interlude(start: Long, end: Long): LyricsViewLine.Interlude {
    val span = end - start
    val dotEnds = (1..3).map { k -> start + (k * span + k * INTERLUDE_PAD_MS) / 3 }
    return LyricsViewLine.Interlude(start = start, end = end, dotEnds = dotEnds)
}

private fun groupWords(syllables: List<LyricsSyllable>, allowLetters: Boolean): List<LyricsWord> {
    val words = mutableListOf<LyricsWord>()
    var current = mutableListOf<LyricsPiece>()
    syllables.forEachIndexed { i, syllable ->
        val joins = syllable.isPartOfWord && i != syllables.lastIndex
        current += LyricsPiece(
            text = syllable.text.trim(),
            start = syllable.time,
            end = maxOf(syllable.endTime, syllable.time + 1),
            joinsNext = joins,
            letters = if (allowLetters) emphasisLetters(syllable) else null
        )
        if (!joins) {
            words += LyricsWord(current)
            current = mutableListOf()
        }
    }
    if (current.isNotEmpty()) words += LyricsWord(current)
    return words
}

/** Letter timing for a long-held syllable, spread evenly over its window minus a short tail. */
internal fun emphasisLetters(syllable: LyricsSyllable): List<LyricsLetter>? {
    val duration = syllable.endTime - syllable.time
    if (duration < LETTER_EMPHASIS_MS) return null
    val letters = splitGraphemes(syllable.text.trim())
    if (letters.size < 2 || letters.size > LETTER_EMPHASIS_MAX_LETTERS) return null
    val start = syllable.time
    val end = maxOf(start + letters.size, syllable.endTime - LETTER_WINDOW_TAIL_MS)
    val span = end - start
    return letters.mapIndexed { i, letter ->
        LyricsLetter(
            text = letter,
            start = start + span * i / letters.size,
            end = start + span * (i + 1) / letters.size
        )
    }
}

/**
 * Splits text into user-perceived letters: combining marks, variation selectors and ZWJ
 * sequences stay with their base character, and surrogate pairs are kept whole.
 */
internal fun splitGraphemes(text: String): List<String> {
    val out = mutableListOf<StringBuilder>()
    var joinNext = false
    var i = 0
    while (i < text.length) {
        val c = text[i]
        val pair = c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()
        val unit = if (pair) text.substring(i, i + 2) else c.toString()
        val codePoint = if (pair) 0x10000 + ((c.code - 0xD800) shl 10) + (text[i + 1].code - 0xDC00) else c.code
        i += unit.length
        val attaches = c.category == CharCategory.NON_SPACING_MARK ||
            c.category == CharCategory.COMBINING_SPACING_MARK ||
            c.category == CharCategory.ENCLOSING_MARK ||
            codePoint in 0xFE00..0xFE0F || // variation selectors
            codePoint in 0x1F3FB..0x1F3FF || // emoji skin tones
            codePoint == 0x200D
        if (out.isEmpty() || !(joinNext || attaches)) out += StringBuilder(unit) else out.last().append(unit)
        joinNext = codePoint == 0x200D
    }
    return out.map { it.toString() }
}

/**
 * True when the first strong character is Hebrew or Arabic (incl. Syriac, Thaana, NKo and
 * the presentation forms); digits, spaces and punctuation are skipped.
 */
fun isRtlText(text: String): Boolean {
    for (c in text) {
        val code = c.code
        if (code in 0x0590..0x08FF || code in 0xFB1D..0xFDFF || code in 0xFE70..0xFEFF) return true
        if (c.isLetter()) return false
    }
    return false
}

/** Index of the line to follow at [time]: the first active vocal, else the last started timed line. */
fun lyricsFocusIndex(lines: List<LyricsViewLine>, time: Long): Int {
    if (lines.isEmpty()) return -1
    var firstTimed = -1
    var lastStarted = -1
    for ((i, line) in lines.withIndex()) {
        if (line !is LyricsViewLine.Timed) continue
        if (firstTimed < 0) firstTimed = i
        if (line.start > time) break
        lastStarted = i
        if (time < line.end && line is LyricsViewLine.Vocal) return i
    }
    if (firstTimed < 0) return -1
    if (lastStarted >= 0) {
        // Inside an interlude: follow it.
        val line = lines[lastStarted]
        if (line is LyricsViewLine.Interlude && time < line.end) return lastStarted
    }
    return if (lastStarted >= 0) lastStarted else firstTimed
}

/** Indices of lines being sung (or an interlude playing) at [time]. */
fun lyricsActiveIndices(lines: List<LyricsViewLine>, time: Long): Set<Int> {
    val active = HashSet<Int>()
    for ((i, line) in lines.withIndex()) {
        if (line !is LyricsViewLine.Timed) continue
        if (line.start > time) break
        if (time < line.end) active += i
    }
    return active
}
