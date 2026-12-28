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

import org.spotube.spotube.core.paths.Paths
import org.spotube.spotube.modules.library.local_tracks.media.LocalMediaFolder
import org.spotube.spotube.modules.library.local_tracks.media.LocalMediaTrack
import org.spotube.spotube.modules.settings.UserSettings
import org.spotube.spotube.modules.settings.downloadFolderPath

/**
 * Every directory Spotube downloads tracks into (the active setting plus both the public
 * `Download/Spotube` and private app download locations so switching locations doesn't hide
 * previously downloaded tracks).
 */
fun spotubeDownloadRoots(settings: UserSettings, paths: Paths): List<String> = listOf(
    settings.downloadFolderPath(paths),
    paths.getUserDownloadsDirPath(),
    "${paths.getApplicationDataDirPath()}/downloads",
    "${paths.getApplicationCacheDirPath()}/downloads"
).map { it.trim() }
    .filter { it.isNotBlank() }
    .distinct()

/**
 * Returns every distinct [LocalMediaTrack] stored inside any of [downloadRoots] (including
 * subfolders), sorted alphabetically by track name.
 *
 * When [externalStorageRoot] is provided (e.g. `/storage/emulated/0` on Android), absolute
 * roots under it also match MediaStore relative folder paths such as `Download/Spotube/`.
 */
fun filterDownloadedTracks(
    folders: List<LocalMediaFolder>,
    downloadRoots: List<String>,
    externalStorageRoot: String? = null
): List<LocalMediaTrack> {
    val normalizedRoots = buildNormalizedDownloadRoots(downloadRoots, externalStorageRoot)
    if (normalizedRoots.isEmpty()) return emptyList()

    val matched = buildList {
        for (folder in folders) {
            val folderMatches = matchesAnyRoot(folder.path, normalizedRoots)
            for (track in folder.tracks) {
                if (folderMatches ||
                    track.browserPath?.let { matchesAnyRoot(it, normalizedRoots) } == true ||
                    matchesAnyRoot(track.path, normalizedRoots)
                ) {
                    add(track)
                }
            }
        }
    }

    return distinctLocalFiles(matched).sortedBy { it.name.lowercase() }
}

/** Filters [tracks] by case-insensitive substring match on title, artist, or album. */
fun searchLocalTracks(tracks: List<LocalMediaTrack>, query: String): List<LocalMediaTrack> {
    val needle = query.trim().lowercase()
    if (needle.isEmpty()) return emptyList()
    return tracks.filter { track ->
        track.name.lowercase().contains(needle) ||
            track.artists.any { it.lowercase().contains(needle) } ||
            track.album?.lowercase()?.contains(needle) == true
    }.sortedBy { it.name.lowercase() }
}

private fun buildNormalizedDownloadRoots(
    downloadRoots: List<String>,
    externalStorageRoot: String?
): List<String> {
    val normalizedExternal = externalStorageRoot
        ?.let(::normalizePathForMatch)
        ?.takeIf { it.isNotEmpty() }

    return buildSet {
        for (raw in downloadRoots) {
            val normalized = normalizePathForMatch(raw)
            if (normalized.isEmpty()) continue
            add(normalized)
            if (normalizedExternal != null && normalized.startsWith("$normalizedExternal/")) {
                val relative = normalized.removePrefix("$normalizedExternal/")
                if (relative.isNotEmpty()) add(relative)
            }
        }
    }.toList()
}

private fun matchesAnyRoot(candidate: String, normalizedRoots: List<String>): Boolean {
    val normalized = normalizePathForMatch(candidate)
    if (normalized.isEmpty()) return false
    return normalizedRoots.any { root ->
        normalized == root || normalized.startsWith("$root/")
    }
}

private fun normalizePathForMatch(path: String): String =
    path.trim().replace('\\', '/').trimEnd('/').lowercase()
