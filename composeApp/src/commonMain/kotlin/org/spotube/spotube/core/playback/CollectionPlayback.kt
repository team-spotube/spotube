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

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.QueueCollectionEntry
import org.spotube.spotube.core.i18n.getString
import org.spotube.spotube.core.remote.CollectionPlaybackKey
import org.spotube.spotube.core.remote.PlaybackDestinationAction
import org.spotube.spotube.core.remote.RemoteCollectionType
import org.spotube.spotube.core.remote.RemotePlaybackController
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.media_liked_tracks

/** What a collection's play button shows and does. */
enum class CollectionPlaybackState {
    /** Something else, or nothing, is playing: the button plays the collection. */
    Idle,

    /** Its tracks are being fetched. */
    Loading,

    /** Its tracks are playing: the button pauses. */
    Playing,

    /** Its tracks are in the player but paused: the button resumes. */
    Paused,

    ;

    /** The collection is what the player is on, playing or not. */
    val isCurrent: Boolean get() = this == Playing || this == Paused
}

internal fun collectionPlaybackState(
    collection: QueueCollectionEntry,
    current: QueueCollectionEntry?,
    player: PlayerState,
    isLoading: Boolean,
): CollectionPlaybackState =
    when {
        isLoading -> CollectionPlaybackState.Loading
        current != collection -> CollectionPlaybackState.Idle
        player == PlayerState.PLAYING || player == PlayerState.BUFFERING -> CollectionPlaybackState.Playing
        else -> CollectionPlaybackState.Paused
    }

/**
 * The one place that decides what a collection's play button does (Koin single): play it, or pause and
 * resume it when it is already in the player. Every card, header and carousel goes through it, so Pause
 * always means pause.
 */
class CollectionPlayback(
    private val queue: AudioPlayerQueue,
    private val player: AudioPlayerInterface,
    private val remote: RemotePlaybackController,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    fun state(collection: QueueCollectionEntry): Flow<CollectionPlaybackState> =
        combine(
            queue.currentCollectionEntryFlow,
            player.playerStateFlow,
            remote.busyCollections,
        ) { current, playerState, busy ->
            collectionPlaybackState(collection, current, playerState, isLoading = collection.playKey() in busy)
        }.distinctUntilChanged()

    fun currentState(collection: QueueCollectionEntry): CollectionPlaybackState =
        collectionPlaybackState(
            collection,
            queue.currentCollectionEntryFlow.value,
            player.playerStateFlow.value,
            isLoading = collection.playKey() in remote.busyCollections.value,
        )

    /** Plays, pauses or resumes an online [collection]. [title] labels the "play on" picker; the liked songs have their own. */
    fun toggle(
        collection: QueueCollectionEntry,
        title: String,
    ) = toggle(collection) {
        val label = if (collection == QueueCollectionEntry.SavedTracks) getString(Res.string.media_liked_tracks) else title
        remote.requestCollectionPlay(collection.remoteType(), collection.id, label)
    }

    /** Same for a collection the caller loads itself (on-device playlists and albums). */
    fun toggle(
        collection: QueueCollectionEntry,
        play: suspend () -> Unit,
    ) {
        when (currentState(collection)) {
            CollectionPlaybackState.Loading -> {
                Unit
            }

            CollectionPlaybackState.Playing -> {
                scope.launch { player.pause() }
            }

            CollectionPlaybackState.Paused -> {
                scope.launch {
                    // A queue that played to its end has nothing to resume: start it over.
                    if (player.playerStateFlow.value == PlayerState.COMPLETED) queue.jumpTo(0) else player.play()
                }
            }

            CollectionPlaybackState.Idle -> {
                scope.launch { play() }
            }
        }
    }

    private fun QueueCollectionEntry.playKey() = CollectionPlaybackKey(remoteType(), id, PlaybackDestinationAction.Play)

    private fun QueueCollectionEntry.remoteType(): RemoteCollectionType =
        when (this) {
            is QueueCollectionEntry.Playlist -> RemoteCollectionType.Playlist
            is QueueCollectionEntry.Album -> RemoteCollectionType.Album
            QueueCollectionEntry.SavedTracks -> RemoteCollectionType.SavedTracks
            QueueCollectionEntry.Jam -> error("A Jam room is never a recent collection")
        }
}
