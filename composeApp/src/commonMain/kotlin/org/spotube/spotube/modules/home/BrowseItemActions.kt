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

package org.spotube.spotube.modules.home

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseItem
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.QueueCollectionEntry
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.core.playback.CollectionPlayback
import org.spotube.spotube.core.playback.CollectionPlaybackState
import org.spotube.spotube.core.playback.PlayerController
import org.spotube.spotube.core.playback.PlayerEvent
import org.spotube.spotube.core.playback.TrackActionHandler
import org.spotube.spotube.core.playback.isTrack
import org.spotube.spotube.core.ui.image.artworkModel
import org.spotube.spotube.core.ui.image.asArtworkModel

/** An item with what its play button shows. */
data class FeaturedItem(
    val item: MetadataBrowseItem,
    val playback: CollectionPlaybackState = CollectionPlaybackState.Idle,
)

/** Playing and opening whatever a browse page or a search offers. */
interface BrowseItemActions {
    fun playback(item: MetadataBrowseItem): Flow<CollectionPlaybackState>

    /** Plays, pauses or resumes; nothing for artists and users. */
    fun togglePlay(item: MetadataBrowseItem)

    /** Goes to the item's page. A track has none, so it plays. */
    fun open(item: MetadataBrowseItem)
}

class DefaultBrowseItemActions(
    private val collections: CollectionPlayback,
    private val trackActions: TrackActionHandler,
    private val playerController: PlayerController,
    private val queue: AudioPlayerQueue,
    private val player: AudioPlayerInterface,
    private val navigation: NavigationCommands,
) : BrowseItemActions {
    override fun playback(item: MetadataBrowseItem): Flow<CollectionPlaybackState> =
        when (item) {
            is MetadataBrowseItem.Track -> {
                combine(queue.currentQueueEntryFlow, player.playerStateFlow) { current, state ->
                    trackPlaybackState(item.data, current, state)
                }.distinctUntilChanged()
            }

            else -> {
                item.collection()?.let(collections::state) ?: flowOf(CollectionPlaybackState.Idle)
            }
        }

    override fun togglePlay(item: MetadataBrowseItem) {
        if (item is MetadataBrowseItem.Track) {
            val state = trackPlaybackState(item.data, queue.currentQueueEntryFlow.value, player.playerStateFlow.value)
            if (state.isCurrent) playerController.onEvent(PlayerEvent.TogglePlay) else trackActions.play(item.data)
            return
        }
        val collection = item.collection() ?: return
        collections.toggle(collection, item.title)
    }

    override fun open(item: MetadataBrowseItem) {
        when (item) {
            is MetadataBrowseItem.Album -> navigation.navigateTo(Routes.Album(item.data.id))
            is MetadataBrowseItem.Playlist -> navigation.navigateTo(Routes.Playlist(item.data.id))
            is MetadataBrowseItem.Artist -> navigation.navigateTo(Routes.Artist(item.data.id))
            is MetadataBrowseItem.Track -> togglePlay(item)
            is MetadataBrowseItem.User -> Unit
        }
    }

    private fun MetadataBrowseItem.collection(): QueueCollectionEntry? =
        when (this) {
            is MetadataBrowseItem.Album -> QueueCollectionEntry.Album(data.id)
            is MetadataBrowseItem.Playlist -> QueueCollectionEntry.Playlist(data.id)
            else -> null
        }
}

internal fun trackPlaybackState(
    track: MetadataTrack,
    current: QueueEntry?,
    player: PlayerState,
): CollectionPlaybackState =
    when {
        current?.isTrack(track) != true -> CollectionPlaybackState.Idle
        player == PlayerState.PLAYING || player == PlayerState.BUFFERING -> CollectionPlaybackState.Playing
        else -> CollectionPlaybackState.Paused
    }

val MetadataBrowseItem.title: String
    get() =
        when (this) {
            is MetadataBrowseItem.Album -> data.title
            is MetadataBrowseItem.Artist -> data.name
            is MetadataBrowseItem.Playlist -> data.title
            is MetadataBrowseItem.Track -> data.title
            is MetadataBrowseItem.User -> data.displayName ?: data.username
        }

/** Unique among mixed kinds, whose ids may coincide. */
val MetadataBrowseItem.key: String
    get() =
        when (this) {
            is MetadataBrowseItem.Album -> "album:${data.id}"
            is MetadataBrowseItem.Artist -> "artist:${data.id}"
            is MetadataBrowseItem.Playlist -> "playlist:${data.id}"
            is MetadataBrowseItem.Track -> "track:${data.id}"
            is MetadataBrowseItem.User -> "user:${data.id}"
        }

internal fun MetadataBrowseItem.artwork(): Any? =
    when (this) {
        is MetadataBrowseItem.Album -> data.thumbnails.asArtworkModel()
        is MetadataBrowseItem.Artist -> data.thumbnails.asArtworkModel()
        is MetadataBrowseItem.Playlist -> data.thumbnails.asArtworkModel()
        is MetadataBrowseItem.Track -> data.artworkModel()
        is MetadataBrowseItem.User -> data.thumbnails.asArtworkModel()
    }
