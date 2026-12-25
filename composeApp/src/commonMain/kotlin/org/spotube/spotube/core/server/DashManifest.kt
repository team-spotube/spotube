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

/**
 * Points every URL of a DASH manifest at Spotube's proxy.
 *
 * Players build segment URLs themselves (templates, nested relative BaseURLs, `../`), so upstream
 * URLs keep their shape: `https://host/dir/a.mp4?x=1` becomes `<proxyRoot>/https/host/dir/a.mp4?x=1`
 * and anything relative to it resolves to another proxied URL. [parseDashProxyUri] is the inverse.
 *
 * Works on the raw XML: only the start of a URL changes, so entities and `$Number$` stay as they are.
 *
 * @param manifestUrl where the manifest was really downloaded from (after redirects).
 * @param proxyRoot `http://127.0.0.1:<port>/dash/<trackId>`
 */
internal fun rewriteDashManifest(manifest: String, manifestUrl: String, proxyRoot: String): String {
    val base = manifestUrl.substringBefore('#').substringBefore('?')
        .let { url -> if (url.substringAfter("://").contains('/')) url.substringBeforeLast('/') + "/" else "$url/" }

    fun proxied(url: String, isTopLevelBase: Boolean): String {
        val scheme = base.substringBefore("://")
        val authority = base.substringAfter("://").substringBefore('/')
        return when {
            ABSOLUTE_URL.containsMatchIn(url) -> toDashProxyUrl(url, proxyRoot)
            url.startsWith("//") -> toDashProxyUrl("$scheme:$url", proxyRoot)
            url.startsWith("/") -> toDashProxyUrl("$scheme://$authority$url", proxyRoot)
            // Relative to an enclosing BaseURL, which is proxied already; only the outermost one
            // would resolve against the address the player fetched the manifest from.
            isTopLevelBase -> toDashProxyUrl(base, proxyRoot) + url
            else -> url
        }
    }

    val text = manifest.withoutXmlComments()
    val periodStart = PERIOD_TAG.find(text)?.range?.first ?: text.length
    var hasTopLevelBase = false
    val rewritten = BASE_URL.replace(text) { match ->
        val topLevel = match.range.first < periodStart
        if (topLevel) hasTopLevelBase = true
        match.groupValues[1] + proxied(match.groupValues[2].trim(), topLevel)
    }.let { xml ->
        URL_ATTRIBUTE.replace(xml) { match ->
            val (name, quote, url) = match.destructured
            "$name$quote${proxied(url.trim(), isTopLevelBase = false)}$quote"
        }
    }
    if (hasTopLevelBase) return rewritten
    return MPD_TAG.replaceFirstMatch(rewritten) { match ->
        val prefix = match.groupValues[1]
        "${match.value}<${prefix}BaseURL>${toDashProxyUrl(base, proxyRoot).escapeXml()}</${prefix}BaseURL>"
    }
}

/** The upstream URL of a `/dash/<trackId>/<scheme>/<host>/...` request, or null if it isn't one. */
internal fun parseDashProxyUri(uri: String): String? {
    // The raw request URI, not decoded route parameters: escapes in it belong to the upstream URL.
    val path = uri.substringAfter("/dash/", "").substringAfter('/', "")
    val scheme = path.substringBefore('/')
    val rest = path.substringAfter('/', "")
    if (scheme != "http" && scheme != "https") return null
    if (rest.substringBefore('/').substringBefore('?').isBlank()) return null
    return "$scheme://$rest"
}

private fun toDashProxyUrl(url: String, proxyRoot: String): String =
    "$proxyRoot/${url.substringBefore("://").lowercase()}/${url.substringAfter("://")}"

private fun Regex.replaceFirstMatch(input: String, transform: (MatchResult) -> String): String {
    val match = find(input) ?: return input
    return input.replaceRange(match.range, transform(match))
}

/** A commented-out element must not be taken for a real one. */
private fun String.withoutXmlComments(): String {
    if (!contains("<!--")) return this
    val source = this
    return buildString(length) {
        var at = 0
        while (true) {
            val start = source.indexOf("<!--", at)
            val end = if (start < 0) -1 else source.indexOf("-->", start + 4)
            if (end < 0) break
            append(source, at, start)
            at = end + 3
        }
        append(source, at, source.length)
    }
}

private fun String.escapeXml(): String = replace("&", "&amp;").replace("<", "&lt;")

private val ABSOLUTE_URL = Regex("^https?://", RegexOption.IGNORE_CASE)
private val MPD_TAG = Regex("""<((?:\w+:)?)MPD\b[^>]*>""")
private val PERIOD_TAG = Regex("""<(?:\w+:)?Period\b""")
private val BASE_URL = Regex("""(<(?:\w+:)?BaseURL\b[^>]*>)([^<]+)""")
/** The attributes of SegmentTemplate, SegmentList and SegmentBase that hold URLs. */
private val URL_ATTRIBUTE = Regex("""(\s(?:media|initialization|sourceURL|index|bitstreamSwitching)\s*=\s*)(["'])([^"']*)\2""")
