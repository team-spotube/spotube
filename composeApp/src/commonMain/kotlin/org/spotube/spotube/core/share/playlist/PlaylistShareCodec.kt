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

package org.spotube.spotube.core.share.playlist

import kotlinx.serialization.json.Json
import okio.Buffer
import okio.GzipSink
import okio.GzipSource
import kotlin.io.encoding.Base64

/** Hard ceiling for a link the app is willing to generate or accept. */
const val MAX_PLAYLIST_SHARE_LINK_LENGTH = 64_000

/** A shared playlist never carries more tracks than this; the rest are dropped with a warning. */
const val MAX_SHARED_PLAYLIST_TRACKS = 300

private const val MAX_SHARED_NAME_LENGTH = 120
private const val MAX_SHARED_DESCRIPTION_LENGTH = 1_000
private const val MAX_SHARED_AUTHOR_LENGTH = 80
private const val MAX_SHARED_TRACK_TITLE_LENGTH = 200
private const val MAX_SHARED_ARTIST_LENGTH = 100
private const val MAX_SHARED_TRACK_ARTISTS = 8
private const val MAX_DECOMPRESSED_BYTES = 1_000_000L
private const val GZIP_CHUNK = 8_192L

/** Links point at the public site; the payload lives in the fragment, which browsers never send. */
const val PLAYLIST_SHARE_LINK_PREFIX = "https://spotube.org/#p="

private const val FRAGMENT_MARKER = "#p="
private const val PAYLOAD_VERSION = "1"

data class EncodedPlaylistShare(
    val link: String,
    val includedTracks: Int,
    val droppedTracks: Int)

/**
 * Encodes a [SharedPlaylist] into a self-contained link and back.
 *
 * The document is gzipped, base64url-encoded (no padding) and carried in the URL fragment, so no
 * server ever sees it. Everything decoded here is untrusted input: every field is length-capped,
 * the encoded form is capped before decoding and the decompressed size is bounded while reading.
 */
object PlaylistShareCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }
    private val base64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

    sealed interface DecodeResult {
        data class Success(val playlist: SharedPlaylist) : DecodeResult
        data class Failure(val reason: Reason) : DecodeResult
    }

    enum class Reason {
        /** Nothing pasted. */
        Empty,
        /** The text is too long to be a share link. */
        TooLong,
        /** The text does not look like a Spotube playlist share link/code. */
        NotShareLink,
        /** The payload is damaged, truncated or from an unsupported version. */
        Corrupted,
        /** The playlist decoded but carries no usable track. */
        NoTracks
    }

    /**
     * Encodes [playlist], dropping trailing tracks until the link fits [MAX_PLAYLIST_SHARE_LINK_LENGTH].
     *
     * @throws IllegalArgumentException when the playlist has no usable track.
     */
    fun encode(playlist: SharedPlaylist): EncodedPlaylistShare {
        val sanitized = playlist.sanitized()
        require(sanitized.tracks.isNotEmpty()) { "A shared playlist needs at least one track" }

        val total = sanitized.tracks.size
        var tracks = sanitized.tracks.take(MAX_SHARED_PLAYLIST_TRACKS)
        while (true) {
            val candidate = sanitized.copy(tracks = tracks)
            val code = PAYLOAD_VERSION + base64.encode(
                gzip(json.encodeToString(SharedPlaylist.serializer(), candidate).encodeToByteArray()))
            if (PLAYLIST_SHARE_LINK_PREFIX.length + code.length <= MAX_PLAYLIST_SHARE_LINK_LENGTH) {
                return EncodedPlaylistShare(
                    link = PLAYLIST_SHARE_LINK_PREFIX + code,
                    includedTracks = tracks.size,
                    droppedTracks = total - tracks.size)
            }
            // Trim 10% (at least one) and try again; a single huge title still fits comfortably.
            tracks = tracks.dropLast((tracks.size / 10).coerceAtLeast(1))
            require(tracks.isNotEmpty()) { "Playlist is too large to share" }
        }
    }

    /** Accepts a full link, a `#p=...` fragment or the bare code. */
    fun decode(input: String): DecodeResult {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return DecodeResult.Failure(Reason.Empty)
        if (trimmed.length > MAX_PLAYLIST_SHARE_LINK_LENGTH) return DecodeResult.Failure(Reason.TooLong)

        val marker = trimmed.lastIndexOf(FRAGMENT_MARKER)
        val raw = if (marker >= 0) trimmed.substring(marker + FRAGMENT_MARKER.length) else trimmed
        val code = raw.filterNot { it.isWhitespace() }
        if (code.isEmpty()) return DecodeResult.Failure(Reason.Empty)
        if (!code.startsWith(PAYLOAD_VERSION)) return DecodeResult.Failure(Reason.NotShareLink)

        val bytes = runCatching { base64.decode(code.substring(1)) }.getOrNull()
            ?: return DecodeResult.Failure(Reason.Corrupted)
        val document = runCatching { gunzip(bytes) }.getOrNull()
            ?: return DecodeResult.Failure(Reason.Corrupted)
        val decoded = runCatching {
            json.decodeFromString(SharedPlaylist.serializer(), document.decodeToString())
        }.getOrNull() ?: return DecodeResult.Failure(Reason.Corrupted)

        val playlist = decoded.sanitized()
        if (playlist.tracks.isEmpty()) return DecodeResult.Failure(Reason.NoTracks)
        return DecodeResult.Success(playlist)
    }

    private fun gzip(input: ByteArray): ByteArray {
        val output = Buffer()
        val sink = GzipSink(output)
        try {
            val data = Buffer().write(input)
            sink.write(data, data.size)
        } finally {
            sink.close()
        }
        return output.readByteArray()
    }

    /** Reads at most [MAX_DECOMPRESSED_BYTES]; anything larger is rejected instead of materialized. */
    private fun gunzip(input: ByteArray): ByteArray {
        val source = GzipSource(Buffer().write(input))
        try {
            val output = Buffer()
            while (true) {
                val read = source.read(output, GZIP_CHUNK)
                if (read == -1L) break
                if (output.size > MAX_DECOMPRESSED_BYTES) {
                    throw IllegalArgumentException("decompressed payload too large")
                }
            }
            return output.readByteArray()
        } finally {
            source.close()
        }
    }
}

private fun SharedPlaylist.sanitized(): SharedPlaylist = copy(
    name = name.trim().take(MAX_SHARED_NAME_LENGTH),
    description = description?.trim()?.take(MAX_SHARED_DESCRIPTION_LENGTH)?.takeIf { it.isNotEmpty() },
    author = author?.trim()?.take(MAX_SHARED_AUTHOR_LENGTH)?.takeIf { it.isNotEmpty() },
    tracks = tracks.asSequence()
        .map { it.sanitized() }
        .filter { it.title.isNotEmpty() }
        .take(MAX_SHARED_PLAYLIST_TRACKS)
        .toList())

private fun SharedPlaylistTrack.sanitized() = SharedPlaylistTrack(
    title = title.trim().take(MAX_SHARED_TRACK_TITLE_LENGTH),
    artists = artists.asSequence()
        .map { it.trim().take(MAX_SHARED_ARTIST_LENGTH) }
        .filter { it.isNotEmpty() }
        .distinct()
        .take(MAX_SHARED_TRACK_ARTISTS)
        .toList(),
    durationMs = durationMs.coerceIn(0, 24 * 60 * 60 * 1_000L),
    isrc = isrc?.trim()?.take(20)?.takeIf { it.isNotEmpty() }?.uppercase())
