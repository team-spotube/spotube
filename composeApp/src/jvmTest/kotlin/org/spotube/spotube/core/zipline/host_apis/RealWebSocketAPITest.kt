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

package org.spotube.spotube.core.zipline.host_apis

import app.cash.zipline.Zipline
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readBytes
import io.ktor.websocket.readText
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import org.spotube.plugin_interfaces.extras.spotor.JsonContentSerializer
import org.spotube.plugin_interfaces.extras.spotor.SpotrWebSocketClient
import org.spotube.plugin_interfaces.host_apis.WebSocketAPI
import org.spotube.plugin_interfaces.host_apis.WebSocketAPI_SERVICE_NAME
import org.spotube.plugin_interfaces.host_apis.WebSocketCloseCode
import org.spotube.plugin_interfaces.host_apis.WebSocketCloseReason
import org.spotube.plugin_interfaces.host_apis.WebSocketFrame
import org.spotube.spotube.core.network.HttpClientFactory
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class RealWebSocketAPITest {

    @Serializable
    private data class Payload(val msg: String, val count: Int)

    @Test
    fun rejectsNonWebSocketSchemes(): Unit = runBlocking {
        val factory = HttpClientFactory()
        val api = RealWebSocketAPI(factory)
        try {
            assertFailsWith<IllegalArgumentException> {
                api.connect("https://example.com/ws")
            }
            assertFailsWith<IllegalArgumentException> {
                api.connect("file:///etc/passwd")
            }
        } finally {
            api.close()
            factory.close()
        }
    }

    @Test
    fun connectsExchangesFramesAndClosesCleanly(): Unit = runBlocking {
        val server = embeddedServer(CIO, host = "127.0.0.1", port = 0) {
            install(WebSockets)
            routing {
                webSocket("/echo") {
                    val token = call.request.headers["X-Test-Token"] ?: "missing"
                    val room = call.request.queryParameters["room"] ?: "none"
                    // Sent immediately on connect to verify pre-collect buffering
                    send(Frame.Text("welcome:$token:$room"))

                    for (frame in incoming) {
                        when (frame) {
                            is Frame.Text -> send(Frame.Text("echo:${frame.readText()}"))
                            is Frame.Binary -> send(Frame.Binary(true, frame.readBytes().reversedArray()))
                            else -> {}
                        }
                    }
                }
            }
        }.start(wait = false)

        val port = server.engine.resolvedConnectors().first().port
        val factory = HttpClientFactory()
        val api = RealWebSocketAPI(factory)
        try {
            val client = SpotrWebSocketClient(api) {
                defaultUrl = "http://127.0.0.1:$port"
                defaultHeaders {
                    set("X-Test-Token", "secret")
                }
                serializer = JsonContentSerializer()
            }

            client.webSocket("/echo", request = {
                parameter("room", "abc")
            }) {
                send("hello")
                send(byteArrayOf(1, 2, 3, 4))
                sendSerialized(Payload("json", 7))

                val received = incoming.take(4).toList()

                val welcome = assertIs<WebSocketFrame.Text>(received[0])
                assertEquals("welcome:secret:abc", welcome.readText())

                val textEcho = assertIs<WebSocketFrame.Text>(received[1])
                assertEquals("echo:hello", textEcho.readText())

                val binEcho = assertIs<WebSocketFrame.Binary>(received[2])
                assertContentEquals(byteArrayOf(4, 3, 2, 1), binEcho.readBytes())

                val jsonEcho = assertIs<WebSocketFrame.Text>(received[3])
                assertEquals("""echo:{"msg":"json","count":7}""", jsonEcho.readText())
            }
        } finally {
            api.close()
            factory.close()
            server.stop(200, 1000)
        }
    }

    @Test
    fun receivesServerInitiatedCloseFrameAndReason(): Unit = runBlocking {
        val server = embeddedServer(CIO, host = "127.0.0.1", port = 0) {
            install(WebSockets)
            routing {
                webSocket("/close-me") {
                    send(Frame.Text("last-words"))
                    close(CloseReason(CloseReason.Codes.GOING_AWAY, "server shutting down"))
                }
            }
        }.start(wait = false)

        val port = server.engine.resolvedConnectors().first().port
        val factory = HttpClientFactory()
        val api = RealWebSocketAPI(factory)
        try {
            val client = SpotrWebSocketClient(api)
            val session = client.webSocketSession("ws://127.0.0.1:$port/close-me")
            val frames = session.incoming.toList()

            assertEquals(2, frames.size)
            assertEquals("last-words", assertIs<WebSocketFrame.Text>(frames[0]).readText())
            val closeFrame = assertIs<WebSocketFrame.Close>(frames[1])
            assertEquals(WebSocketCloseCode.GOING_AWAY, closeFrame.code)
            assertEquals("server shutting down", closeFrame.reason)
            assertEquals(
                WebSocketCloseReason(WebSocketCloseCode.GOING_AWAY, "server shutting down"),
                session.closeReason()
            )
            session.close()
        } finally {
            api.close()
            factory.close()
            server.stop(200, 1000)
        }
    }

    @Test
    fun bindsCleanlyInRealZiplineInstance(): Unit {
        val executor = Executors.newSingleThreadExecutor()
        val dispatcher = executor.asCoroutineDispatcher()
        val factory = HttpClientFactory()
        val realApi = RealWebSocketAPI(factory)
        try {
            runBlocking(dispatcher) {
                val zipline = Zipline.create(dispatcher)
                try {
                    zipline.bind<WebSocketAPI>(WebSocketAPI_SERVICE_NAME, realApi)
                } finally {
                    zipline.close()
                }
            }
        } finally {
            realApi.close()
            factory.close()
            dispatcher.close()
            executor.shutdown()
        }
    }
}
