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

import io.ktor.client.plugins.HttpTimeout
import io.ktor.http.HttpMethod
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.head
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.di.injectLogger
import org.spotube.spotube.core.network.HttpClientFactory
import org.spotube.spotube.core.remote.RemoteControlHandler
import org.spotube.spotube.modules.settings.SettingsViewModel

class LocalServer(
    settingsViewModel: SettingsViewModel,
    private val streamingUrlRepository: StreamingUrlRepository,
    private val audioPlayerQueue: AudioPlayerQueue,
    private val cacheManager: CacheManager,
    private val remoteControlHandler: RemoteControlHandler,
    httpClientFactory: HttpClientFactory,
    proxyPort: ProxyPort,
) : KoinComponent {
    val logger by injectLogger<LocalServer>()
    private val httpClient =
        httpClientFactory.create {
            // A stalled upstream connection must not wedge an engine thread
            // forever. Only the connect phase is bounded — the proxy streams long
            // audio bodies, so request/socket timeouts would cut playback short.
            install(HttpTimeout) {
                connectTimeoutMillis = 10_000
            }
        }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var portWatcher: Job? = null
    private val server = ProxyServer(proxyPort, logger) { configureRoutes() }

    val port: StateFlow<Int?> = server.port

    private val cachedCacheEnabled = MutableStateFlow(false)

    private val streamProxy by lazy {
        StreamProxy(
            httpClient = httpClient,
            streamingUrlRepository = streamingUrlRepository,
            cacheManager = cacheManager,
            audioPlayerQueue = audioPlayerQueue,
            isCachingEnabled = { cachedCacheEnabled.value },
            activePort = { port.value },
            scope = scope,
        )
    }

    companion object {
        private const val HOST_LOCAL = "127.0.0.1"
        private const val HOST_LAN = "0.0.0.0"
    }

    init {
        logger.d { "Starting playback proxy port watcher" }
        portWatcher =
            scope.launch {
                settingsViewModel.settingsState
                    .mapNotNull { it?.let { s -> s.playbackProxyServerPort to s.allowRemoteControl } }
                    .distinctUntilChanged()
                    .collectLatest { (port, allowRemoteControl) ->
                        logger.d { "Observed server config change: port=$port, allowRemoteControl=$allowRemoteControl" }
                        server.restart(host = if (allowRemoteControl) HOST_LAN else HOST_LOCAL, requestedPort = port)
                    }
            }
        scope.launch {
            settingsViewModel.settingsState
                .collect { settings ->
                    if (settings != null) {
                        cachedCacheEnabled.value = settings.enableMusicCaching
                    }
                }
        }
    }

    @Suppress("unused")
    suspend fun stop() {
        logger.i { "Stopping playback proxy server and watcher" }
        portWatcher?.cancel()
        portWatcher = null
        server.stop()
        runCatching { httpClient.close() }
            .onFailure { throwable ->
                logger.w(throwable) { "Failed to close proxy HTTP client cleanly" }
            }
        scope.cancel()
        logger.d { "Playback proxy server stopped" }
    }

    private fun Application.configureRoutes() {
        install(WebSockets) {
            pingPeriodMillis = 30_000L
            timeoutMillis = 60_000L
            maxFrameSize = 10L * 1024 * 1024
            masking = false
        }
        routing {
            get("/health") {
                call.respondText("ok")
            }

            streamProxyRoutes(streamProxy)

            webSocket("/control") {
                remoteControlHandler.handleConnection(this)
            }
        }
    }
}

/** Everything the players request. */
internal fun Route.streamProxyRoutes(streamProxy: StreamProxy) {
    head("/stream/{trackId}") {
        streamProxy.handleStreamRequest(call, HttpMethod.Head)
    }

    get("/stream/{trackId}") {
        streamProxy.handleStreamRequest(call, HttpMethod.Get)
    }

    get("/manifest/{trackId}") {
        streamProxy.handleManifestRequest(call)
    }

    get("/protocol/{trackId}") {
        streamProxy.handleProtocolRequest(call)
    }

    get("/prefetch/{trackId}") {
        streamProxy.handlePrefetchRequest(call)
    }

    get("/dash/{trackId}/{url...}") {
        streamProxy.handleDashRequest(call)
    }

    get("/segment/{trackId}") {
        streamProxy.handleSegmentRequest(call)
    }
}
