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

package org.spotube.spotube.core.playback

import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.QueueCollectionEntry
import org.spotube.spotube.core.audioplayer.QueueEntry
import kotlin.time.Duration

/**
 * What was playing before something replaced or cleared the queue, so it can be put back. Tracks a lazy
 * collection had not loaded yet are not part of it.
 */
data class QueueSnapshot(
    val entries: List<QueueEntry>,
    val currentIndex: Int,
    val position: Duration,
    val wasPlaying: Boolean,
    val collection: QueueCollectionEntry?,
)

/** Takes and restores [QueueSnapshot]s. */
class QueueUndo(
    private val queue: AudioPlayerQueue,
    private val player: AudioPlayerInterface,
) {
    /** Null when the queue is empty, so there is nothing to put back. */
    suspend fun snapshot(): QueueSnapshot? {
        val entries = queue.getQueue().ifEmpty { return null }
        val currentUrl = player.currentMediaItemFlow.value?.url
        return QueueSnapshot(
            entries = entries,
            currentIndex =
                player.playlistFlow.value
                    .indexOfFirst { it.url == currentUrl }
                    .coerceAtLeast(0),
            position = player.positionFlow.value,
            wasPlaying = player.playerStateFlow.value.let { it == PlayerState.PLAYING || it == PlayerState.BUFFERING },
            collection = queue.currentCollectionEntryFlow.value,
        )
    }

    suspend fun restore(snapshot: QueueSnapshot) {
        queue.load(
            entries = snapshot.entries,
            autoPlay = snapshot.wasPlaying,
            startPosition = snapshot.currentIndex,
            collectionEntry = snapshot.collection,
        )
        if (snapshot.position > Duration.ZERO) player.seekTo(snapshot.position)
    }
}
