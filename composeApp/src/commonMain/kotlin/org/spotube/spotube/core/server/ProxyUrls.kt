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

import io.ktor.http.decodeURLPart
import io.ktor.http.encodeURLPathPart

/**
 * The address the player loads a streamed track from. Track ids come from plugins and may contain
 * anything, so build and read these urls only here and with [proxiedTrackId].
 */
internal fun proxyTrackUrl(port: Int, trackId: String, manifest: Boolean = false): String =
    "http://127.0.0.1:$port/${if (manifest) "manifest" else "stream"}/${encodeTrackId(trackId)}"

/**
 * [trackId] as one path segment of a proxy url. Also encodes what urls allow but the manifests these
 * end up in don't: `&` and `'` would break the XML and `$` starts a DASH template variable.
 */
internal fun encodeTrackId(trackId: String): String =
    trackId.encodeURLPathPart().replace("&", "%26").replace("'", "%27").replace("$", "%24")

/** The id of the track a [proxyTrackUrl] plays, or null for any other url. */
internal fun proxiedTrackId(url: String): String? {
    val encoded = PROXY_TRACK_URL.find(url)?.groupValues?.get(1) ?: return null
    return runCatching { encoded.decodeURLPart() }.getOrDefault(encoded)
}

/** Requesting this downloads the track of a [proxyTrackUrl] into the music cache. Null for other urls. */
internal fun proxyPrefetchUrl(url: String): String? =
    proxiedTrackId(url)?.let { "${url.substringBefore("://")}://${url.substringAfter("://").substringBefore('/')}/prefetch/${encodeTrackId(it)}" }

private val PROXY_TRACK_URL =
    Regex("""^http://(?:127\.0\.0\.1|localhost):\d+/(?:stream|manifest)/([^/?#]+)/?(?:[?#]|$)""")
