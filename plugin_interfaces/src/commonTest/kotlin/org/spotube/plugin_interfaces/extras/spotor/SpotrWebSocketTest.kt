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

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.spotube.plugin_interfaces.host_apis.HttpClientAPI
import org.spotube.plugin_interfaces.host_apis.HttpMethod
import org.spotube.plugin_interfaces.host_apis.HttpResponse
import org.spotube.plugin_interfaces.host_apis.WebSocketAPI
import org.spotube.plugin_interfaces.host_apis.WebSocketCloseCode
import org.spotube.plugin_interfaces.host_apis.WebSocketCloseReason
import org.spotube.plugin_interfaces.host_apis.WebSocketConfig
import org.spotube.plugin_interfaces.host_apis.WebSocketFrame
import org.spotube.plugin_interfaces.host_apis.WebSocketSessionAPI
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SpotrWebSocketTest {

    @Serializable
    private data class WsEvent(val type: String, val seq: Int)

    private class FakeWebSocketSession(
        initialIncoming: List<WebSocketFrame> = emptyList()
    ) : WebSocketSessionAPI {
        private val incomingChannel = Channel<WebSocketFrame>(Channel.UNLIMITED).apply {
            initialIncoming.forEach { trySend(it) }
            close()
        }
        val sentFrames = mutableListOf<WebSocketFrame>()
        var closedWith: WebSocketCloseReason? = null
        var handleClosed = false

        override fun incomingFlow(): Flow<WebSocketFrame> = incomingChannel.consumeAsFlow()

        override suspend fun send(frame: WebSocketFrame) {
            sentFrames.add(frame)
        }

        override suspend fun closeSession(code: Short, reason: String) {
            closedWith = WebSocketCloseReason(code, reason)
        }

        override suspend fun closeReason(): WebSocketCloseReason? = closedWith

        override fun close() {
            handleClosed = true
        }
    }

    private class FakeWebSocketAPI(
        private val sessionFactory: () -> FakeWebSocketSession
    ) : WebSocketAPI {
        var lastUrl: String? = null
        var lastHeaders: Map<String, String>? = null
        var lastConfig: WebSocketConfig? = null
        var lastSession: FakeWebSocketSession? = null

        override suspend fun connect(
            url: String,
            requestHeaders: Map<String, String>?,
            config: WebSocketConfig?
        ): WebSocketSessionAPI {
            lastUrl = url
            lastHeaders = requestHeaders
            lastConfig = config
            return sessionFactory().also { lastSession = it }
        }
    }

    private object DummyHttpClientAPI : HttpClientAPI {
        override suspend fun request(
            method: HttpMethod,
            url: String,
            requestHeaders: Map<String, String>?,
            body: String?
        ): HttpResponse = HttpResponse(200, emptyMap(), "")
    }

    @Test
    fun frameSerializationRoundTrip() {
        val frames = listOf<WebSocketFrame>(
            WebSocketFrame.Text("hello"),
            WebSocketFrame.Binary(byteArrayOf(1, 2, 3, -1)),
            WebSocketFrame.Ping(byteArrayOf(9)),
            WebSocketFrame.Pong(byteArrayOf(9)),
            WebSocketFrame.Close(WebSocketCloseCode.GOING_AWAY, "bye")
        )
        for (frame in frames) {
            val encoded = Json.encodeToString(frame)
            val decoded = Json.decodeFromString<WebSocketFrame>(encoded)
            assertEquals(frame, decoded)
        }
    }

    @Test
    fun urlBuilderPreservesWebSocketProtocol() {
        val builder = URLBuilder().apply {
            takeFrom("wss://stream.example.com:8443/v1/ws?token=abc")
        }
        assertEquals("wss", builder.protocol)
        assertEquals("stream.example.com", builder.host)
        assertEquals(8443, builder.port)
        assertEquals("/v1/ws", builder.encodedPath)
        assertEquals("wss://stream.example.com:8443/v1/ws?token=abc", builder.build())
    }

    @Test
    fun spotrClientResolvesDefaultsHeadersParamsAndConfig() = runTest {
        val fakeWs = FakeWebSocketAPI { FakeWebSocketSession() }
        val client = SpotrClient(DummyHttpClientAPI, fakeWs) {
            defaultUrl = "https://api.example.com"
            defaultHeaders {
                set("Authorization", "Bearer default-token")
                set("X-App", "Spotube")
            }
            serializer = JsonContentSerializer()
        }

        client.webSocket("/events", request = {
            parameter("room", "42")
            headers {
                set("Authorization", "Bearer override-token")
            }
            pingIntervalMillis = 15_000L
            maxFrameSize = 65_536L
        }) {
            send("hi")
            send(byteArrayOf(10, 20))
            sendSerialized(WsEvent("ping", 1))
        }

        assertEquals("wss://api.example.com/events?room=42", fakeWs.lastUrl)
        assertEquals(
            mapOf("Authorization" to "Bearer override-token", "X-App" to "Spotube"),
            fakeWs.lastHeaders
        )
        assertEquals(WebSocketConfig(pingIntervalMillis = 15_000L, maxFrameSize = 65_536L), fakeWs.lastConfig)

        val session = fakeWs.lastSession!!
        assertEquals(3, session.sentFrames.size)
        assertEquals(WebSocketFrame.Text("hi"), session.sentFrames[0])
        assertEquals(WebSocketFrame.Binary(byteArrayOf(10, 20)), session.sentFrames[1])
        assertEquals(
            WsEvent("ping", 1),
            Json.decodeFromString<WsEvent>((session.sentFrames[2] as WebSocketFrame.Text).readText())
        )
        assertEquals(WebSocketCloseReason(WebSocketCloseCode.NORMAL, ""), session.closedWith)
        assertTrue(session.handleClosed)
    }

    @Test
    fun spotrWebSocketClientDeserializesAndFiltersIncoming() = runTest {
        val fakeWs = FakeWebSocketAPI {
            FakeWebSocketSession(
                initialIncoming = listOf(
                    WebSocketFrame.Text("""{"type":"join","seq":1}"""),
                    WebSocketFrame.Binary(byteArrayOf(7, 8)),
                    WebSocketFrame.Text("""{"type":"play","seq":2}"""),
                    WebSocketFrame.Close(WebSocketCloseCode.NORMAL, "done")
                )
            )
        }
        val wsClient = SpotrWebSocketClient(fakeWs) {
            defaultUrl = "http://localhost:8080"
            serializer = JsonContentSerializer()
        }

        val session = wsClient.webSocketSession("live")
        assertEquals("ws://localhost:8080/live", fakeWs.lastUrl)

        val events = session.incomingDeserialized<WsEvent>().toList()
        assertEquals(listOf(WsEvent("join", 1), WsEvent("play", 2)), events)

        session.close(WebSocketCloseCode.GOING_AWAY, "leaving")
        assertEquals(WebSocketCloseReason(WebSocketCloseCode.GOING_AWAY, "leaving"), session.closeReason())
        assertTrue(fakeWs.lastSession!!.handleClosed)
    }

    @Test
    fun webSocketBlockClosesSessionOnFailure() = runTest {
        val fakeWs = FakeWebSocketAPI { FakeWebSocketSession() }
        val wsClient = SpotrWebSocketClient(fakeWs)

        assertFailsWith<IllegalStateException> {
            wsClient.webSocket("wss://example.com/ws") {
                error("boom")
            }
        }

        val session = fakeWs.lastSession!!
        assertEquals(WebSocketCloseReason(WebSocketCloseCode.NORMAL, ""), session.closedWith)
        assertTrue(session.handleClosed)
    }

    @Test
    fun spotrClientWithoutWebSocketApiFailsClearly() = runTest {
        val client = SpotrClient(DummyHttpClientAPI) {
            defaultUrl = "https://example.com"
        }
        assertFailsWith<IllegalStateException> {
            client.webSocketSession("/ws")
        }
    }

    @Test
    fun incomingBinaryYieldsByteArrays() = runTest {
        val fakeWs = FakeWebSocketAPI {
            FakeWebSocketSession(
                initialIncoming = listOf(
                    WebSocketFrame.Text("ignore"),
                    WebSocketFrame.Binary(byteArrayOf(4, 5, 6))
                )
            )
        }
        val wsClient = SpotrWebSocketClient(fakeWs)
        val session = wsClient.webSocketSession("wss://example.com/bin")
        val payloads = session.incomingBinary().toList()
        assertEquals(1, payloads.size)
        assertContentEquals(byteArrayOf(4, 5, 6), payloads[0])
        session.release()
    }
}
