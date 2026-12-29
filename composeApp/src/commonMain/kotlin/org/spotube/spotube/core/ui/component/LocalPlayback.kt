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

package org.spotube.spotube.core.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.QueueEntry

/** Which on-device file the player is on, for the play buttons of local lists. */
class LocalPlayback(
    val currentUrl: String?,
    val isPlaying: Boolean,
    /** Pauses or resumes the current file. */
    val toggle: () -> Unit,
)

@Composable
fun rememberLocalPlayback(
    queue: AudioPlayerQueue = koinInject(),
    player: AudioPlayerInterface = koinInject(),
): LocalPlayback {
    val current by queue.currentQueueEntryFlow.collectAsStateWithLifecycle()
    val state by player.playerStateFlow.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val playing = state == PlayerState.PLAYING || state == PlayerState.BUFFERING
    return LocalPlayback((current as? QueueEntry.LocalTrack)?.url, playing) {
        scope.launch {
            if (playing) {
                player.pause()
            } else {
                if (player.playerStateFlow.value == PlayerState.COMPLETED) player.seekTo(kotlin.time.Duration.ZERO)
                player.play()
            }
        }
    }
}
