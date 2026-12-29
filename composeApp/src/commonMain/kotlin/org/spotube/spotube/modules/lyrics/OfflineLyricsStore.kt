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

package org.spotube.spotube.modules.lyrics

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okio.ByteString.Companion.encodeUtf8
import okio.FileSystem
import okio.Path
import okio.SYSTEM
import org.spotube.plugin_interfaces.plugin_apis.lyrics.LyricsResponse
import kotlin.math.abs

/** Lyrics saved with a downloaded track, and what is needed to recognise its file again. */
@Serializable
data class OfflineLyrics(
    val trackId: String,
    val title: String,
    val artists: List<String>,
    val durationMs: Long,
    /** Path or content URI the download was saved to. */
    val location: String,
    /** File name the download was saved under. */
    val fileName: String,
    val lyrics: LyricsResponse,
    /** Length of the saved audio itself, 0 when unknown. */
    val fileDurationMs: Long = 0,
)

/** One JSON file per downloaded track in [directory]; app storage, so it works without a network. */
class OfflineLyricsStore(
    private val directory: Path,
    private val fileSystem: FileSystem = FileSystem.SYSTEM,
) {
    private val logger = Logger.withTag("OfflineLyrics")
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun save(entry: OfflineLyrics) =
        withContext(Dispatchers.IO) {
            fileSystem.createDirectories(directory)
            val target = fileFor(entry.trackId)
            val temp = directory / "${target.name}.tmp"
            fileSystem.write(temp) { writeUtf8(json.encodeToString(entry)) }
            fileSystem.atomicMove(temp, target)
        }

    suspend fun findByTrackId(trackId: String): LyricsResponse? =
        withContext(Dispatchers.IO) { read(fileFor(trackId))?.lyrics }

    /**
     * Lyrics for a local file: the download saved at [location] first. A media library can list
     * that file under another address, so then by file name, or title and artists, always with a
     * matching duration (a live or remix version must not get the original's lyrics).
     */
    suspend fun findForLocalFile(
        location: String,
        name: String,
        artists: List<String>,
        durationMs: Long,
    ): LyricsResponse? =
        withContext(Dispatchers.IO) {
            val entries =
                (fileSystem.listOrNull(directory) ?: emptyList())
                    .filter { it.name.endsWith(".json") }
                    .mapNotNull(::read)
            entries.firstOrNull { it.location == location }?.let { return@withContext it.lyrics }

            val wantedName = name.normalized()
            val wantedArtists = artistKey(artists)
            entries
                .filter { entry ->
                    val sameFile =
                        wantedName == entry.fileName.normalized() ||
                            wantedName == entry.fileName.substringBeforeLast('.').normalized()
                    val sameTags =
                        wantedName == entry.title.normalized() && wantedArtists == artistKey(entry.artists)
                    (sameFile || sameTags) &&
                        (durationMatches(durationMs, entry.durationMs) || durationMatches(durationMs, entry.fileDurationMs))
                }.minByOrNull { abs(it.durationMs - durationMs) }
                ?.lyrics
        }

    private fun fileFor(trackId: String): Path = directory / "${trackId.encodeUtf8().sha256().hex()}.json"

    private fun read(path: Path): OfflineLyrics? =
        try {
            if (fileSystem.exists(path)) {
                json.decodeFromString<OfflineLyrics>(fileSystem.read(path) { readUtf8() })
            } else {
                null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.w(e) { "Unreadable saved lyrics: ${path.name}" }
            null
        }

    private fun String.normalized() = trim().lowercase()

    /** Tags and media libraries join several artists differently, and may reorder them. */
    private fun artistKey(artists: List<String>) =
        artists.flatMap { it.split(';', ',', '&', '/') }.map { it.normalized() }.filter { it.isNotEmpty() }.toSet()

    private fun durationMatches(a: Long, b: Long) = a > 0 && b > 0 && abs(a - b) <= DURATION_TOLERANCE_MS

    private companion object {
        const val DURATION_TOLERANCE_MS = 3_000L
    }
}
