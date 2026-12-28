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

package org.spotube.spotube.core.history

import kotlinx.serialization.Serializable
import org.spotube.spotube.core.audioplayer.QueueCollectionEntry
import org.spotube.spotube.core.audioplayer.QueueEntry

/** A collection as the history shows it, without asking the network again. */
@Serializable
data class PlayedCollection(
    val collection: QueueCollectionEntry,
    /** Empty for the liked songs, whose name is the app's own text. */
    val title: String,
    /** The artists of an album or the owner of a playlist. */
    val subtitle: String? = null,
    /** Null for on-device collections: their covers are looked up in the local library when shown. */
    val artworkUrl: String? = null,
    val isLocal: Boolean = false,
    /** The metadata plugin it came from; its id means nothing to another one. Null for on-device collections. */
    val pluginId: String? = null,
    val playedAtEpochMs: Long = 0,
) {
    fun isSameAs(other: PlayedCollection): Boolean = collection == other.collection && isLocal == other.isLocal && pluginId == other.pluginId
}

@Serializable
data class PlayedTrack(
    val entry: QueueEntry,
    val pluginId: String? = null,
    val playedAtEpochMs: Long = 0,
) {
    val key: String
        get() =
            when (entry) {
                is QueueEntry.StreamingTrack -> "${pluginId.orEmpty()}:${entry.track.id}"
                is QueueEntry.LocalTrack -> entry.url
            }
}

/** Both lists are newest first, each entry once. */
@Serializable
data class ListeningHistory(
    val tracks: List<PlayedTrack> = emptyList(),
    val collections: List<PlayedCollection> = emptyList(),
) {
    val isEmpty: Boolean get() = tracks.isEmpty() && collections.isEmpty()

    fun withPlay(
        track: PlayedTrack,
        collection: PlayedCollection?,
    ): ListeningHistory =
        ListeningHistory(
            tracks = (listOf(track) + tracks.filterNot { it.key == track.key }).take(MAX_TRACKS),
            collections =
                if (collection == null) {
                    collections
                } else {
                    (listOf(collection) + collections.filterNot { it.isSameAs(collection) }).take(MAX_COLLECTIONS)
                },
        )

    companion object {
        const val MAX_TRACKS = 200
        const val MAX_COLLECTIONS = 50
    }
}

/**
 * The entry without what is only good for this playback: the proxy URL of a streamed track and who added it.
 * Cover bytes are never serialized, but would stay in memory.
 */
internal fun QueueEntry.forHistory(): QueueEntry =
    when (this) {
        is QueueEntry.StreamingTrack -> {
            copy(
                url = "",
                addedBy = "",
                track = track.copy(album = track.album?.copy(description = null, genres = emptyList())),
            )
        }

        is QueueEntry.LocalTrack -> {
            copy(coverBytes = null, addedBy = "")
        }
    }
