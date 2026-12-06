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

package org.spotube.plugin_interfaces.extras.spotor

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.spotube.plugin_interfaces.host_apis.WebSocketAPI

/**
 * Standalone Ktor-style WebSocket client backed by [WebSocketAPI].
 *
 * Plugins that also make HTTP requests can instead pass [WebSocketAPI] to [SpotrClient] and call
 * `spotrClient.webSocket(...)` / `spotrClient.webSocketSession(...)` with shared configuration.
 */
class SpotrWebSocketClient(
    private val webSocketAPI: WebSocketAPI,
    configBlock: (SpotrClientConfig.() -> Unit)? = null
) {
    val config = SpotrClientConfig().apply { configBlock?.invoke(this) }

    var defaultUrl: String
        get() = config.defaultUrl
        set(value) {
            config.defaultUrl = value
        }

    val defaultHeaders: MutableMap<String, String> = config.defaultHeaders

    var serializer: ContentSerializer?
        get() = config.serializer
        set(value) {
            config.serializer = value
        }

    suspend fun webSocketSession(
        block: WebSocketRequestBuilder.() -> Unit = {}
    ): SpotrWebSocketSession = openSpotrWebSocketSession(webSocketAPI, config, block)

    suspend fun webSocketSession(
        urlString: String,
        block: WebSocketRequestBuilder.() -> Unit = {}
    ): SpotrWebSocketSession = webSocketSession {
        url(urlString)
        block()
    }

    suspend fun webSocket(
        request: WebSocketRequestBuilder.() -> Unit = {},
        block: suspend SpotrWebSocketSession.() -> Unit
    ) {
        val session = webSocketSession(request)
        runWebSocketBlock(session, block)
    }

    suspend fun webSocket(
        urlString: String,
        request: WebSocketRequestBuilder.() -> Unit = {},
        block: suspend SpotrWebSocketSession.() -> Unit
    ) {
        webSocket(
            request = {
                url(urlString)
                request()
            },
            block = block
        )
    }
}

internal suspend fun openSpotrWebSocketSession(
    webSocketAPI: WebSocketAPI,
    config: SpotrClientConfig,
    block: WebSocketRequestBuilder.() -> Unit
): SpotrWebSocketSession {
    val builder = WebSocketRequestBuilder().apply {
        block()
        applyWebSocketDefaults(config)
    }
    val headers = builder.headers.build().ifEmpty { null }
    val rawSession = webSocketAPI.connect(
        url = builder.url,
        requestHeaders = headers,
        config = builder.buildConfig()
    )
    return SpotrWebSocketSession(
        rawSession = rawSession,
        defaultSerializer = config.serializer
    )
}

internal suspend fun runWebSocketBlock(
    session: SpotrWebSocketSession,
    block: suspend SpotrWebSocketSession.() -> Unit
) {
    try {
        session.block()
    } finally {
        withContext(NonCancellable) {
            runCatching { session.close() }
                .onFailure { runCatching { session.release() } }
        }
    }
}

internal fun WebSocketRequestBuilder.applyWebSocketDefaults(config: SpotrClientConfig) {
    val base = normalizeWebSocketBaseUrl(config.defaultUrl)
    if (url.isEmpty() && base.isNotEmpty()) {
        url = base
    } else if (url.isNotEmpty() && !hasScheme(url)) {
        url = if (base.isNotEmpty()) {
            base.trimEnd('/') + "/" + url.trimStart('/')
        } else {
            url
        }
    } else if (url.isNotEmpty() && base.isNotEmpty() && hasWebSocketScheme(url)) {
        val afterProtocol = url.substringAfter("://")
        val hostEndIndex = afterProtocol.indexOfAny(charArrayOf('/', '?'))
        val hostPart = if (hostEndIndex >= 0) afterProtocol.substring(0, hostEndIndex) else afterProtocol
        if (hostPart.isEmpty()) {
            val remainder = if (hostEndIndex >= 0) afterProtocol.substring(hostEndIndex) else ""
            url = if (remainder.isEmpty()) base else base.trimEnd('/') + remainder
        }
    }

    url = normalizeWebSocketBaseUrl(url)

    if (!parameters.isEmpty()) {
        val queryString = parameters.build()
        url = if (url.contains('?')) "$url&$queryString" else "$url?$queryString"
    }

    config.defaultHeaders.forEach { (key, value) ->
        if (!headers.contains(key)) {
            headers.append(key, value)
        }
    }
}

private fun hasScheme(url: String): Boolean = url.contains("://")

private fun hasWebSocketScheme(url: String): Boolean =
    url.startsWith("ws://", ignoreCase = true) || url.startsWith("wss://", ignoreCase = true)

internal fun normalizeWebSocketBaseUrl(url: String): String = when {
    url.startsWith("https://", ignoreCase = true) -> "wss://" + url.substring(8)
    url.startsWith("http://", ignoreCase = true) -> "ws://" + url.substring(7)
    else -> url
}
