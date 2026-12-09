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

package org.spotube.spotube.modules.library.playlist

import org.spotube.plugin_interfaces.plugin_apis.metadata.playlist.MetadataPlaylist

/**
 * Whether [userId] may add tracks to [playlist]. Owners always can, and collaborative playlists
 * are open to any signed-in user; the metadata plugin still enforces the real permission. A
 * plugin that doesn't report the flag (`null`) means "not known to be collaborative".
 */
internal fun canAddTracksToPlaylist(playlist: MetadataPlaylist, userId: String?): Boolean {
    if (userId == null) return false
    return playlist.owner?.id == userId || playlist.isCollaborating == true
}

/**
 * The public/collaborative flag to send on submit. When editing, a flag the plugin didn't report
 * ([initialValue] is `null`) and the user didn't flip stays `null`, asking the plugin to leave it
 * unchanged; otherwise the switch's value is sent. Creating always sends the switch's value.
 */
internal fun submittedPlaylistFlag(
    initialValue: Boolean?,
    switchValue: Boolean,
    changed: Boolean,
    editing: Boolean
): Boolean? {
    return if (editing && !changed) initialValue else switchValue
}
