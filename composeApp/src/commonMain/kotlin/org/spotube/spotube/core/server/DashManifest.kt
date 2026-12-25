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
 * @param proxyRoot `http://127.0.0.1:<port>/dash/<trackId>`, with the id from [encodeTrackId]
 */
internal fun rewriteDashManifest(manifest: String, manifestUrl: String, proxyRoot: String): String {
    // Everything below is XML text, so what comes from outside the manifest is escaped once, here.
    val base = manifestUrl.substringBefore('#').substringBefore('?')
        .let { url -> if (url.substringAfter("://").contains('/')) url.substringBeforeLast('/') + "/" else "$url/" }
        .escapeXml()

    /** The absolute upstream form of [url], or null if it is relative to a path. */
    fun absolute(url: String, origin: String): String? = when {
        ABSOLUTE_URL.containsMatchIn(url) -> url
        url.startsWith("//") -> "${origin.substringBefore("://")}:$url"
        url.startsWith("/") -> origin + url
        else -> null
    }

    // Open elements, outermost first. Root-relative URLs belong to the host of the closest BaseURL.
    val levels = ArrayDeque(listOf(Level(originOf(base))))
    var hasTopLevelBase = false
    val rewritten = TAG.replace(manifest.withoutXmlComments()) { match ->
        val (closing, prefix, name, attributes, selfClosing, text) = match.destructured
        if (closing.isNotEmpty()) {
            if (levels.size > 1) levels.removeLast()
            return@replace match.value
        }
        val level = levels.last()
        if (selfClosing.isEmpty()) levels.addLast(Level(level.origin))
        val url = text.trim()
        if (name == "BaseURL" && selfClosing.isEmpty() && url.isNotEmpty()) {
            // The document and MPD levels: only there would a relative URL resolve against the
            // address the player fetched the manifest from. Deeper ones follow a proxied BaseURL.
            val topLevel = levels.size <= 3
            if (topLevel) hasTopLevelBase = true
            val upstream = absolute(url, level.origin) ?: if (topLevel) base + url else null
            // Further BaseURLs of a level are alternatives; players start with the first.
            if (upstream != null && !level.hasBaseUrl) level.origin = originOf(upstream)
            level.hasBaseUrl = true
            "<$prefix$name$attributes>${upstream?.let { toDashProxyUrl(it, proxyRoot) } ?: url}"
        } else {
            val proxied = URL_ATTRIBUTE.replace(attributes) { attribute ->
                val (start, quote, value) = attribute.destructured
                val upstream = absolute(value.trim(), level.origin)
                if (upstream == null) attribute.value else "$start$quote${toDashProxyUrl(upstream, proxyRoot)}$quote"
            }
            "<$prefix$name$proxied$selfClosing>$text"
        }
    }
    if (hasTopLevelBase) return rewritten
    return MPD_TAG.replaceFirstMatch(rewritten) { match ->
        val prefix = match.groupValues[1]
        "${match.value}<${prefix}BaseURL>${toDashProxyUrl(base, proxyRoot)}</${prefix}BaseURL>"
    }
}

private class Level(var origin: String, var hasBaseUrl: Boolean = false)

/** `https://host:port` of an absolute URL. */
private fun originOf(url: String): String =
    url.substringBefore("://") + "://" + url.substringAfter("://").substringBefore('/').substringBefore('?')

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

private fun String.escapeXml(): String =
    replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;").replace("'", "&apos;")

private val ABSOLUTE_URL = Regex("^https?://", RegexOption.IGNORE_CASE)
private val MPD_TAG = Regex("""<((?:\w+:)?)MPD\b[^>]*>""")
/** Closing slash, namespace prefix, name, attributes, self-closing slash and the text that follows. */
private val TAG = Regex("""<(/?)((?:\w+:)?)([\w.-]+)((?:[^<>"'/]|"[^"]*"|'[^']*')*)(/?)>([^<]*)""")
/** The attributes of SegmentTemplate, SegmentList and SegmentBase that hold URLs. */
private val URL_ATTRIBUTE = Regex("""(\s(?:media|initialization|sourceURL|index|bitstreamSwitching)\s*=\s*)(["'])([^"']*)\2""")
