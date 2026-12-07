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
import kotlinx.serialization.Serializable

const val WebSocketAPI_SERVICE_NAME = "WebSocketAPI"

/** Standard RFC 6455 WebSocket close status codes. */
object WebSocketCloseCode {
    const val NORMAL: Short = 1000
    const val GOING_AWAY: Short = 1001
    const val PROTOCOL_ERROR: Short = 1002
    const val CANNOT_ACCEPT: Short = 1003
    const val NOT_CONSISTENT: Short = 1007
    const val VIOLATED_POLICY: Short = 1008
    const val TOO_BIG: Short = 1009
    const val NO_EXTENSION: Short = 1010
    const val INTERNAL_ERROR: Short = 1011
    const val SERVICE_RESTART: Short = 1012
    const val TRY_AGAIN_LATER: Short = 1013
}

@Serializable
data class WebSocketCloseReason(
    val code: Short = WebSocketCloseCode.NORMAL,
    val message: String = ""
)

@Serializable
data class WebSocketConfig(
    val pingIntervalMillis: Long? = null,
    val maxFrameSize: Long? = null
)

@Serializable
sealed class WebSocketFrame {
    @Serializable
    data class Text(val text: String) : WebSocketFrame() {
        fun readText(): String = text
    }

    @Serializable
    data class Binary(val data: ByteArray) : WebSocketFrame() {
        fun readBytes(): ByteArray = data

        override fun equals(other: Any?): Boolean =
            this === other || (other is Binary && data.contentEquals(other.data))

        override fun hashCode(): Int = data.contentHashCode()
    }

    @Serializable
    data class Ping(val data: ByteArray = ByteArray(0)) : WebSocketFrame() {
        fun readBytes(): ByteArray = data

        override fun equals(other: Any?): Boolean =
            this === other || (other is Ping && data.contentEquals(other.data))

        override fun hashCode(): Int = data.contentHashCode()
    }

    @Serializable
    data class Pong(val data: ByteArray = ByteArray(0)) : WebSocketFrame() {
        fun readBytes(): ByteArray = data

        override fun equals(other: Any?): Boolean =
            this === other || (other is Pong && data.contentEquals(other.data))

        override fun hashCode(): Int = data.contentHashCode()
    }

    @Serializable
    data class Close(
        val code: Short = WebSocketCloseCode.NORMAL,
        val reason: String = ""
    ) : WebSocketFrame() {
        fun readReason(): WebSocketCloseReason = WebSocketCloseReason(code, reason)
    }
}

/**
 * An active host-managed WebSocket connection.
 *
 * Call [closeSession] for a graceful WebSocket close handshake, and [close] to release the
 * underlying Zipline service handle (which also tears down the socket if still open).
 */
interface WebSocketSessionAPI : ZiplineService {
    /**
     * Stream of incoming frames from the remote peer. Buffers frames received after [WebSocketAPI.connect]
     * returns so initial server messages aren't missed before collection begins, and completes when the
     * connection closes.
     */
    fun incomingFlow(): Flow<WebSocketFrame>

    /** Sends [frame] to the remote peer. */
    suspend fun send(frame: WebSocketFrame)

    /** Initiates a graceful WebSocket close handshake with [code] and [reason]. */
    suspend fun closeSession(
        code: Short = WebSocketCloseCode.NORMAL,
        reason: String = ""
    )

    /** Returns the negotiated close reason once the session has closed, or `null` while open. */
    suspend fun closeReason(): WebSocketCloseReason?
}

/**
 * Low-level host WebSocket service available to plugins that declare the `network_requests` capability.
 *
 * For a higher-level Ktor-style API with URL/header builders, defaults, and JSON serialization,
 * use [org.spotube.plugin_interfaces.extras.spotor.SpotrClient] or
 * [org.spotube.plugin_interfaces.extras.spotor.SpotrWebSocketClient].
 */
interface WebSocketAPI : ZiplineService {
    /**
     * Opens a WebSocket connection to [url] (must use the `ws://` or `wss://` scheme).
     */
    suspend fun connect(
        url: String,
        requestHeaders: Map<String, String>? = null,
        config: WebSocketConfig? = null
    ): WebSocketSessionAPI
}
