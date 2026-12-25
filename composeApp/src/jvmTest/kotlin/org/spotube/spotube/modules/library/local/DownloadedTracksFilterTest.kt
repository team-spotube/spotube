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

package org.spotube.spotube.modules.library.local

import org.spotube.spotube.modules.library.local_tracks.media.LocalMediaFolder
import org.spotube.spotube.modules.library.local_tracks.media.LocalMediaTrack
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DownloadedTracksFilterTest {
    private val externalRoot = "/storage/emulated/0"
    private val downloadRoots = listOf(
        "/storage/emulated/0/Download/Spotube",
        "/data/user/0/org.spotube.spotube/files/downloads"
    )

    private fun track(
        path: String,
        name: String,
        artists: List<String> = emptyList(),
        album: String? = null,
        browserPath: String? = null
    ) = LocalMediaTrack(
        path = path,
        name = name,
        artists = artists,
        durationMs = 180_000,
        album = album,
        browserPath = browserPath
    )

    @Test
    fun matchesPublicDownloadSpotubeTracksFromMediaStoreIncludingSubfolders() {
        val folders = listOf(
            LocalMediaFolder(
                path = "Download/Spotube/",
                name = "Spotube",
                tracks = listOf(
                    // MediaStore row with DATA/browserPath present
                    track(
                        path = "content://media/external/audio/media/1",
                        name = "Zeta",
                        browserPath = "/storage/emulated/0/Download/Spotube/Zeta.m4a"
                    ),
                    // MediaStore row without DATA/browserPath (scoped storage)
                    track(
                        path = "content://media/external/audio/media/2",
                        name = "Alpha",
                        browserPath = null
                    )
                )
            ),
            LocalMediaFolder(
                path = "Download/Spotube/Albums/",
                name = "Albums",
                tracks = listOf(
                    track(
                        path = "content://media/external/audio/media/3",
                        name = "Middle",
                        browserPath = "/storage/emulated/0/Download/Spotube/Albums/Middle.m4a"
                    )
                )
            )
        )

        val downloaded = filterDownloadedTracks(folders, downloadRoots, externalRoot)
        assertEquals(listOf("Alpha", "Middle", "Zeta"), downloaded.map { it.name })
    }

    @Test
    fun excludesNonSpotubeDownloadFoldersAndPrefixCollisions() {
        val folders = listOf(
            LocalMediaFolder(
                path = "Download/",
                name = "Download",
                tracks = listOf(
                    track(
                        path = "content://media/external/audio/media/10",
                        name = "Other Download",
                        browserPath = "/storage/emulated/0/Download/other.mp3"
                    )
                )
            ),
            LocalMediaFolder(
                path = "Download/SpotubeExtra/",
                name = "SpotubeExtra",
                tracks = listOf(
                    track(
                        path = "content://media/external/audio/media/11",
                        name = "Prefix Collision",
                        browserPath = "/storage/emulated/0/Download/SpotubeExtra/song.mp3"
                    )
                )
            ),
            LocalMediaFolder(
                path = "Music/",
                name = "Music",
                tracks = listOf(
                    track(
                        path = "content://media/external/audio/media/12",
                        name = "Regular Music",
                        browserPath = "/storage/emulated/0/Music/song.mp3"
                    )
                )
            )
        )

        val downloaded = filterDownloadedTracks(folders, downloadRoots, externalRoot)
        assertTrue(downloaded.isEmpty())
    }

    @Test
    fun matchesPrivateDownloadsAndDeduplicatesPhysicalFiles() {
        val folders = listOf(
            LocalMediaFolder(
                path = "/data/user/0/org.spotube.spotube/files/downloads/",
                name = "downloads",
                tracks = listOf(
                    track(
                        path = "/data/user/0/org.spotube.spotube/files/downloads/Private.m4a",
                        name = "Private"
                    )
                )
            ),
            LocalMediaFolder(
                path = "Download/Spotube/",
                name = "Spotube",
                tracks = listOf(
                    track(
                        path = "content://media/external/audio/media/20",
                        name = "Public",
                        browserPath = "/storage/emulated/0/Download/Spotube/Public.m4a"
                    ),
                    track(
                        path = "/storage/emulated/0/Download/Spotube/Public.m4a",
                        name = "Public",
                        browserPath = "/storage/emulated/0/Download/Spotube/Public.m4a"
                    )
                )
            )
        )

        val downloaded = filterDownloadedTracks(folders, downloadRoots, externalRoot)
        assertEquals(listOf("Private", "Public"), downloaded.map { it.name })
    }

    @Test
    fun searchLocalTracksMatchesTitleArtistAndAlbumCaseInsensitively() {
        val tracks = listOf(
            track("1", name = "Bohemian Rhapsody", artists = listOf("Queen"), album = "A Night at the Opera"),
            track("2", name = "Imagine", artists = listOf("John Lennon"), album = "Imagine"),
            track("3", name = "Killer Queen", artists = listOf("Queen"), album = "Sheer Heart Attack")
        )

        assertEquals(listOf("Bohemian Rhapsody", "Killer Queen"), searchLocalTracks(tracks, "queen").map { it.name })
        assertEquals(listOf("Bohemian Rhapsody"), searchLocalTracks(tracks, "OPERA").map { it.name })
        assertEquals(listOf("Imagine"), searchLocalTracks(tracks, "lennon").map { it.name })
        assertTrue(searchLocalTracks(tracks, "   ").isEmpty())
    }
}
