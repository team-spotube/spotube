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

package org.spotube.spotube.core.server

import io.ktor.http.Url
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The hosts that the manifests of each track name, with the headers of the stream a manifest came
 * from: segments are requested with the headers of the manifest that lists them.
 */
internal class ManifestHosts {
    private val mutex = Mutex()

    /** Track id to host to headers; most recently used tracks last. */
    private val tracks = LinkedHashMap<String, MutableMap<String, Map<String, String>>>()

    /** Adds the host of [manifestUrl], for relative urls, and every host in [manifest]. */
    suspend fun allow(
        trackId: String,
        manifestUrl: String,
        manifest: String,
        headers: Map<String, String>,
    ) = mutex.withLock {
        // Earlier hosts stay: a player can still be finishing a manifest from before a refresh.
        val hosts = tracks.remove(trackId) ?: mutableMapOf()
        tracks[trackId] = hosts
        hostOf(manifestUrl)?.let { hosts[it] = headers }
        val scheme = manifestUrl.substringBefore("://")
        HOST.findAll(manifest).forEach { match ->
            val (ownScheme, authority) = match.destructured
            hostOf("${ownScheme.ifEmpty { "$scheme:" }}//$authority")?.let { hosts[it] = headers }
        }
        while (tracks.size > MAX_TRACKS) tracks.remove(tracks.keys.first())
    }

    /** The headers to send with [url], or null if no manifest of the track names its host. */
    suspend fun headersFor(
        trackId: String,
        url: String,
    ): Map<String, String>? =
        mutex.withLock {
            val hosts = tracks.remove(trackId) ?: return null
            tracks[trackId] = hosts
            hosts[hostOf(url)]
        }

    /** With the port: another one is another server. Parsed as the HTTP client does, so that both mean the same host. */
    private fun hostOf(url: String): String? = runCatching { Url(url) }.getOrNull()?.takeIf { it.host.isNotBlank() }?.let { "${it.host.lowercase()}:${it.port}" }

    private companion object {
        const val MAX_TRACKS = 128

        /** Also matches urls without a scheme, which use the manifest's. */
        val HOST = Regex("""(https?:)?//([^/\\\s"'<>?#]+)""", RegexOption.IGNORE_CASE)
    }
}
