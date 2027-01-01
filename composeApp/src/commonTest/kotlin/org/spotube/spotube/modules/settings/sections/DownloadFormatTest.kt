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

package org.spotube.spotube.modules.settings.sections

import org.spotube.plugin_interfaces.plugin_apis.audio.AudioFormat
import kotlin.test.Test
import kotlin.test.assertEquals

class DownloadFormatTest {
    private fun format(codec: String, container: String) = AudioFormat(codec, container, emptyList())

    @Test
    fun onlyFormatsTheSourceCanProduceAreOffered() {
        assertEquals(listOf("aac" to "mp4", "opus" to "webm"), downloadFormatPresets.map { it.codec to it.container })
    }

    @Test
    fun aSavedMp3OrFlacChoiceBecomesAac() {
        assertEquals("aac", format("mp3", "mp3").normalizedForDownload().codec)
        assertEquals("aac", format("flac", "flac").normalizedForDownload().codec)
    }

    @Test
    fun realFormatsKeepTheirChoice() {
        assertEquals("opus", format("OPUS", "WebM").normalizedForDownload().codec)
        assertEquals("aac", format("aac", "mp4").normalizedForDownload().codec)
    }
}
