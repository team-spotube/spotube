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

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.use
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.skia.EncodedImageFormat
import org.spotube.plugin_interfaces.plugin_apis.lyrics.LyricsAttribution
import org.spotube.plugin_interfaces.plugin_apis.lyrics.LyricsContributor
import org.spotube.plugin_interfaces.plugin_apis.lyrics.LyricsLine
import org.spotube.plugin_interfaces.plugin_apis.lyrics.LyricsSyllable
import org.spotube.spotube.core.ui.theming.SpotubeTheme
import org.spotube.spotube.core.ui.theming.appBackground
import org.spotube.spotube.core.ui.theming.engine.PrecompiledTheme
import org.spotube.spotube.modules.settings.LyricsSettings
import org.spotube.spotube.modules.settings.Theme
import org.spotube.spotube.modules.settings.UserSettings
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Renders [LyricsView] at fixed moments to PNG files in `build/lyrics-gallery` (dummy lyrics),
 * so word-by-word highlight, letter emphasis, background vocals, duets, interlude dots,
 * line-synced sweep, and plain lyrics can be inspected without playing a track.
 */
class LyricsViewGalleryTest {
    private fun words(
        start: Long,
        vararg pieces: Pair<String, Long>,
    ): List<LyricsSyllable> {
        var t = start
        return pieces.map { (text, duration) ->
            val joins = text.endsWith("-")
            LyricsSyllable(time = t, endTime = t + duration, text = text.removeSuffix("-"), isPartOfWord = joins)
                .also { t += duration }
        }
    }

    private val sample: List<LyricsLine> =
        listOf(
            LyricsLine(
                time = 1_000,
                text = "",
                endTime = 3_400,
                syllables = words(1_000, "Lyr-" to 200, "ics" to 250, "that" to 300, "keep" to 350, "time" to 450, "tonight" to 850),
            ),
            LyricsLine(
                time = 3_500,
                text = "",
                endTime = 6_200,
                syllables = words(3_500, "I" to 200, "keep" to 300, "on" to 300, "hold-" to 300, "ing" to 400, "ooooon" to 1_500),
                backgroundSyllables = words(5_000, "(hold" to 500, "on)" to 600),
            ),
            LyricsLine(
                time = 6_400,
                text = "",
                endTime = 8_200,
                oppositeAligned = true,
                syllables = words(6_400, "And" to 300, "I" to 200, "answer" to 500, "back" to 800),
            ),
            LyricsLine(
                time = 13_000,
                text = "",
                endTime = 15_000,
                syllables = words(13_000, "After" to 500, "the" to 300, "break" to 1_200),
            ),
            LyricsLine(time = 15_500, text = "A line-synced line sweeps as a whole", endTime = 18_000),
        ).map { line -> line.copy(text = line.syllables?.let { s -> s.joinToString("") { it.text + if (it.isPartOfWord) "" else " " }.trim() } ?: line.text) }

    private fun render(
        name: String,
        lines: List<LyricsViewLine>,
        timeMs: Long,
        dark: Boolean = true,
    ) {
        val out = File("build/lyrics-gallery/$name.png").apply { parentFile.mkdirs() }
        ImageComposeScene(900, 760) {
            val settings = UserSettings(theme = if (dark) Theme.DARK else Theme.LIGHT)
            SpotubeTheme(settings, PrecompiledTheme.create(null, settings.palette, emptyMap())) {
                LyricsView(
                    lines = lines,
                    focusIndex = lyricsFocusIndex(lines, timeMs),
                    activeIndices = lyricsActiveIndices(lines, timeMs),
                    clock = MutableStateFlow(LyricsClockAnchor(positionMs = timeMs, playing = false)),
                    settings = LyricsSettings(),
                    songwriters = listOf("Writer One", "Writer Two"),
                    attribution =
                        LyricsAttribution(
                            provider = "Example Lyrics",
                            url = "https://example.org",
                            contributors =
                                listOf(
                                    LyricsContributor("someone", "https://example.org/u/1", role = "Synced by"),
                                    LyricsContributor("someone else", role = "Checked by"),
                                ),
                        ),
                    onSeek = {},
                    modifier = Modifier.fillMaxSize().appBackground(),
                )
            }
        }.use { scene ->
            // Let the scroll and the line transitions settle.
            repeat(60) { scene.render(it * 16_000_000L) }
            val bytes = scene.render(1_000_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes
            out.writeBytes(bytes)
        }
        assertTrue(out.length() > 0)
    }

    @Test
    fun rendersKeyMoments() {
        val synced = buildLyricsLines(sample, trackDurationMs = 20_000)
        render("1-mid-word", synced, timeMs = 2_300)
        render("2-letter-emphasis", synced, timeMs = 5_300)
        render("3-duet", synced, timeMs = 7_200)
        render("4-interlude", synced, timeMs = 10_500)
        render("5-line-synced", synced, timeMs = 16_500)
        render("6-light-theme", synced, timeMs = 2_300, dark = false)

        val plain =
            buildLyricsLines(
                synced = null,
                plain = "First verse line one\nFirst verse line two\n\nChorus line one\nChorus line two",
            )
        render("7-plain-lyrics", plain, timeMs = 0)
    }

    /** The player's preview card is a short, narrow box: long wrapped lines must still be readable. */
    @Test
    fun rendersPreviewCard() {
        val long =
            listOf(
                LyricsLine(time = 1_000, text = "This is a rather long line that has to wrap across several rows on a phone", endTime = 5_000),
                LyricsLine(time = 5_100, text = "And another long line right after it, so the next one is visible too", endTime = 9_000),
                LyricsLine(time = 9_100, text = "Short one", endTime = 11_000),
            )
        val lines = buildLyricsLines(long, trackDurationMs = 12_000)
        for (compact in listOf(false, true)) {
            val out =
                File("build/lyrics-gallery/preview-${if (compact) "compact" else "full"}.png")
                    .apply { parentFile.mkdirs() }
            ImageComposeScene(380, 200) {
                val settings = UserSettings(theme = Theme.DARK)
                SpotubeTheme(settings, PrecompiledTheme.create(null, settings.palette, emptyMap())) {
                    LyricsView(
                        lines = lines,
                        focusIndex = lyricsFocusIndex(lines, 2_000),
                        activeIndices = lyricsActiveIndices(lines, 2_000),
                        clock = MutableStateFlow(LyricsClockAnchor(positionMs = 2_000, playing = false)),
                        settings = LyricsSettings(),
                        songwriters = emptyList(),
                        attribution = null,
                        onSeek = {},
                        compact = compact,
                        modifier = Modifier.fillMaxSize().appBackground(),
                    )
                }
            }.use { scene ->
                repeat(60) { scene.render(it * 16_000_000L) }
                out.writeBytes(scene.render(1_000_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes)
            }
            assertTrue(out.length() > 0)
        }
    }

    @Test
    fun rendersOptionsSheet() {
        for ((name, w, h) in listOf(Triple("phone", 412, 915), Triple("desktop", 1000, 760), Triple("phone-hint", 412, 915))) {
            val out = File("build/lyrics-gallery/options-$name.png").apply { parentFile.mkdirs() }
            ImageComposeScene(w, h) {
                val settings = UserSettings(theme = Theme.DARK)
                SpotubeTheme(settings, PrecompiledTheme.create(null, settings.palette, emptyMap())) {
                    LyricsOptionsSheet(
                        settings = LyricsSettings(),
                        spicyPlugin = if (name.endsWith("hint")) SpicyPluginState.MISSING else SpicyPluginState.ACTIVE,
                        onDismiss = {},
                        onSizeChange = {},
                        onBlurChange = {},
                        onRomanizationChange = {},
                        onOffsetChange = {},
                        onOptionsChange = {},
                    )
                }
            }.use { scene ->
                repeat(300) { scene.render(it * 16_000_000L) }
                out.writeBytes(scene.render(6_000_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes)
            }
            assertTrue(out.length() > 0)
        }
    }
}
