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

package org.spotube.plugin_interfaces.plugin_apis.metadata.playlist

import org.spotube.plugin_interfaces.plugin_apis.metadata.common.Thumbnail
import org.spotube.plugin_interfaces.plugin_apis.metadata.user.MetadataUser
import kotlinx.serialization.Serializable

@Serializable
data class MetadataPlaylist (
    val id: String,
    val title: String,
    val description: String?,
    val thumbnails: List<Thumbnail>,
    val trackCount: Int,
    val externalUri: String?,
    val owner: MetadataUser?,
    /** Whether anyone can find this playlist. `null` when the plugin doesn't report it. */
    val isPublic: Boolean? = null,
    /**
     * Whether people other than the owner can add tracks. `null` when the plugin doesn't report
     * it, in which case the app must not overwrite the plugin's value when editing a playlist.
     */
    val isCollaborating: Boolean? = null
)