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

package org.spotube.plugin_interfaces.host_apis

import app.cash.zipline.ZiplineService
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

@Suppress("ktlint:standard:property-naming", "TopLevelPropertyNaming") // Plugins compile against this name.
const val WebViewAPI_SERVICE_NAME = "WebViewAPI"

@Serializable
data class Cookie(
    val name: String,
    val value: String,
    val domain: String,
    val path: String? = null,
    val expiresAt: Long? = null,
    val secure: Boolean = false,
    val httpOnly: Boolean = false,
) {
    /** Without the value, so that printing cookies doesn't put a login into the log. */
    override fun toString(): String = "Cookie(name=$name, value=<redacted>, domain=$domain, path=$path, expiresAt=$expiresAt, secure=$secure, httpOnly=$httpOnly)"
}

/**
 * How the WebView opened by [WebViewAPI.navigateTo] or [WebViewAPI.navigateToHTML] behaves. They last
 * until that WebView closes. Whatever isn't set keeps the platform's default.
 *
 * To add an option, add a property whose default keeps the current behavior, and bump the plugin
 * API's minor version. Never add a parameter to a [WebViewAPI] function instead: Zipline finds
 * functions by signature, so that breaks every plugin already built. Never remove, rename or retype
 * a property either.
 */
@Serializable
data class WebViewOptions(
    /**
     * Sent with every request, redirects included, and reported by `navigator.userAgent`. Set it only
     * for sites that hide their login from the platform's own User-Agent, such as a mobile site
     * without one. 1 to 512 printable ASCII characters.
     */
    val userAgent: String? = null,
    /**
     * Extra headers for the first request only; links, redirects and scripts can't be relied on to
     * send them. Only `Accept`, `Accept-Language` and `Content-Language` are allowed, at most 128
     * characters each: the headers any website may send to another. The request carries the user's
     * cookies, and sites trust other headers as proof that it isn't forged.
     */
    val headers: Map<String, String> = emptyMap(),
    /** Whether the user can pinch to zoom. Android and iOS only. */
    val supportZoom: Boolean? = null,
) {
    /** Without the header values: they aren't checked yet when a plugin passes them. */
    override fun toString(): String = "WebViewOptions(userAgent=$userAgent, headers=${headers.keys}, supportZoom=$supportZoom)"
}

/**
 * Every call works only on the WebView this plugin opened. Reading cookies and running scripts
 * are limited to the plugin's declared `cookieDomains`; see [getCookies] and [evaluateJavaScript].
 */
interface WebViewAPI : ZiplineService {
    /** Opens [url], which must be an absolute http(s) URL (no `javascript:`, `data:`, `file:`...). */
    fun navigateTo(url: String)

    /**
     * [navigateTo] with [options] for the WebView it opens. Needs plugin API 0.4.0.
     *
     * @throws IllegalArgumentException (bridged) when an option isn't valid; see [WebViewOptions].
     */
    fun navigateTo(
        url: String,
        options: WebViewOptions,
    )

    fun navigateToHTML(html: String)

    /**
     * [navigateToHTML] with [options] for the WebView it opens. [WebViewOptions.headers] has no
     * effect here, as nothing is requested. Needs plugin API 0.4.0.
     *
     * @throws IllegalArgumentException (bridged) when an option isn't valid; see [WebViewOptions].
     */
    fun navigateToHTML(
        html: String,
        options: WebViewOptions,
    )

    /**
     * Cookies the WebView would send to [url]. Allowed only for http(s) URLs whose host matches
     * one of the plugin's `cookieDomains` in `plugin.json` (`example.com` matches that host
     * exactly, `*.example.com` matches its subdomains but not `example.com` itself; wildcards
     * over shared suffixes from https://publicsuffix.org, like `*.co.uk`, aren't accepted).
     *
     * @throws InsufficientPermissionException (bridged; see
     *   [InsufficientPermissionException.from]) when the host isn't declared.
     */
    suspend fun getCookies(url: String): List<Cookie>

    /**
     * Runs [script] in the current page, but only if that page's host matches the plugin's
     * `cookieDomains`, or it is the plugin's own HTML from [navigateToHTML]. The page is checked
     * when the script actually runs, so a navigation in between can't slip it onto another site.
     *
     * The host prepends a one-statement check to [script], so a `"use strict"` directive at its
     * top no longer applies; wrap strict code in a function instead. A script whose result
     * doesn't come back within 15 seconds yields `null`.
     *
     * @throws InsufficientPermissionException (bridged) with [PluginPermission.WEBVIEW_SCRIPT]
     *   when the page isn't allowed.
     */
    suspend fun evaluateJavaScript(script: String): String?

    fun urlChangeFlow(): Flow<String>

    fun webviewCreatedFlow(): Flow<Unit>

    fun postMessagesFlow(): Flow<String>

    /** Emits when the WebView opened by this plugin is closed (by the user or [exitWebView]). */
    fun webviewClosedFlow(): Flow<Unit>

    /** Closes the WebView if this plugin opened it; otherwise does nothing. */
    fun exitWebView()
}
