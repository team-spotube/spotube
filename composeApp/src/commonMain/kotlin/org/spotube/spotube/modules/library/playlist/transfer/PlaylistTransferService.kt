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

package org.spotube.spotube.modules.library.playlist.transfer

import co.touchlab.kermit.Logger
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.startAccessingSecurityScopedResource
import io.github.vinceglb.filekit.stopAccessingSecurityScopedResource
import io.github.vinceglb.filekit.writeString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.Path.Companion.toPath
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationStrategy
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.modules.library.LibraryRepository
import org.spotube.spotube.modules.library.local.LocalMediaCollectionsRepository
import org.spotube.spotube.modules.library.local.LocalPlaylist
import org.spotube.spotube.modules.library.local.LocalPlaylistRepository
import org.spotube.spotube.modules.library.local.indexByReferencePath
import org.spotube.spotube.modules.library.local_tracks.media.LocalMediaTrack
import org.spotube.spotube.modules.library.playlist.LibraryPlaylistEntry
import org.spotube.spotube.modules.library.playlist.PlaylistFormSource
import org.spotube.spotube.modules.playlist.PlaylistRepository
import org.spotube.spotube.modules.search.SearchRepository

data class PlaylistImportResult(
    val playlistId: String?,
    val playlistName: String,
    val totalTracks: Int,
    val matchedTracks: Int,
    val isLocal: Boolean
)

data class ParsedImportItem(
    val format: PlaylistTransferFormat,
    val playlist: TransferPlaylist,
    val sourceDir: String? = null
)

data class BulkExportResult(
    val exportedCount: Int,
    val totalCount: Int
)

data class BulkImportResult(
    val importedPlaylists: Int,
    val matchedTracks: Int,
    val totalTracks: Int
)

class PlaylistTransferService(
    private val localPlaylistRepository: LocalPlaylistRepository,
    private val localCollections: LocalMediaCollectionsRepository,
    private val libraryRepository: LibraryRepository,
    private val playlistRepository: PlaylistRepository,
    private val searchRepository: SearchRepository
) {
    private val logger = Logger.withTag("PlaylistTransferService")

    fun exportLocalPlaylist(
        playlist: LocalPlaylist,
        format: PlaylistTransferFormat
    ): String {
        val byPath = localCollections.tracks.value.indexByReferencePath()
        val resolvedTracks = playlist.trackPaths.mapNotNull { path ->
            val track = byPath[path]
            if (track != null) {
                TransferTrack(
                    title = track.name,
                    artists = track.artists,
                    album = track.album,
                    durationMs = track.durationMs,
                    path = track.path
                )
            } else {
                TransferTrack(
                    title = path.substringAfterLast('/').substringAfterLast('\\').substringBeforeLast('.').ifBlank { path },
                    path = path
                )
            }
        }
        val transfer = TransferPlaylist(
            title = playlist.name,
            description = playlist.description,
            tracks = resolvedTracks
        )
        return PlaylistTransferCodec.encode(transfer, format)
    }

    fun exportOnlinePlaylist(
        title: String,
        description: String?,
        tracks: List<MetadataTrack>,
        format: PlaylistTransferFormat
    ): String {
        val transfer = TransferPlaylist(
            title = title,
            description = description,
            tracks = tracks.map { t ->
                TransferTrack(
                    title = t.title,
                    artists = t.artists.map { it.name },
                    album = t.album?.title,
                    durationMs = t.durationMs,
                    isrc = t.isrcCode,
                    uri = t.externalUri
                )
            }
        )
        return PlaylistTransferCodec.encode(transfer, format)
    }

    fun parseFile(bytes: ByteArray, fileName: String?): Pair<PlaylistTransferFormat, TransferPlaylist> =
        PlaylistTransferCodec.decode(bytes.decodeToString(), fileName)

    suspend fun importAsLocalPlaylist(
        playlist: TransferPlaylist,
        sourceDir: String? = null
    ): PlaylistImportResult = withContext(Dispatchers.Default) {
        val indexed = localCollections.tracks.value
        val byPath = indexed.associateBy { normalizePath(it.path) }
        val byFileName = indexed.groupBy { fileNameKey(it.path) }
        val byTitle = indexed.groupBy { normalizeText(it.name) }

        val matchedPaths = LinkedHashSet<String>()
        for (track in playlist.tracks) {
            val match = matchLocalTrack(track, sourceDir, byPath, byFileName, byTitle)
            if (match != null) {
                matchedPaths += match.path
            }
        }

        val created = localPlaylistRepository.create(
            name = playlist.title.ifBlank { "Imported Playlist" },
            description = playlist.description,
            coverBase64 = null,
            trackPaths = matchedPaths.toList()
        )
        PlaylistImportResult(
            playlistId = created.id,
            playlistName = created.name,
            totalTracks = playlist.tracks.size,
            matchedTracks = matchedPaths.size,
            isLocal = true
        )
    }

    suspend fun importAsOnlinePlaylist(
        playlist: TransferPlaylist,
        isPublic: Boolean = true
    ): PlaylistImportResult {
        val matchedIds = LinkedHashSet<String>()
        for (track in playlist.tracks) {
            val matched = matchOnlineTrack(track)
            if (matched != null) {
                matchedIds += matched.id
            }
        }
        val created = libraryRepository.createPlaylist(
            name = playlist.title.ifBlank { "Imported Playlist" },
            description = playlist.description,
            isPublic = isPublic,
            isCollaborating = false,
            imageBase64 = "",
            trackIds = matchedIds.toList()
        )
        return PlaylistImportResult(
            playlistId = created?.id,
            playlistName = created?.title ?: playlist.title,
            totalTracks = playlist.tracks.size,
            matchedTracks = matchedIds.size,
            isLocal = false
        )
    }

    suspend fun fetchAllOnlinePlaylistTracks(playlistId: String): List<MetadataTrack> {
        val allTracks = mutableListOf<MetadataTrack>()
        var pagination: PaginationStrategy? = null
        var pages = 0
        while (pages < 100) {
            val page = playlistRepository.getPlaylistTracks(playlistId, pagination) ?: break
            allTracks += page.items
            pagination = page.nextPagination
            pages++
            if (pagination == null || page.items.isEmpty()) break
        }
        return allTracks
    }

    suspend fun exportPlaylistsToDirectory(
        directory: PlatformFile,
        entries: List<LibraryPlaylistEntry>,
        format: PlaylistTransferFormat,
        onProgress: (completed: Int, total: Int) -> Unit = { _, _ -> }
    ): BulkExportResult {
        val usedNames = mutableSetOf<String>()
        var exported = 0
        val scoped = runCatching { directory.startAccessingSecurityScopedResource() }.getOrDefault(false)
        try {
            entries.forEachIndexed { index, entry ->
                onProgress(index, entries.size)
                val ok = runCatching {
                    val content = when (entry) {
                        is LibraryPlaylistEntry.Local -> exportLocalPlaylist(entry.playlist, format)
                        is LibraryPlaylistEntry.Online -> {
                            val tracks = fetchAllOnlinePlaylistTracks(entry.playlist.id)
                            exportOnlinePlaylist(entry.playlist.title, entry.playlist.description, tracks, format)
                        }
                    }
                    val base = PlaylistTransferCodec.sanitizeFileName(entry.title)
                    var fileName = "$base.${format.extension}"
                    var suffix = 2
                    while (!usedNames.add(fileName.lowercase())) {
                        fileName = "$base ($suffix).${format.extension}"
                        suffix++
                    }
                    PlatformFile(directory, fileName).writeString(content)
                }.onFailure { e ->
                    logger.w(e) { "Failed to export playlist '${entry.title}'" }
                }.isSuccess
                if (ok) exported++
            }
            onProgress(entries.size, entries.size)
        } finally {
            if (scoped) runCatching { directory.stopAccessingSecurityScopedResource() }
        }
        return BulkExportResult(exportedCount = exported, totalCount = entries.size)
    }

    suspend fun importPlaylists(
        items: List<ParsedImportItem>,
        destination: PlaylistFormSource,
        onProgress: (completed: Int, total: Int) -> Unit = { _, _ -> }
    ): BulkImportResult {
        var imported = 0
        var matchedTracks = 0
        var totalTracks = 0
        items.forEachIndexed { index, item ->
            onProgress(index, items.size)
            totalTracks += item.playlist.tracks.size
            val res = runCatching {
                when (destination) {
                    PlaylistFormSource.Local -> importAsLocalPlaylist(item.playlist, item.sourceDir)
                    PlaylistFormSource.Online -> importAsOnlinePlaylist(item.playlist)
                }
            }.onFailure { e ->
                logger.w(e) { "Failed to import playlist '${item.playlist.title}'" }
            }.getOrNull()
            if (res != null) {
                imported++
                matchedTracks += res.matchedTracks
            }
        }
        onProgress(items.size, items.size)
        return BulkImportResult(
            importedPlaylists = imported,
            matchedTracks = matchedTracks,
            totalTracks = totalTracks
        )
    }

    private fun matchLocalTrack(
        track: TransferTrack,
        sourceDir: String?,
        byPath: Map<String, LocalMediaTrack>,
        byFileName: Map<String, List<LocalMediaTrack>>,
        byTitle: Map<String, List<LocalMediaTrack>>
    ): LocalMediaTrack? {
        val rawPath = track.path?.takeIf { it.isNotBlank() }
        if (rawPath != null) {
            byPath[normalizePath(rawPath)]?.let { return it }
            if (sourceDir != null && !rawPath.startsWith("/") && !rawPath.contains("://")) {
                val resolved = runCatching { (sourceDir.toPath() / rawPath).normalized().toString() }.getOrNull()
                if (resolved != null) {
                    byPath[normalizePath(resolved)]?.let { return it }
                }
            }
            byFileName[fileNameKey(rawPath)]?.singleOrNull()?.let { return it }
        }

        val titleKey = normalizeText(track.title)
        if (titleKey.isNotEmpty()) {
            val candidates = byTitle[titleKey].orEmpty()
            if (candidates.size == 1) return candidates.first()
            if (candidates.isNotEmpty() && track.artists.isNotEmpty()) {
                val artistKeys = track.artists.map(::normalizeText).filter { it.isNotEmpty() }
                candidates.firstOrNull { candidate ->
                    val candidateArtists = candidate.artists.map(::normalizeText)
                    artistKeys.any { wanted -> candidateArtists.any { it.contains(wanted) || wanted.contains(it) } }
                }?.let { return it }
            }
            candidates.firstOrNull()?.let { return it }
        }
        return null
    }

    private suspend fun matchOnlineTrack(track: TransferTrack): MetadataTrack? {
        val queries = buildList {
            track.isrc?.takeIf { it.isNotBlank() }?.let { add(it) }
            val primaryArtist = track.artists.firstOrNull().orEmpty()
            val combined = "${track.title} $primaryArtist".trim()
            if (combined.isNotEmpty()) add(combined)
        }
        val wantedTitle = normalizeText(track.title)
        val wantedArtists = track.artists.map(::normalizeText).filter { it.isNotEmpty() }
        for (query in queries) {
            val results = runCatching { searchRepository.searchTracks(query).items.map { it.data } }
                .onFailure { logger.d(it) { "Search failed while importing '$query'" } }
                .getOrDefault(emptyList())
            if (results.isEmpty()) continue
            val isrcMatch = track.isrc?.takeIf { it.isNotBlank() }?.let { isrc ->
                results.firstOrNull { it.isrcCode.equals(isrc, ignoreCase = true) }
            }
            if (isrcMatch != null) return isrcMatch
            val scored = results.maxByOrNull { candidate ->
                var score = 0
                val candTitle = normalizeText(candidate.title)
                if (candTitle == wantedTitle) score += 4
                else if (candTitle.contains(wantedTitle) || wantedTitle.contains(candTitle)) score += 2
                val candArtists = candidate.artists.map { normalizeText(it.name) }
                if (wantedArtists.any { w -> candArtists.any { it == w || it.contains(w) || w.contains(it) } }) score += 3
                if (track.durationMs != null && kotlin.math.abs(candidate.durationMs - track.durationMs) <= 5_000L) score += 1
                score
            }
            if (scored != null) return scored
        }
        return null
    }

    private fun normalizePath(path: String): String = path.replace('\\', '/').trim().lowercase()

    private fun fileNameKey(path: String): String =
        path.replace('\\', '/').substringAfterLast('/').trim().lowercase()

    private fun normalizeText(text: String): String =
        text.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
}
