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

package org.spotube.spotube.core.audioplayer.crossfade

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.QueueEntry
import kotlin.time.Duration

/**
 * What the player screens show as playing (Koin single). Normally the queue's current entry and the
 * player's position; during the first half of a crossfade, the outgoing track ([CrossfadeService.outgoing])
 * so the title, artwork and progress don't jump to a song that is still near silent.
 *
 * Display only: the player screens (and their like/download buttons, which act on the song shown)
 * read it; queue, Jam, media session, lyrics and everything else follow the real current entry.
 */
class NowPlayingDisplay(
    audioPlayer: AudioPlayerInterface,
    queue: AudioPlayerQueue,
    crossfade: CrossfadeService,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)) {
    val entry: StateFlow<QueueEntry?> = combine(
        queue.currentQueueEntryFlow,
        queue.queueFlow,
        audioPlayer.playlistFlow,
        crossfade.outgoing) { current, entries, playlist, outgoing ->
        // The queue is built from the player's playlist in the same order; streaming entries may
        // carry a blank url, so match the outgoing media item by its playlist index.
        outgoing?.let { out -> entries.getOrNull(playlist.indexOfFirst { it.url == out.item.url }) } ?: current
    }.stateIn(scope, SharingStarted.Eagerly, queue.currentQueueEntryFlow.value)

    val position: StateFlow<Duration> = combine(audioPlayer.positionFlow, crossfade.outgoing) { position, outgoing ->
        outgoing?.position ?: position
    }.stateIn(scope, SharingStarted.Eagerly, audioPlayer.positionFlow.value)

    val duration: StateFlow<Duration> = combine(audioPlayer.durationFlow, crossfade.outgoing) { duration, outgoing ->
        outgoing?.duration ?: duration
    }.stateIn(scope, SharingStarted.Eagerly, audioPlayer.durationFlow.value)
}
