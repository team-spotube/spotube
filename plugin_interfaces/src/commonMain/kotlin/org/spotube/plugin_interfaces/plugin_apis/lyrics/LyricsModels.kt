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

import kotlinx.serialization.Serializable

/**
 * One timed piece of a line: a whole word or a syllable of one.
 *
 * @property time start in milliseconds from the start of the track.
 * @property endTime end in milliseconds; must be >= [time].
 * @property text the text exactly as shown, without surrounding whitespace.
 * @property isPartOfWord true when the next syllable continues the same word (no space between
 * them), e.g. "beau" + "ti" + "ful". The last syllable of a word is always false.
 */
@Serializable
data class LyricsSyllable(
    val time: Long,
    val endTime: Long,
    val text: String,
    val isPartOfWord: Boolean = false,
)

/**
 * A lyrics line.
 *
 * Only [time] and [text] are required (line-synced lyrics, API 0.2.0). Since API 0.3.0 a
 * provider may add word/syllable timing for karaoke-style highlighting; every new field is
 * optional, so older plugins keep working unchanged.
 *
 * @property time start of the line in milliseconds.
 * @property text the full line, used when no [syllables] are given and for plain fallbacks.
 * @property endTime end of the line in milliseconds. When null, the next line's start is used.
 * @property syllables word or syllable timing of the main vocal, in order.
 * @property backgroundSyllables timing of background vocals sung in the same line (ad-libs,
 * echoes), shown smaller beneath the main vocal.
 * @property oppositeAligned true for the second singer of a duet; the app aligns it to the
 * opposite side.
 * @property romanizedText optional romanized form of [text] (e.g. Japanese romaji, pinyin).
 */
@Serializable
data class LyricsLine(
    val time: Long, // Time in milliseconds
    val text: String,
    val endTime: Long? = null,
    val syllables: List<LyricsSyllable>? = null,
    val backgroundSyllables: List<LyricsSyllable>? = null,
    val oppositeAligned: Boolean = false,
    val romanizedText: String? = null,
)

/**
 * Someone credited for the lyrics.
 *
 * @property name shown as is.
 * @property url their public profile (https), when known; the name links to it.
 * @property role a short label shown before the name, e.g. "Synced by"; null shows the name alone.
 */
@Serializable
data class LyricsContributor(
    val name: String,
    val url: String? = null,
    val role: String? = null,
)

/**
 * Who to credit for the lyrics. Providers whose terms require a credit fill it in; the app
 * shows it at the end of the lyrics.
 *
 * @property provider the catalogue that answered; blank shows "source unknown".
 * @property url the provider's page for these lyrics or the provider itself (https), when known.
 * @property contributors people to credit, in the order given.
 */
@Serializable
data class LyricsAttribution(
    val provider: String,
    val url: String? = null,
    val contributors: List<LyricsContributor>? = null,
)

/**
 * @property songwriters optional songwriter credits, shown after the last line.
 * @property attribution optional credit for the source of the lyrics, shown after the last line.
 * @property canvasUrl optional https URL of a short, looping, silent video for the track (a
 * "canvas"). The app shows it behind the lyrics or in place of the cover when the user turned
 * that on; anything that is not an https URL is ignored.
 */
@Serializable
data class LyricsResponse(
    val syncedLyrics: List<LyricsLine>?,
    val plainLyrics: String?,
    val songwriters: List<String>? = null,
    val attribution: LyricsAttribution? = null,
    val canvasUrl: String? = null,
)

/** True when at least one line carries word/syllable timing. */
val LyricsResponse.hasWordTiming: Boolean
    get() = syncedLyrics?.any { !it.syllables.isNullOrEmpty() } == true
