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

import org.spotube.spotube.core.share.playlist.SharedPlaylist

/**
 * How many tracks an import will look up. Each one is a metadata-plugin search, so importing a
 * full 300-track link would hammer the plugin's rate limit; the rest are reported as skipped.
 */
const val MAX_PLAYLIST_IMPORT_TRACKS = 100

sealed interface PlaylistImportUiState {
    /** Waiting for a link/code; [error] explains why the last attempt failed. */
    data class Input(val error: String? = null) : PlaylistImportUiState

    /** A link was decoded; the user can review it before creating the playlist. */
    data class Preview(
        val playlist: SharedPlaylist,
        val error: String? = null) : PlaylistImportUiState

    data class Importing(val current: Int, val total: Int) : PlaylistImportUiState

    data class Done(val found: Int, val total: Int) : PlaylistImportUiState
}
