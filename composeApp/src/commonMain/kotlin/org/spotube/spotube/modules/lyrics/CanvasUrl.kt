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

import org.spotube.spotube.modules.settings.LyricsCanvasMode
import org.spotube.spotube.modules.settings.LyricsSettings

private const val MAX_CANVAS_URL_LENGTH = 1024

/**
 * [url] when it is safe to hand to a video player, otherwise null. Plugin output is untrusted:
 * only plain https URLs are played, never file, content, http or other schemes.
 */
fun safeCanvasUrl(url: String?): String? {
    val value = url?.trim().orEmpty()
    if (value.isEmpty() || value.length > MAX_CANVAS_URL_LENGTH) return null
    if (!value.startsWith("https://", ignoreCase = true)) return null
    if (value.any { it.isWhitespace() || it.isISOControl() }) return null
    val host =
        value
            .substring("https://".length)
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
    if (host.isEmpty() || '@' in host) return null
    return value
}

/** Resolves whether a lyrics canvas should replace the artwork in Now Playing. */
fun canvasUrlForNowPlaying(
    canvasUrl: String?,
    settings: LyricsSettings,
): String? =
    when (settings.canvasMode) {
        LyricsCanvasMode.OFF -> null
        LyricsCanvasMode.COVER -> canvasUrl
        LyricsCanvasMode.BACKGROUND -> canvasUrl.takeIf { settings.showCanvasInNowPlaying }
    }
