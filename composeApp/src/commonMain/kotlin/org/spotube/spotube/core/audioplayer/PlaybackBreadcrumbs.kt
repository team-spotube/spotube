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

package org.spotube.spotube.core.audioplayer

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import org.spotube.spotube.core.diagnostics.Breadcrumbs
import org.spotube.spotube.core.diagnostics.BurstLimiter
import org.spotube.spotube.core.server.proxiedTrackId
import kotlin.time.Duration.Companion.minutes

/** Notes for problem reports which tracks started and failed (Koin, created at start). */
class PlaybackBreadcrumbs(
    audioPlayer: AudioPlayerInterface,
    private val audioPluginName: () -> String?,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    // Recovery retries a broken track several times
    private val failures = BurstLimiter(max = 10, window = 1.minutes)

    init {
        // A track counts once it plays: a restored queue only sits there
        combine(audioPlayer.currentMediaItemFlow, audioPlayer.playerStateFlow) { item, state ->
            item?.url?.takeIf { state == PlayerState.PLAYING }
        }.filterNotNull().distinctUntilChanged()
            .onEach { url -> Breadcrumbs.playback("Track started", *describe(url)) }
            .launchIn(scope)
        audioPlayer.errorFlow
            .onEach { error ->
                if (failures.admit() != null) {
                    val url = audioPlayer.currentMediaItemFlow.value?.url.orEmpty()
                    Breadcrumbs.playback("Track failed", *describe(url),
                        "error" to error::class.simpleName, "message" to error.message?.lineSequence()?.first()?.take(300))
                }
            }
            .launchIn(scope)
    }

    private fun describe(url: String): Array<Pair<String, Any?>> = describeTrack(url, audioPluginName())
}

/** Local files only say that they are local: their paths are nobody's business. */
internal fun describeTrack(url: String, audioPlugin: String?): Array<Pair<String, Any?>> {
    val trackId = proxiedTrackId(url) ?: return arrayOf("source" to "local")
    return arrayOf("track" to trackId, "source" to audioPlugin)
}
