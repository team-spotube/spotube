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

import co.touchlab.kermit.Logger
import io.ktor.server.application.Application
import io.ktor.server.engine.EmbeddedServer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Runs one server with the given routes and publishes where it listens in [proxyPort]. */
internal class ProxyServer(
    private val proxyPort: ProxyPort,
    private val logger: Logger,
    private val module: Application.() -> Unit,
) {
    private class Running(
        val engine: EmbeddedServer<*, *>,
        val host: String,
        val requestedPort: Int,
        val port: Int,
    )

    private val mutex = Mutex()
    private var running: Running? = null

    private val activePort = MutableStateFlow<Int?>(null)
    val port: StateFlow<Int?> = activePort.asStateFlow()

    suspend fun restart(
        host: String,
        requestedPort: Int,
    ) = mutex.withLock {
        val previous = running
        if (previous != null && previous.requestedPort == requestedPort && previous.host == host) {
            logger.v { "Playback proxy server already running on $host:${previous.port}; skipping restart" }
            return@withLock
        }

        // A server that only changes its host keeps its port, also a fallback one: loaded tracks point at it.
        val preferredPort = previous?.port?.takeIf { previous.requestedPort == requestedPort } ?: requestedPort
        logger.d { "Restarting playback proxy server on $host:$preferredPort" }
        // Before stopping, so that nothing is loaded from the old port while it goes away.
        proxyPort.update(ProxyPort.State.Starting)
        stopLocked()

        val bound =
            runCatching {
                startServerWithPortFallback(
                    host = host,
                    preferredPort = preferredPort,
                    onBindFailure = { failedPort, cause ->
                        logger.w(cause) { "Playback proxy could not bind to $host:$failedPort" }
                    },
                    module = module,
                )
            }.getOrElse { e ->
                // Cancelled by a newer configuration, which starts the server itself.
                currentCoroutineContext().ensureActive()
                logger.e(e) { "Playback proxy failed to start on $host (requested port $preferredPort)" }
                proxyPort.update(ProxyPort.State.Failed)
                return@withLock
            }

        if (bound.usedFallback) {
            logger.w { "Port $preferredPort is unavailable; playback proxy is using $host:${bound.port} instead" }
        }
        running = Running(bound.engine, host, requestedPort, bound.port)
        activePort.value = bound.port
        proxyPort.update(ProxyPort.State.Bound(bound.port))
        logger.i { "Playback proxy server started at http://$host:${bound.port}" }
    }

    suspend fun stop() =
        mutex.withLock {
            proxyPort.update(ProxyPort.State.Failed)
            stopLocked()
        }

    private fun stopLocked() {
        val previous = running ?: return
        logger.d { "Stopping playback proxy server on port ${previous.port}" }
        runCatching { previous.engine.stop(gracePeriodMillis = 1_000, timeoutMillis = 3_000) }
            .onSuccess { logger.d { "Playback proxy server stopped cleanly" } }
            .onFailure { logger.w(it) { "Failed to stop playback proxy server cleanly" } }
        running = null
        activePort.value = null
    }
}
