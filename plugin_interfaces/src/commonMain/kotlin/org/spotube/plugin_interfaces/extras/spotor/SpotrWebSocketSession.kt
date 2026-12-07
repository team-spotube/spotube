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

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer
import org.spotube.plugin_interfaces.host_apis.WebSocketCloseCode
import org.spotube.plugin_interfaces.host_apis.WebSocketCloseReason
import org.spotube.plugin_interfaces.host_apis.WebSocketFrame
import org.spotube.plugin_interfaces.host_apis.WebSocketSessionAPI

/**
 * High-level Ktor-style WebSocket session wrapping [WebSocketSessionAPI].
 */
class SpotrWebSocketSession(
    private val rawSession: WebSocketSessionAPI,
    val defaultSerializer: ContentSerializer? = null
) {
    private var cachedCloseReason: WebSocketCloseReason? = null

    /** Stream of incoming [WebSocketFrame]s from the remote peer. */
    val incoming: Flow<WebSocketFrame> by lazy {
        rawSession.incomingFlow().onEach { frame ->
            if (frame is WebSocketFrame.Close) {
                cachedCloseReason = frame.readReason()
            }
        }
    }

    /** Sends a raw [WebSocketFrame]. */
    suspend fun send(frame: WebSocketFrame) {
        rawSession.send(frame)
    }

    /** Sends a text frame. */
    suspend fun send(content: String) {
        rawSession.send(WebSocketFrame.Text(content))
    }

    /** Sends a binary frame. */
    suspend fun send(content: ByteArray) {
        rawSession.send(WebSocketFrame.Binary(content))
    }

    /** Serializes [data] with [serializer] (or [defaultSerializer]) and sends it as a text frame. */
    suspend inline fun <reified T : Any> sendSerialized(
        data: T,
        serializer: ContentSerializer? = null
    ) {
        val s = serializer ?: defaultSerializer
            ?: throw IllegalStateException("No ContentSerializer configured. Set it via SpotrClient config or pass serializer explicitly.")
        val kSerializer = Json.serializersModule.serializer<T>()
        send(s.serialize(data, kSerializer))
    }

    /** Deserializes a [WebSocketFrame.Text] frame as [T] using [serializer] (or [defaultSerializer]). */
    inline fun <reified T : Any> deserialize(
        frame: WebSocketFrame.Text,
        serializer: ContentSerializer? = null
    ): T {
        val s = serializer ?: defaultSerializer
            ?: throw IllegalStateException("No ContentSerializer configured. Set it via SpotrClient config or pass serializer explicitly.")
        val kSerializer = Json.serializersModule.serializer<T>()
        return s.deserialize(frame.text, kSerializer)
    }

    /** Flow of incoming text frame payloads. */
    fun incomingText(): Flow<String> =
        incoming.filterIsInstance<WebSocketFrame.Text>().map { it.text }

    /** Flow of incoming binary frame payloads. */
    fun incomingBinary(): Flow<ByteArray> =
        incoming.filterIsInstance<WebSocketFrame.Binary>().map { it.data }

    /** Flow of incoming text frames deserialized into [T]. */
    inline fun <reified T : Any> incomingDeserialized(
        serializer: ContentSerializer? = null
    ): Flow<T> {
        val s = serializer ?: defaultSerializer
            ?: throw IllegalStateException("No ContentSerializer configured. Set it via SpotrClient config or pass serializer explicitly.")
        val kSerializer = Json.serializersModule.serializer<T>()
        return incomingText().map { text -> s.deserialize(text, kSerializer) }
    }

    /** Initiates a graceful WebSocket close handshake with [reason] and releases the session handle. */
    suspend fun close(reason: WebSocketCloseReason = WebSocketCloseReason()) {
        try {
            rawSession.closeSession(reason.code, reason.message)
            cachedCloseReason = runCatching { rawSession.closeReason() }.getOrNull() ?: reason
        } finally {
            if (cachedCloseReason == null) cachedCloseReason = reason
            rawSession.close()
        }
    }

    /** Initiates a graceful WebSocket close handshake with [code] and [reason] and releases the session handle. */
    suspend fun close(
        code: Short,
        reason: String = ""
    ) {
        close(WebSocketCloseReason(code, reason))
    }

    /** Returns the negotiated close reason once closed, or `null` while still open. */
    suspend fun closeReason(): WebSocketCloseReason? {
        cachedCloseReason?.let { return it }
        return rawSession.closeReason()?.also { cachedCloseReason = it }
    }

    /** Non-suspending teardown that releases the underlying Zipline handle and closes the socket if still open. */
    fun release() {
        rawSession.close()
    }
}
