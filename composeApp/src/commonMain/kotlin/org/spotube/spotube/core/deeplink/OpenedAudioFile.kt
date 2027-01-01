/* Copyright (C) 2026 Kingkor Roy Tirtho and Spotube Contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.spotube.spotube.core.deeplink

import io.ktor.http.decodeURLPart
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.nameWithoutExtension
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.modules.library.local_tracks.media.LocalTrackTags
import org.spotube.spotube.modules.library.local_tracks.media.playableMusicExtensions
import org.spotube.spotube.modules.library.local_tracks.media.readPlatformTrackTags
import org.spotube.spotube.modules.library.local_tracks.media.toLocalTrackTags
import uniffi.compose_app.readAudioMetadata

/**
 * The audio file the operating system asked Spotube to open ("Open with", a double click, a share to the
 * app), or null when [uri] is anything else (a web link, an unknown scheme, a file that isn't music).
 *
 * Accepts `content:` (Android), `file:` and plain absolute paths (desktop command line, iOS inbox copy).
 * `content:` URIs often have no extension, so those are trusted: only the audio-typed intent filter
 * sends them here.
 */
internal fun openedAudioEntry(uri: String): QueueEntry.LocalTrack? {
    val location = openedAudioLocation(uri) ?: return null
    val file = PlatformFile(location)
    val tags = readTags(location)
    return QueueEntry.LocalTrack(
        name = tags?.title?.takeIf(String::isNotBlank) ?: file.nameWithoutExtension,
        artists = tags?.artists.orEmpty().split(';').map(String::trim).filter(String::isNotBlank),
        duration = tags?.durationMs ?: 0L,
        album = tags?.album?.takeIf(String::isNotBlank),
        coverBytes = tags?.cover,
        url = location
    )
}

internal fun openedAudioLocation(uri: String): String? {
    val trimmed = uri.trim()
    return when {
        trimmed.startsWith("content:") -> trimmed
        trimmed.startsWith("file:") -> trimmed.removePrefix("file://").removePrefix("localhost").decodeURLPart()
        trimmed.startsWith("/") || WINDOWS_PATH.matches(trimmed) -> trimmed
        else -> null
    }?.takeIf { it.startsWith("content:") || it.substringAfterLast('.', "").lowercase() in playableMusicExtensions }
}

private val WINDOWS_PATH = Regex("^[A-Za-z]:[\\\\/].*")

private fun readTags(location: String): LocalTrackTags? = runCatching {
    if (location.startsWith("content:")) readPlatformTrackTags(location)
    else readAudioMetadata(location).toLocalTrackTags()
}.getOrNull() ?: runCatching { readPlatformTrackTags(location) }.getOrNull()
