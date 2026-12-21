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

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * A playlist in the portable form used by share links.
 *
 * Only the fields another Spotube install can resolve back into real tracks are kept: a metadata
 * plugin search matches [SharedPlaylistTrack.title] + [SharedPlaylistTrack.artists], and
 * [SharedPlaylistTrack.isrc] makes that match exact when the exporting plugin exposes one. Nothing
 * here points at a device, an account or a plugin id, so local playlists can be shared too.
 *
 * Field names are deliberately short: the whole document is base64url-encoded into a URL fragment.
 */
@Serializable
data class SharedPlaylist(
    @SerialName("n") val name: String,
    @SerialName("d") val description: String? = null,
    /** Optional display name of the person who shared it, prefilled from the logged-in user. */
    @SerialName("a") val author: String? = null,
    @SerialName("t") val tracks: List<SharedPlaylistTrack> = emptyList())

@Serializable
data class SharedPlaylistTrack(
    @SerialName("n") val title: String,
    @SerialName("a") val artists: List<String> = emptyList(),
    @SerialName("m") val durationMs: Long = 0,
    @SerialName("i") val isrc: String? = null)
