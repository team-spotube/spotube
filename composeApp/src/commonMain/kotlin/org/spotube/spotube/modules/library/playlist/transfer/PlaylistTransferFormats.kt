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

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jetbrains.compose.resources.StringResource
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.playlist_transfer_format_csv
import spotube.composeapp.generated.resources.playlist_transfer_format_csv_desc
import spotube.composeapp.generated.resources.playlist_transfer_format_jspf
import spotube.composeapp.generated.resources.playlist_transfer_format_jspf_desc
import spotube.composeapp.generated.resources.playlist_transfer_format_m3u8
import spotube.composeapp.generated.resources.playlist_transfer_format_m3u8_desc
import kotlin.time.Clock

enum class PlaylistTransferFormat(
    val extension: String,
    val labelRes: StringResource,
    val descriptionRes: StringResource
) {
    M3U8("m3u8", Res.string.playlist_transfer_format_m3u8, Res.string.playlist_transfer_format_m3u8_desc),
    JSPF("jspf", Res.string.playlist_transfer_format_jspf, Res.string.playlist_transfer_format_jspf_desc),
    CSV("csv", Res.string.playlist_transfer_format_csv, Res.string.playlist_transfer_format_csv_desc)
}

data class TransferTrack(
    val title: String,
    val artists: List<String> = emptyList(),
    val album: String? = null,
    val durationMs: Long? = null,
    val isrc: String? = null,
    val uri: String? = null,
    val path: String? = null
)

data class TransferPlaylist(
    val title: String,
    val description: String? = null,
    val tracks: List<TransferTrack>
)

@Serializable
private data class JspfDocument(
    val playlist: JspfPlaylist
)

@Serializable
private data class JspfPlaylist(
    val title: String? = null,
    val creator: String? = null,
    val annotation: String? = null,
    val date: String? = null,
    val track: List<JspfTrack> = emptyList()
)

@Serializable
private data class JspfTrack(
    val title: String? = null,
    val creator: String? = null,
    val album: String? = null,
    val duration: Long? = null,
    val identifier: List<String> = emptyList(),
    val location: List<String> = emptyList()
)

object PlaylistTransferCodec {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
    }

    fun sanitizeFileName(title: String): String {
        val cleaned = title.trim()
            .replace(Regex("[\\\\/:*?\"<>|]+"), "_")
            .replace(Regex("\\s+"), " ")
            .trim('.', ' ')
        return cleaned.ifBlank { "playlist" }.take(80)
    }

    fun encode(playlist: TransferPlaylist, format: PlaylistTransferFormat): String = when (format) {
        PlaylistTransferFormat.M3U8 -> encodeM3u8(playlist)
        PlaylistTransferFormat.JSPF -> encodeJspf(playlist)
        PlaylistTransferFormat.CSV -> encodeCsv(playlist)
    }

    fun decode(
        rawContent: String,
        fileName: String? = null,
        defaultTitle: String = ""
    ): Pair<PlaylistTransferFormat, TransferPlaylist> {
        val content = rawContent.removePrefix("\uFEFF")
        val fallbackTitle = fileName
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
            ?.substringBeforeLast('.')
            ?.takeIf { it.isNotBlank() }
            ?: defaultTitle
        val format = detectFormat(content, fileName)
        val parsed = when (format) {
            PlaylistTransferFormat.M3U8 -> decodeM3u8(content, fallbackTitle)
            PlaylistTransferFormat.JSPF -> decodeJspf(content, fallbackTitle)
            PlaylistTransferFormat.CSV -> decodeCsv(content, fallbackTitle)
        }
        return format to parsed
    }

    internal fun detectFormat(content: String, fileName: String?): PlaylistTransferFormat {
        val ext = fileName?.substringAfterLast('.', "")?.lowercase()
        when (ext) {
            "m3u8", "m3u" -> return PlaylistTransferFormat.M3U8
            "jspf", "json" -> return PlaylistTransferFormat.JSPF
            "csv" -> return PlaylistTransferFormat.CSV
        }
        val trimmed = content.trimStart()
        return when {
            trimmed.startsWith("#EXTM3U", ignoreCase = true) -> PlaylistTransferFormat.M3U8
            trimmed.startsWith("{") -> PlaylistTransferFormat.JSPF
            else -> PlaylistTransferFormat.CSV
        }
    }

    // ---------- M3U8 (Extended M3U, UTF-8) ----------

    private fun encodeM3u8(playlist: TransferPlaylist): String = buildString {
        appendLine("#EXTM3U")
        if (playlist.title.isNotBlank()) {
            appendLine("#PLAYLIST:${playlist.title.replace('\n', ' ').trim()}")
        }
        for (track in playlist.tracks) {
            val seconds = ((track.durationMs ?: -1000L) / 1000L).let { if (it < 0) -1L else it }
            val artistStr = track.artists.joinToString(", ").trim()
            val display = if (artistStr.isNotEmpty()) "$artistStr - ${track.title}" else track.title
            appendLine("#EXTINF:$seconds,${display.replace('\n', ' ').trim()}")
            val location = track.path?.takeIf { it.isNotBlank() }
                ?: track.uri?.takeIf { it.isNotBlank() }
                ?: track.title
            appendLine(location)
        }
    }

    private fun decodeM3u8(content: String, fallbackTitle: String): TransferPlaylist {
        var title = fallbackTitle
        val tracks = mutableListOf<TransferTrack>()
        var pendingDurationMs: Long? = null
        var pendingTitle: String? = null
        var pendingArtists: List<String> = emptyList()

        for (rawLine in content.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#PLAYLIST:", ignoreCase = true) -> {
                    val value = line.substringAfter(':').trim()
                    if (value.isNotEmpty()) title = value
                }
                line.startsWith("#EXTINF:", ignoreCase = true) -> {
                    val rest = line.substringAfter(':')
                    val commaIdx = rest.indexOf(',')
                    val secStr = (if (commaIdx >= 0) rest.substring(0, commaIdx) else rest)
                        .trim().substringBefore(' ')
                    val sec = secStr.toLongOrNull()
                    pendingDurationMs = if (sec != null && sec > 0) sec * 1000L else null
                    val display = if (commaIdx >= 0) rest.substring(commaIdx + 1).trim() else ""
                    val sepIdx = display.indexOf(" - ")
                    if (sepIdx > 0) {
                        val artistPart = display.substring(0, sepIdx).trim()
                        val titlePart = display.substring(sepIdx + 3).trim()
                        pendingArtists = artistPart.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }
                        pendingTitle = titlePart.ifEmpty { display }
                    } else if (display.isNotEmpty()) {
                        pendingTitle = display
                        pendingArtists = emptyList()
                    }
                }
                line.startsWith("#") -> Unit
                else -> {
                    val isWebUri = line.startsWith("http://", true) ||
                        line.startsWith("https://", true) ||
                        line.startsWith("spotify:", true)
                    val derivedTitle = pendingTitle ?: line
                        .substringAfterLast('/')
                        .substringAfterLast('\\')
                        .substringBeforeLast('.')
                        .ifBlank { line }
                    tracks += TransferTrack(
                        title = derivedTitle,
                        artists = pendingArtists,
                        durationMs = pendingDurationMs,
                        uri = line.takeIf { isWebUri },
                        path = line.takeIf { !isWebUri }
                    )
                    pendingDurationMs = null
                    pendingTitle = null
                    pendingArtists = emptyList()
                }
            }
        }
        return TransferPlaylist(title = title, tracks = tracks)
    }

    // ---------- JSPF (Xiph.org JSON Shareable Playlist Format) ----------

    private fun encodeJspf(playlist: TransferPlaylist): String {
        val doc = JspfDocument(
            playlist = JspfPlaylist(
                title = playlist.title,
                creator = "Spotube",
                annotation = playlist.description?.takeIf { it.isNotBlank() },
                date = Clock.System.now().toString(),
                track = playlist.tracks.map { t ->
                    val identifiers = buildList {
                        t.isrc?.takeIf { it.isNotBlank() }?.let { add("urn:isrc:$it") }
                        t.uri?.takeIf { it.isNotBlank() }?.let { add(it) }
                    }
                    val locations = buildList {
                        t.path?.takeIf { it.isNotBlank() }?.let { add(it) }
                        t.uri?.takeIf { it.isNotBlank() && it !in this }?.let { add(it) }
                    }
                    JspfTrack(
                        title = t.title,
                        creator = t.artists.joinToString(", ").takeIf { it.isNotBlank() },
                        album = t.album?.takeIf { it.isNotBlank() },
                        duration = t.durationMs?.takeIf { it > 0 },
                        identifier = identifiers,
                        location = locations
                    )
                }
            )
        )
        return json.encodeToString(doc)
    }

    private fun decodeJspf(content: String, fallbackTitle: String): TransferPlaylist {
        val doc = json.decodeFromString<JspfDocument>(content)
        val p = doc.playlist
        val tracks = p.track.mapNotNull { t ->
            val title = t.title?.trim()?.takeIf { it.isNotEmpty() }
                ?: t.location.firstOrNull()?.substringAfterLast('/')?.substringBeforeLast('.')
                ?: return@mapNotNull null
            val artists = t.creator?.split(',', ';')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
            val isrc = t.identifier.firstOrNull { it.startsWith("urn:isrc:", ignoreCase = true) }
                ?.drop("urn:isrc:".length)?.trim()?.takeIf { it.isNotEmpty() }
            val uri = t.identifier.firstOrNull { !it.startsWith("urn:isrc:", ignoreCase = true) }
                ?: t.location.firstOrNull {
                    it.startsWith("http://", true) || it.startsWith("https://", true) || it.startsWith("spotify:", true)
                }
            val path = t.location.firstOrNull {
                !it.startsWith("http://", true) && !it.startsWith("https://", true) && !it.startsWith("spotify:", true)
            }
            TransferTrack(
                title = title,
                artists = artists,
                album = t.album?.trim()?.takeIf { it.isNotEmpty() },
                durationMs = t.duration?.takeIf { it > 0 },
                isrc = isrc,
                uri = uri,
                path = path
            )
        }
        return TransferPlaylist(
            title = p.title?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackTitle,
            description = p.annotation?.trim()?.takeIf { it.isNotEmpty() },
            tracks = tracks
        )
    }

    // ---------- CSV (RFC 4180 / Exportify-compatible) ----------

    private fun encodeCsv(playlist: TransferPlaylist): String = buildString {
        appendLine("Track Name,Artist Name(s),Album Name,Duration (ms),ISRC,Track URI")
        for (t in playlist.tracks) {
            val row = listOf(
                t.title,
                t.artists.joinToString("; "),
                t.album.orEmpty(),
                t.durationMs?.takeIf { it > 0 }?.toString().orEmpty(),
                t.isrc.orEmpty(),
                t.uri ?: t.path.orEmpty()
            )
            appendLine(row.joinToString(",") { escapeCsvField(it) })
        }
    }

    private fun escapeCsvField(value: String): String {
        return if (value.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
            "\"${value.replace("\"", "\"\"")}\""
        } else {
            value
        }
    }

    private fun decodeCsv(content: String, fallbackTitle: String): TransferPlaylist {
        val rows = parseCsvRows(content)
        if (rows.isEmpty()) return TransferPlaylist(title = fallbackTitle, tracks = emptyList())

        val header = rows.first().map { it.trim().lowercase() }
        val titleCol = header.indexOfFirst { it in setOf("track name", "title", "name", "song", "track") }
        val artistCol = header.indexOfFirst { it in setOf("artist name(s)", "artist", "artists", "artist name", "creator") }
        val albumCol = header.indexOfFirst { it in setOf("album name", "album") }
        val durationCol = header.indexOfFirst { it in setOf("duration (ms)", "track duration (ms)", "duration", "duration_ms") }
        val isrcCol = header.indexOfFirst { it == "isrc" }
        val uriCol = header.indexOfFirst { it in setOf("track uri", "uri", "url", "external uri", "path", "location") }

        val hasHeader = titleCol >= 0 || artistCol >= 0 || uriCol >= 0
        val dataRows = if (hasHeader) rows.drop(1) else rows
        val effectiveTitleCol = if (hasHeader) titleCol else 0
        val effectiveArtistCol = if (hasHeader) artistCol else 1

        val tracks = dataRows.mapNotNull { cols ->
            val title = cols.getOrNull(effectiveTitleCol)?.trim().orEmpty()
            if (title.isEmpty()) return@mapNotNull null
            val artistRaw = cols.getOrNull(effectiveArtistCol)?.trim().orEmpty()
            val artists = artistRaw.split(';', ',').map { it.trim() }.filter { it.isNotEmpty() }
            val album = cols.getOrNull(albumCol)?.trim()?.takeIf { it.isNotEmpty() }
            val durationMs = cols.getOrNull(durationCol)?.trim()?.toLongOrNull()?.takeIf { it > 0 }
            val isrc = cols.getOrNull(isrcCol)?.trim()?.takeIf { it.isNotEmpty() }
            val uriOrPath = cols.getOrNull(uriCol)?.trim()?.takeIf { it.isNotEmpty() }
            val isWebUri = uriOrPath != null && (
                uriOrPath.startsWith("http://", true) ||
                    uriOrPath.startsWith("https://", true) ||
                    uriOrPath.startsWith("spotify:", true)
                )
            TransferTrack(
                title = title,
                artists = artists,
                album = album,
                durationMs = durationMs,
                isrc = isrc,
                uri = uriOrPath.takeIf { isWebUri },
                path = uriOrPath.takeIf { !isWebUri }
            )
        }
        return TransferPlaylist(title = fallbackTitle, tracks = tracks)
    }

    private fun parseCsvRows(content: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        val currentRow = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < content.length) {
            val ch = content[i]
            when {
                inQuotes -> {
                    if (ch == '"') {
                        if (i + 1 < content.length && content[i + 1] == '"') {
                            field.append('"')
                            i++
                        } else {
                            inQuotes = false
                        }
                    } else {
                        field.append(ch)
                    }
                }
                ch == '"' -> inQuotes = true
                ch == ',' -> {
                    currentRow += field.toString()
                    field.clear()
                }
                ch == '\r' || ch == '\n' -> {
                    if (ch == '\r' && i + 1 < content.length && content[i + 1] == '\n') i++
                    currentRow += field.toString()
                    field.clear()
                    if (currentRow.any { it.isNotBlank() }) {
                        rows += currentRow.toList()
                    }
                    currentRow.clear()
                }
                else -> field.append(ch)
            }
            i++
        }
        if (field.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow += field.toString()
            if (currentRow.any { it.isNotBlank() }) {
                rows += currentRow.toList()
            }
        }
        return rows
    }
}
