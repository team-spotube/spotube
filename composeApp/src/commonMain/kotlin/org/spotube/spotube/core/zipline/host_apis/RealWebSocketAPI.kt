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

import co.touchlab.kermit.Logger
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.http.takeFrom
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readBytes
import io.ktor.websocket.readReason
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.spotube.plugin_interfaces.host_apis.WebSocketAPI
import org.spotube.plugin_interfaces.host_apis.WebSocketCloseCode
import org.spotube.plugin_interfaces.host_apis.WebSocketCloseReason
import org.spotube.plugin_interfaces.host_apis.WebSocketConfig
import org.spotube.plugin_interfaces.host_apis.WebSocketFrame
import org.spotube.plugin_interfaces.host_apis.WebSocketSessionAPI
import org.spotube.spotube.core.network.HttpClientFactory
import kotlin.concurrent.Volatile

class RealWebSocketAPI(
    private val httpClientFactoryOverride: HttpClientFactory? = null
) : WebSocketAPI, KoinComponent {
    private val logger = Logger.withTag("RealWebSocketAPI")
    private val injectedFactory: HttpClientFactory by inject()
    private val httpClientFactory: HttpClientFactory
        get() = httpClientFactoryOverride ?: injectedFactory

    private val rootJob = SupervisorJob()
    private val ioScope = CoroutineScope(rootJob + Dispatchers.IO)

    @Volatile
    private var defaultWsClient: HttpClient? = null
    private val defaultClientLock = Mutex()

    private suspend fun getOrCreateDefaultClient(): HttpClient {
        defaultWsClient?.let { return it }
        // One at a time: two plugins connecting at once would each build a client and only one of
        // them would ever be closed.
        return defaultClientLock.withLock {
            defaultWsClient?.let { return@withLock it }
            val created = httpClientFactory.create {
                install(WebSockets)
            }
            defaultWsClient = created
            created
        }
    }

    override suspend fun connect(
        url: String,
        requestHeaders: Map<String, String>?,
        config: WebSocketConfig?
    ): WebSocketSessionAPI {
        require(
            url.startsWith("ws://", ignoreCase = true) ||
                url.startsWith("wss://", ignoreCase = true)
        ) {
            "WebSocket URL must use ws:// or wss:// scheme: $url"
        }

        logger.i { "[WS CONNECT] $url" }

        return withContext(Dispatchers.IO) {
            val customPing = config?.pingIntervalMillis
            val ownedClient = if (customPing != null) {
                httpClientFactory.create {
                    install(WebSockets) {
                        pingIntervalMillis = customPing
                    }
                }
            } else {
                null
            }
            val client = ownedClient ?: getOrCreateDefaultClient()

            val ktorSession = try {
                client.webSocketSession {
                    this.url { takeFrom(url) }
                    requestHeaders?.forEach { (key, value) ->
                        headers.append(key, value)
                    }
                }
            } catch (e: Throwable) {
                ownedClient?.close()
                throw e
            }

            config?.maxFrameSize?.let { ktorSession.maxFrameSize = it }

            RealWebSocketSessionAPI(
                ktorSession = ktorSession,
                ioScope = ioScope,
                ownedClient = ownedClient
            )
        }
    }

    override fun close() {
        rootJob.cancel()
        rootJob.invokeOnCompletion {
            defaultWsClient?.close()
            defaultWsClient = null
        }
    }
}

internal class RealWebSocketSessionAPI(
    private val ktorSession: DefaultClientWebSocketSession,
    ioScope: CoroutineScope,
    private val ownedClient: HttpClient? = null
) : WebSocketSessionAPI {
    private val incomingChannel = Channel<WebSocketFrame>(capacity = INCOMING_BUFFER_CAPACITY)

    @Volatile
    private var recordedCloseReason: WebSocketCloseReason? = null

    private val readerJob = ioScope.launch {
        var failure: Throwable? = null
        var sawCloseFrame = false
        try {
            for (frame in ktorSession.incoming) {
                val mapped = frame.toPluginFrame()
                if (mapped is WebSocketFrame.Close) {
                    sawCloseFrame = true
                    recordedCloseReason = WebSocketCloseReason(mapped.code, mapped.reason)
                }
                incomingChannel.send(mapped)
            }
            // Ktor's DefaultWebSocketSession consumes Frame.Close internally and reports it via
            // closeReason rather than forwarding it on `incoming`. Emit it here so plugins see it.
            if (!sawCloseFrame) {
                val reason = withTimeoutOrNull(CLOSE_REASON_AWAIT_MS) {
                    ktorSession.closeReason.await()
                }
                if (reason != null) {
                    recordedCloseReason = WebSocketCloseReason(reason.code, reason.message)
                    incomingChannel.send(WebSocketFrame.Close(reason.code, reason.message))
                }
            }
        } catch (_: CancellationException) {
            // Normal teardown
        } catch (e: Throwable) {
            failure = e
        } finally {
            recordKtorCloseReasonIfReady()
            incomingChannel.close(failure)
            withContext(NonCancellable) {
                runCatching { ktorSession.close() }
                ownedClient?.close()
            }
        }
    }

    override fun incomingFlow(): Flow<WebSocketFrame> = incomingChannel.consumeAsFlow()

    override suspend fun send(frame: WebSocketFrame) {
        withContext(Dispatchers.IO) {
            ktorSession.send(frame.toKtorFrame())
        }
    }

    override suspend fun closeSession(code: Short, reason: String) {
        withContext(Dispatchers.IO) {
            recordedCloseReason = WebSocketCloseReason(code, reason)
            ktorSession.close(CloseReason(code, reason))
        }
    }

    override suspend fun closeReason(): WebSocketCloseReason? {
        recordKtorCloseReasonIfReady()
        return recordedCloseReason
    }

    override fun close() {
        readerJob.cancel()
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun recordKtorCloseReasonIfReady() {
        if (recordedCloseReason != null) return
        val deferred = ktorSession.closeReason
        if (deferred.isCompleted && !deferred.isCancelled) {
            runCatching { deferred.getCompleted() }.getOrNull()?.let { r ->
                recordedCloseReason = WebSocketCloseReason(r.code, r.message)
            }
        }
    }

    private companion object {
        const val INCOMING_BUFFER_CAPACITY = 256
        const val CLOSE_REASON_AWAIT_MS = 1_000L
    }
}

private fun Frame.toPluginFrame(): WebSocketFrame = when (this) {
    is Frame.Text -> WebSocketFrame.Text(readText())
    is Frame.Binary -> WebSocketFrame.Binary(readBytes())
    is Frame.Ping -> WebSocketFrame.Ping(readBytes())
    is Frame.Pong -> WebSocketFrame.Pong(readBytes())
    is Frame.Close -> {
        val reason = readReason()
        WebSocketFrame.Close(
            code = reason?.code ?: WebSocketCloseCode.NORMAL,
            reason = reason?.message ?: ""
        )
    }
}

private fun WebSocketFrame.toKtorFrame(): Frame = when (this) {
    is WebSocketFrame.Text -> Frame.Text(text)
    is WebSocketFrame.Binary -> Frame.Binary(fin = true, data = data)
    is WebSocketFrame.Ping -> Frame.Ping(data)
    is WebSocketFrame.Pong -> Frame.Pong(data)
    is WebSocketFrame.Close -> Frame.Close(CloseReason(code, reason))
}
