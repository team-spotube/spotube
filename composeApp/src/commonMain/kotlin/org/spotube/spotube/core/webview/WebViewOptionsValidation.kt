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

package org.spotube.spotube.core.webview

import org.spotube.plugin_interfaces.host_apis.WebViewOptions

private const val MAX_USER_AGENT_LENGTH = 512
private const val MAX_HEADER_VALUE_LENGTH = 128

/**
 * The only headers a plugin may set, by lowercase name, with the characters their values may have. These
 * are the ones browsers let any website send to any other (the Fetch standard's CORS-safelisted request
 * headers), and the limits are the standard's too.
 *
 * Don't add others without solving this first: the WebView sends the user's cookies along, on mobile
 * from a cookie store all plugins share, and a plugin may open sites it has no `cookieDomains` for. Sites
 * take headers such as `X-Requested-With` or `Referer` as proof that a request isn't forged. Checking the
 * URL's host isn't enough, because WebViews can repeat the headers when that host redirects elsewhere.
 */
private val ALLOWED_HEADERS =
    mapOf(
        "accept" to Regex("""[ !#$%&'*+,\-./0-9;=A-Z^_`a-z|~]+"""),
        "accept-language" to Regex("""[ *,\-.0-9;=A-Za-z]+"""),
        "content-language" to Regex("""[ *,\-.0-9;=A-Za-z]+"""),
    )

/**
 * Checks options that come from a plugin, which is untrusted. They end up in request headers, where
 * a line break would add further ones. Messages never quote a value, as they get logged.
 *
 * @throws IllegalArgumentException if a value isn't allowed.
 */
internal fun WebViewOptions.requireValid() {
    userAgent?.let {
        require(it.isNotBlank() && it.length <= MAX_USER_AGENT_LENGTH) {
            "userAgent must have 1 to $MAX_USER_AGENT_LENGTH characters"
        }
        require(it.isPrintableAscii()) { "userAgent must be printable ASCII" }
    }
    headers.forEach { (name, value) ->
        val allowed = ALLOWED_HEADERS[name.lowercase()]
        require(allowed != null) { "Plugins may only set the headers ${ALLOWED_HEADERS.keys}" }
        require(value.length <= MAX_HEADER_VALUE_LENGTH && allowed.matches(value)) { "Invalid value for the header $name" }
    }
    require(headers.keys.distinctBy { it.lowercase() }.size == headers.size) { "A header is set twice" }
}

private fun String.isPrintableAscii() = all { it in ' '..'~' }
