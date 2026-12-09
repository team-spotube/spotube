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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.spotube.plugin_interfaces.plugin_apis.metadata.playlist.MetadataPlaylist
import org.spotube.plugin_interfaces.plugin_apis.metadata.user.MetadataUser

class PlaylistCollaborationTest {
    private fun playlist(
        ownerId: String? = "user-1",
        isCollaborating: Boolean? = null
    ) = MetadataPlaylist(
        id = "playlist-1",
        title = "Mix",
        description = null,
        thumbnails = emptyList(),
        trackCount = 0,
        externalUri = null,
        owner = ownerId?.let {
            MetadataUser(
                id = it,
                username = it,
                displayName = null,
                thumbnails = emptyList(),
                externalUri = null)
        },
        isCollaborating = isCollaborating)

    @Test
    fun ownerCanAlwaysAddTracks() {
        assertTrue(canAddTracksToPlaylist(playlist(ownerId = "user-1"), "user-1"))
        assertTrue(
            canAddTracksToPlaylist(
                playlist(ownerId = "user-1", isCollaborating = false), "user-1"))
    }

    @Test
    fun collaboratorsCanAddTracksToCollaborativePlaylists() {
        assertTrue(
            canAddTracksToPlaylist(
                playlist(ownerId = "user-2", isCollaborating = true), "user-1"))
    }

    @Test
    fun foreignNonCollaborativePlaylistRejectsAdds() {
        assertFalse(
            canAddTracksToPlaylist(
                playlist(ownerId = "user-2", isCollaborating = false), "user-1"))
        // Unreported flags mean "not known to be collaborative", never a silent yes.
        assertFalse(canAddTracksToPlaylist(playlist(ownerId = "user-2"), "user-1"))
    }

    @Test
    fun signedOutUserCannotAddTracks() {
        assertFalse(
            canAddTracksToPlaylist(
                playlist(ownerId = "user-2", isCollaborating = true), null))
        assertFalse(canAddTracksToPlaylist(playlist(ownerId = null, isCollaborating = true), null))
    }

    @Test
    fun ownerlessCollaborativePlaylistIsOpenToSignedInUsers() {
        assertTrue(
            canAddTracksToPlaylist(
                playlist(ownerId = null, isCollaborating = true), "user-1"))
    }

    @Test
    fun creatingSendsTheSwitchValues() {
        assertEquals(
            true,
            submittedPlaylistFlag(
                initialValue = null, switchValue = true, changed = false, editing = false))
        assertEquals(
            false,
            submittedPlaylistFlag(
                initialValue = null, switchValue = false, changed = false, editing = false))
    }

    @Test
    fun editingUntouchedKeepsTheReportedValues() {
        assertEquals(
            true,
            submittedPlaylistFlag(
                initialValue = true, switchValue = true, changed = false, editing = true))
        assertEquals(
            false,
            submittedPlaylistFlag(
                initialValue = false, switchValue = false, changed = false, editing = true))
    }

    @Test
    fun editingUnreportedFlagStaysUnchanged() {
        // The plugin never told us the value: submitting must not guess one.
        assertNull(
            submittedPlaylistFlag(
                initialValue = null, switchValue = false, changed = false, editing = true))
        assertNull(
            submittedPlaylistFlag(
                initialValue = null, switchValue = true, changed = false, editing = true))
    }

    @Test
    fun editingSendsOnlyAFlagTheUserFlipped() {
        assertEquals(
            true,
            submittedPlaylistFlag(
                initialValue = null, switchValue = true, changed = true, editing = true))
        assertEquals(
            false,
            submittedPlaylistFlag(
                initialValue = true, switchValue = false, changed = true, editing = true))
    }
}
