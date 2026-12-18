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

package org.spotube.spotube.core.jam

import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.audioplayer.MediaItem
import org.spotube.spotube.core.audioplayer.QueueEntry
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Room payloads. The server only routes and retains them; their shape is owned here.
 *
 * - [JamQueue] (retained, host -> everyone): the room's shared song list.
 * - [JamCommand] (guest -> host): add songs to the list, remove songs from it.
 *
 * Playback is personal: nothing about what anyone is playing crosses the wire.
 */
@Serializable
data class JamQueue(
    val items: List<JamMediaItem>,
    /** Participant ids the host promoted: they can do what the host can. Retained with the list, so a new host inherits them. */
    val coHosts: List<String> = emptyList())

/** A request to the host, which owns the list and decides whether to apply it. */
@Serializable
sealed class JamCommand {
    /** Remove someone from the room (a host or co-host only; the host's app performs it). */
    @Serializable
    @SerialName("kick")
    data class Kick(val target: String, val ban: Boolean = false) : JamCommand()

    /** Make [target] a co-host, or take it back (a host or co-host only). */
    @Serializable
    @SerialName("cohost")
    data class SetCoHost(val target: String, val on: Boolean) : JamCommand()

    @Serializable
    @SerialName("add")
    data class Add(val items: List<JamMediaItem>) : JamCommand()

    @Serializable
    @SerialName("remove")
    data class Remove(val entryIds: List<String>) : JamCommand()
}

@Serializable
data class JamMediaItem(
    val url: String,
    val trackId: String = "",
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val coverUrl: String,
    val protocol: String,
    /** The participant who added it: the only one (besides the host) who can remove it. */
    val addedBy: String = "",
    /** Identifies this place in the room's list; assigned by the host. */
    val entryId: String = "") {
    /** Identifies the track across devices: the metadata id, or an opaque id for local files. */
    val key: String get() = trackId.ifBlank { url }

    /**
     * This item as received from another participant, made safe to load: streaming tracks
     * only (a peer's local file can't play here, and a URL would make this device fetch
     * whatever a peer chose), https covers only, and bounded text. Null if unusable.
     */
    fun sanitized(): JamMediaItem? {
        if (trackId.isBlank() || trackId.length > MAX_ID_LENGTH) return null
        return copy(
            url = "",
            title = title.take(MAX_TEXT_LENGTH),
            artist = artist.take(MAX_TEXT_LENGTH),
            album = album.take(MAX_TEXT_LENGTH),
            durationMs = durationMs.coerceAtLeast(0),
            coverUrl = coverUrl.takeIf { it.startsWith("https://") && it.length <= MAX_URL_LENGTH }.orEmpty(),
            protocol = protocol.take(MAX_ID_LENGTH),
            addedBy = addedBy.take(MAX_ID_LENGTH),
            entryId = entryId.take(MAX_ID_LENGTH))
    }

    /** Rough size on the wire, to keep the room's list under the server's frame limit. */
    val approxBytes: Int
        get() = 160 + trackId.length + title.length + artist.length + album.length +
            coverUrl.length + protocol.length + addedBy.length + entryId.length

    companion object {
        private const val MAX_ID_LENGTH = 200
        private const val MAX_TEXT_LENGTH = 300
        private const val MAX_URL_LENGTH = 2048

        /** The cross-device key of a local file at [path], which doesn't reveal the path. */
        fun localTrackKey(path: String): String = "local:" + path.hashCode().toUInt().toString(16)

        fun fromQueueEntry(entry: QueueEntry): JamMediaItem = when (entry) {
            is QueueEntry.StreamingTrack -> JamMediaItem(
                url = "",
                trackId = entry.track.id,
                title = entry.track.title,
                artist = entry.track.artists.joinToString(", ") { it.name },
                album = entry.track.album?.title.orEmpty(),
                durationMs = entry.track.durationMs,
                coverUrl = entry.track.thumbnails?.maxByOrNull { it.width * it.height }?.url
                    ?: entry.track.album?.thumbnails?.maxByOrNull { it.width * it.height }?.url
                    .orEmpty(),
                protocol = entry.protocol.name,
                addedBy = entry.addedBy)

            // Only an opaque id: the path would show the host's folders (and user name) to everyone.
            is QueueEntry.LocalTrack -> JamMediaItem(
                url = localTrackKey(entry.url),
                trackId = "",
                title = entry.name,
                artist = entry.artists.joinToString(", "),
                album = entry.album.orEmpty(),
                durationMs = entry.duration,
                coverUrl = "",
                protocol = "PROGRESSIVE",
                addedBy = entry.addedBy)
        }

        fun fromTrack(track: MetadataTrack): JamMediaItem = JamMediaItem(
            url = "",
            trackId = track.id,
            title = track.title,
            artist = track.artists.joinToString(", ") { it.name },
            album = track.album?.title.orEmpty(),
            durationMs = track.durationMs,
            coverUrl = track.thumbnails?.maxByOrNull { it.width * it.height }?.url
                ?: track.album?.thumbnails?.maxByOrNull { it.width * it.height }?.url
                .orEmpty(),
            protocol = "PROGRESSIVE")

        fun fromMediaItem(item: MediaItem): JamMediaItem = JamMediaItem(
            url = item.url,
            title = item.title,
            artist = item.artist,
            album = item.album,
            durationMs = item.duration.inWholeMilliseconds,
            coverUrl = item.coverURL,
            protocol = item.protocol.name)

        fun toMediaItem(item: JamMediaItem): MediaItem = MediaItem(
            title = item.title,
            artist = item.artist,
            album = item.album,
            duration = kotlin.time.Duration.parse("${item.durationMs}ms"),
            coverURL = item.coverUrl,
            url = item.url,
            protocol = org.spotube.plugin_interfaces.plugin_apis.audio.StreamProtocol
                .valueOf(item.protocol.ifBlank { "PROGRESSIVE" }))
    }
}

@Serializable
data class JamParticipant(
    val id: String,
    val displayName: String,
    val isHost: Boolean)

@Serializable
enum class JamRole {
    Host,
    Guest,
}
