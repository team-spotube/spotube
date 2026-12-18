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

package org.spotube.spotube.carplay

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.spotube.spotube.modules.lyrics.LyricLineFollower

/**
 * The lyric line the phone's media session publishes in place of the album title while CarPlay is
 * connected. CarPlay's Now Playing screen is a system template that can only show the title, artist and
 * album the app publishes, so the album slot is the one place the current line can go in both the
 * full-width and the split-screen layouts. Read by `IosMediaSession.update` on every tick.
 */
internal object CarPlayLyricLine {
    @kotlin.concurrent.Volatile
    var current: String? = null
}

/**
 * Keeps [CarPlayLyricLine] on the line being sung while a CarPlay scene is connected (see
 * [LyricLineFollower]), so the lock screen keeps the real album name otherwise.
 */
internal class CarPlayLyrics {
    private val follower = LyricLineFollower()

    /** The previous, current and next lines, for the CarPlay lyrics screen. */
    val window get() = follower.window
    private var scope: CoroutineScope? = null

    fun start() {
        if (scope != null) return
        follower.start()
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope = newScope
        newScope.launch { follower.line.collect { CarPlayLyricLine.current = it } }
    }

    fun stop() {
        scope?.cancel()
        scope = null
        follower.stop()
        CarPlayLyricLine.current = null
    }
}
