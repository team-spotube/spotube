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

package org.spotube.spotube.core.network.connectivity

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import kotlin.time.Duration.Companion.seconds

class JvmNetworkMonitor : NetworkMonitor {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _status = MutableStateFlow(
        if (hasActiveNetworkInterface()) NetworkStatus.Online else NetworkStatus.Offline
    )
    override val status: StateFlow<NetworkStatus> = _status.asStateFlow()

    private val lock = Any()
    private var offlineProbeJob: Job? = null
    private var refreshProbeJob: Job? = null

    init {
        if (_status.value == NetworkStatus.Offline) {
            ensureOfflineProbeRunning()
        }
    }

    override fun refresh() {
        synchronized(lock) {
            if (refreshProbeJob?.isActive == true) return
            refreshProbeJob = scope.launch {
                val reachable = hasActiveNetworkInterface() && probeConnectivity()
                if (reachable) {
                    _status.value = NetworkStatus.Online
                    synchronized(lock) {
                        offlineProbeJob?.cancel()
                        offlineProbeJob = null
                    }
                } else {
                    _status.value = NetworkStatus.Offline
                    ensureOfflineProbeRunning()
                }
            }
        }
    }

    override fun dispose() {
        scope.cancel()
    }

    private fun ensureOfflineProbeRunning() {
        synchronized(lock) {
            if (offlineProbeJob?.isActive == true) return
            offlineProbeJob = scope.launch {
                val offlineSinceMs = System.currentTimeMillis()
                while (isActive && _status.value == NetworkStatus.Offline) {
                    val elapsedMs = System.currentTimeMillis() - offlineSinceMs
                    val interval = when {
                        elapsedMs < 30_000L -> 3.seconds
                        elapsedMs < 120_000L -> 5.seconds
                        else -> 10.seconds
                    }
                    delay(interval)
                    if (hasActiveNetworkInterface() && probeConnectivity()) {
                        _status.value = NetworkStatus.Online
                        break
                    }
                }
            }
        }
    }

    private fun hasActiveNetworkInterface(): Boolean = runCatching {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching false
        while (interfaces.hasMoreElements()) {
            val iface = interfaces.nextElement()
            if (iface.isUp && !iface.isLoopback && !iface.isPointToPoint && iface.inetAddresses.hasMoreElements()) {
                return@runCatching true
            }
        }
        false
    }.getOrDefault(true)

    private fun probeConnectivity(): Boolean {
        for ((host, port) in PROBE_TARGETS) {
            val connected = runCatching {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(host, port), PROBE_TIMEOUT_MS)
                }
                true
            }.getOrDefault(false)
            if (connected) return true
        }
        return false
    }

    companion object {
        private const val PROBE_TIMEOUT_MS = 2000
        private val PROBE_TARGETS = listOf(
            "1.1.1.1" to 443,
            "8.8.8.8" to 53,
        )
    }
}
