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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.spotube.spotube.modules.settings.LyricsCanvasMode
import org.spotube.spotube.modules.settings.LyricsSettings

class CanvasUrlTest {
    @Test
    fun acceptsPlainHttps() {
        val url = "https://canvaz.scdn.co/upload/licensor/x/video/y.cnvs.mp4"
        assertEquals(url, safeCanvasUrl(" $url "))
    }

    @Test
    fun rejectsEverythingElse() {
        assertNull(safeCanvasUrl(null))
        assertNull(safeCanvasUrl(""))
        assertNull(safeCanvasUrl("http://canvaz.scdn.co/a.mp4"))
        assertNull(safeCanvasUrl("file:///etc/passwd"))
        assertNull(safeCanvasUrl("content://media/external/video/1"))
        assertNull(safeCanvasUrl("https://"))
        assertNull(safeCanvasUrl("https:///a.mp4"))
        assertNull(safeCanvasUrl("https://user:pw@host.example/a.mp4"))
        assertNull(safeCanvasUrl("https://host.example/a b.mp4"))
        assertNull(safeCanvasUrl("https://host.example/" + "a".repeat(2000)))
    }

    @Test
    fun nowPlayingOnlyUsesCanvasForCoverOrExplicitBackgroundChoice() {
        val url = "https://canvaz.scdn.co/video.mp4"

        assertNull(canvasUrlForNowPlaying(url, LyricsSettings(canvasMode = LyricsCanvasMode.OFF)))
        assertNull(canvasUrlForNowPlaying(url, LyricsSettings(canvasMode = LyricsCanvasMode.BACKGROUND)))
        assertEquals(
            url,
            canvasUrlForNowPlaying(
                url,
                LyricsSettings(canvasMode = LyricsCanvasMode.BACKGROUND, showCanvasInNowPlaying = true),
            ),
        )
        assertEquals(url, canvasUrlForNowPlaying(url, LyricsSettings(canvasMode = LyricsCanvasMode.COVER)))
        assertNull(canvasUrlForNowPlaying(null, LyricsSettings(canvasMode = LyricsCanvasMode.COVER)))
    }
}
