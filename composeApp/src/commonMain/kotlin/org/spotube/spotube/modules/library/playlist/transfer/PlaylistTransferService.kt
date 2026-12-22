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
import io.github.vinceglb.filekit.name
import io.github.vinceglb.filekit.readBytes
import io.github.vinceglb.filekit.size
import io.github.vinceglb.filekit.startAccessingSecurityScopedResource
import io.github.vinceglb.filekit.stopAccessingSecurityScopedResource
import io.github.vinceglb.filekit.writeString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import okio.Path.Companion.toPath
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationStrategy
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.i18n.getString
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
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.playlist_transfer_default_name

class PlaylistFileTooLargeException(val sizeBytes: Long, val maxBytes: Long) :
    IllegalArgumentException("Playlist file ($sizeBytes bytes) exceeds maximum allowed size ($maxBytes bytes)")

data class PendingPlaylistExportFile(
    val suggestedName: String,
    val extension: String
)

data class PlaylistImportResult(
    val playlistId: String,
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
    companion object {
        const val MAX_IMPORT_FILE_BYTES: Long = 10L * 1024L * 1024L
        private const val MIN_ONLINE_MATCH_SCORE = 2
    }

    private val logger = Logger.withTag("PlaylistTransferService")

    fun exportLocalPlaylist(
        playlist: LocalPlaylist,
        format: PlaylistTransferFormat
    ): String {
        val byPath = localCollections.tracks.value.indexByReferencePath()
        val resolvedTracks = playlist.trackPaths.map { path ->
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

    /** Fetches all remaining pages when [hasMore] is true so exported online playlists are never truncated. */
    suspend fun exportOnlinePlaylistFull(
        playlistId: String,
        title: String,
        description: String?,
        loadedTracks: List<MetadataTrack>,
        hasMore: Boolean,
        format: PlaylistTransferFormat
    ): String {
        val allTracks = if (hasMore) {
            fetchAllOnlinePlaylistTracks(playlistId).ifEmpty { loadedTracks }
        } else {
            loadedTracks
        }
        return exportOnlinePlaylist(title, description, allTracks, format)
    }

    suspend fun writeExportFile(file: PlatformFile, content: String) = withContext(Dispatchers.IO) {
        file.writeString(content)
    }

    suspend fun readAndParseImportFile(file: PlatformFile): Pair<PlaylistTransferFormat, TransferPlaylist> {
        val defaultTitle = getString(Res.string.playlist_transfer_default_name)
        return withContext(Dispatchers.IO) {
            val fileSize = runCatching { file.size() }.getOrDefault(-1L)
            if (fileSize > MAX_IMPORT_FILE_BYTES) {
                throw PlaylistFileTooLargeException(fileSize, MAX_IMPORT_FILE_BYTES)
            }
            val bytes = file.readBytes()
            if (bytes.size.toLong() > MAX_IMPORT_FILE_BYTES) {
                throw PlaylistFileTooLargeException(bytes.size.toLong(), MAX_IMPORT_FILE_BYTES)
            }
            PlaylistTransferCodec.decode(bytes.decodeToString(), file.name, defaultTitle)
        }
    }

    suspend fun importAsLocalPlaylist(
        playlist: TransferPlaylist,
        sourceDir: String? = null
    ): PlaylistImportResult {
        val defaultTitle = getString(Res.string.playlist_transfer_default_name)
        return withContext(Dispatchers.Default) {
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
                name = playlist.title.ifBlank { defaultTitle },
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
    }

    suspend fun importAsOnlinePlaylist(
        playlist: TransferPlaylist,
        isPublic: Boolean = true
    ): PlaylistImportResult {
        val defaultTitle = getString(Res.string.playlist_transfer_default_name)
        val matchedIds = LinkedHashSet<String>()
        for (track in playlist.tracks) {
            val matched = matchOnlineTrack(track)
            if (matched != null) {
                matchedIds += matched.id
            }
        }
        val created = libraryRepository.createPlaylist(
            name = playlist.title.ifBlank { defaultTitle },
            description = playlist.description,
            isPublic = isPublic,
            isCollaborating = false,
            imageBase64 = "",
            trackIds = matchedIds.toList()
        ) ?: throw IllegalStateException("Unable to create online playlist; metadata plugin unavailable")
        if (matchedIds.isNotEmpty() && created.trackCount == 0) {
            matchedIds.toList().chunked(100).forEach { chunk ->
                libraryRepository.addTracksToPlaylist(created.id, chunk)
            }
        }
        return PlaylistImportResult(
            playlistId = created.id,
            playlistName = created.title,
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
                try {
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
                    withContext(Dispatchers.IO) {
                        PlatformFile(directory, fileName).writeString(content)
                    }
                    exported++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.w(e) { "Failed to export playlist '${entry.title}'" }
                }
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
            try {
                val res = when (destination) {
                    PlaylistFormSource.Local -> importAsLocalPlaylist(item.playlist, item.sourceDir)
                    PlaylistFormSource.Online -> importAsOnlinePlaylist(item.playlist)
                }
                imported++
                matchedTracks += res.matchedTracks
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.w(e) { "Failed to import playlist '${item.playlist.title}'" }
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
            val results = try {
                searchRepository.searchTracks(query).items.map { it.data }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.d(e) { "Search failed while importing '$query'" }
                emptyList()
            }
            if (results.isEmpty()) continue
            val isrcMatch = track.isrc?.takeIf { it.isNotBlank() }?.let { isrc ->
                results.firstOrNull { it.isrcCode.equals(isrc, ignoreCase = true) }
            }
            if (isrcMatch != null) return isrcMatch
            val best = results
                .map { candidate ->
                    var score = 0
                    val candTitle = normalizeText(candidate.title)
                    if (wantedTitle.isNotEmpty()) {
                        if (candTitle == wantedTitle) score += 4
                        else if (candTitle.contains(wantedTitle) || wantedTitle.contains(candTitle)) score += 2
                    }
                    val candArtists = candidate.artists.map { normalizeText(it.name) }
                    if (wantedArtists.any { w -> candArtists.any { it == w || it.contains(w) || w.contains(it) } }) score += 3
                    if (track.durationMs != null && kotlin.math.abs(candidate.durationMs - track.durationMs) <= 5_000L) score += 1
                    candidate to score
                }
                .maxByOrNull { it.second }
            if (best != null && best.second >= MIN_ONLINE_MATCH_SCORE) return best.first
        }
        return null
    }

    private fun normalizePath(path: String): String = path.replace('\\', '/').trim().lowercase()

    private fun fileNameKey(path: String): String =
        path.replace('\\', '/').substringAfterLast('/').trim().lowercase()

    private fun normalizeText(text: String): String =
        text.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
}
