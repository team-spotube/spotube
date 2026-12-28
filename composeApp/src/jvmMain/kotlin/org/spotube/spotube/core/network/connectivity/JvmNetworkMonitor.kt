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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import kotlin.time.Duration.Companion.seconds

class JvmNetworkMonitor : NetworkMonitor {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val lock = Any()
    private var lastActiveAddresses: Set<String> = activeInterfaceAddresses()

    private val _networkChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    override val networkChanges: Flow<Unit> = _networkChanges.asSharedFlow()

    private val _status = MutableStateFlow(
        if (hasActiveNetworkInterface()) NetworkStatus.Online else NetworkStatus.Offline
    )
    override val status: StateFlow<NetworkStatus> = _status.asStateFlow()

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
                    recordOnlineAndDetectChange()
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
                        recordOnlineAndDetectChange()
                        break
                    }
                }
            }
        }
    }

    private fun recordOnlineAndDetectChange() {
        val currentAddresses = activeInterfaceAddresses()
        val shouldEmit = synchronized(lock) {
            val wasOffline = _status.value == NetworkStatus.Offline
            val addressesChanged = currentAddresses.isNotEmpty() && currentAddresses != lastActiveAddresses
            if (currentAddresses.isNotEmpty()) {
                lastActiveAddresses = currentAddresses
            }
            _status.value = NetworkStatus.Online
            wasOffline || addressesChanged
        }
        if (shouldEmit) {
            _networkChanges.tryEmit(Unit)
        }
    }

    private fun activeInterfaceAddresses(): Set<String> = runCatching {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching emptySet()
        val addresses = mutableSetOf<String>()
        while (interfaces.hasMoreElements()) {
            val iface = interfaces.nextElement()
            if (iface.isUp && !iface.isLoopback) {
                val inetAddresses = iface.inetAddresses
                while (inetAddresses.hasMoreElements()) {
                    val addr = inetAddresses.nextElement()
                    if (!addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        addr.hostAddress?.let { addresses += it }
                    }
                }
            }
        }
        addresses
    }.getOrDefault(emptySet())

    private fun hasActiveNetworkInterface(): Boolean = runCatching {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching false
        while (interfaces.hasMoreElements()) {
            val iface = interfaces.nextElement()
            if (iface.isUp && !iface.isLoopback) {
                val inetAddresses = iface.inetAddresses
                while (inetAddresses.hasMoreElements()) {
                    val addr = inetAddresses.nextElement()
                    if (!addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        return@runCatching true
                    }
                }
            }
        }
        false
    }.getOrDefault(true)

    private fun hasConfiguredHttpProxy(): Boolean {
        val propProxy = !System.getProperty("https.proxyHost").isNullOrBlank() ||
            !System.getProperty("http.proxyHost").isNullOrBlank()
        val envProxy = !System.getenv("HTTPS_PROXY").isNullOrBlank() ||
            !System.getenv("https_proxy").isNullOrBlank() ||
            !System.getenv("HTTP_PROXY").isNullOrBlank() ||
            !System.getenv("http_proxy").isNullOrBlank()
        return propProxy || envProxy
    }

    private fun probeConnectivity(): Boolean {
        if (hasConfiguredHttpProxy()) return true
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
            "connectivitycheck.gstatic.com" to 443,
        )
    }
}
