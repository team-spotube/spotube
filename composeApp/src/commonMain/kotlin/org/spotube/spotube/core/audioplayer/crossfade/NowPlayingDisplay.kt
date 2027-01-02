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
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.LoopState
import org.spotube.spotube.core.audioplayer.QueueEntry
import kotlin.concurrent.Volatile
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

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
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    val entry: StateFlow<QueueEntry?> =
        combine(
            queue.currentQueueEntryFlow,
            queue.queueFlow,
            audioPlayer.playlistFlow,
            crossfade.outgoing,
        ) { current, entries, playlist, outgoing ->
            // The queue is built from the player's playlist in the same order; streaming entries may
            // carry a blank url, so match the outgoing media item by its playlist index.
            outgoing?.let { out -> entries.getOrNull(playlist.indexOfFirst { it.url == out.item.url }) } ?: current
        }.stateIn(scope, SharingStarted.Eagerly, queue.currentQueueEntryFlow.value)

    /** When the user last asked for the previous track. */
    @Volatile
    private var skippedBackAt: TimeMark? = null

    /** Tells the players which way the coming track change goes, before it happens. */
    fun onSkip(back: Boolean) {
        skippedBackAt = if (back) TimeSource.Monotonic.markNow() else null
    }

    /**
     * [entry] and what a skip leads to, always changing together. The neighbours are the real current track's,
     * also while a crossfade still shows the last one.
     */
    val shown: StateFlow<ShownEntry> =
        combine(
            entry,
            queue.currentQueueEntryFlow,
            queue.queueFlow,
            combine(audioPlayer.loopStateFlow, audioPlayer.currentIndexFlow ?: flowOf(-1)) { loop, index -> loop to index },
            crossfade.outgoing,
        ) { entry, current, entries, (loop, index), outgoing ->
            ShownEntry(
                entry = if (outgoing == null) current else entry,
                neighbours = queueNeighbours(entries, current, loop, index),
                skippedBack = skippedBackAt?.let { it.elapsedNow() < SKIP_TIMEOUT } == true,
            )
        }.stateIn(scope, SharingStarted.Eagerly, ShownEntry(entry.value))

    val position: StateFlow<Duration> =
        combine(audioPlayer.positionFlow, crossfade.outgoing) { position, outgoing ->
            outgoing?.position ?: position
        }.stateIn(scope, SharingStarted.Eagerly, audioPlayer.positionFlow.value)

    val duration: StateFlow<Duration> =
        combine(audioPlayer.durationFlow, crossfade.outgoing) { duration, outgoing ->
            outgoing?.duration ?: duration
        }.stateIn(scope, SharingStarted.Eagerly, audioPlayer.durationFlow.value)
}

data class ShownEntry(
    val entry: QueueEntry? = null,
    val neighbours: QueueNeighbours = QueueNeighbours(),
    /** The user just asked for the previous track. */
    val skippedBack: Boolean = false,
)

/** A track change later than this has nothing to do with the last press of a skip button. */
private val SKIP_TIMEOUT = 2.seconds

/** The tracks next to the current one; null where the queue ends. */
data class QueueNeighbours(
    val previous: QueueEntry? = null,
    val next: QueueEntry? = null,
)

internal fun queueNeighbours(
    entries: List<QueueEntry>,
    current: QueueEntry?,
    loop: LoopState,
    currentIndex: Int = -1,
): QueueNeighbours {
    if (current == null) return QueueNeighbours()
    // The same track may be queued twice, which only the player can tell apart. Its index may be a step ahead of [entries].
    val index = if (entries.getOrNull(currentIndex) == current) currentIndex else entries.indexOf(current)
    if (index < 0) return QueueNeighbours()
    return QueueNeighbours(
        previous = entries.getOrNull(index - 1),
        next = entries.getOrNull(index + 1) ?: entries.first().takeIf { loop == LoopState.ALL && entries.size > 1 },
    )
}
