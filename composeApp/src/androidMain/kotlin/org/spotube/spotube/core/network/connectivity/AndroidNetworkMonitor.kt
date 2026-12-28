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

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

class AndroidNetworkMonitor(context: Context) : NetworkMonitor {
    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val lock = Any()
    private var lastValidatedNetwork: Network? = null
    private var lastValidated: Boolean = false

    private val _networkChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    override val networkChanges: Flow<Unit> = _networkChanges.asSharedFlow()

    private val _status = MutableStateFlow(NetworkStatus.Online)
    override val status: StateFlow<NetworkStatus> = _status.asStateFlow()

    private var registered = false

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            evaluateNetwork(network, emitChange = true)
        }

        override fun onLost(network: Network) {
            val cm = connectivityManager
            val active = cm?.activeNetwork
            if (active == null || active == network) {
                synchronized(lock) {
                    if (lastValidatedNetwork == null || lastValidatedNetwork == network) {
                        lastValidated = false
                        lastValidatedNetwork = null
                    }
                    _status.value = NetworkStatus.Offline
                }
            } else {
                evaluateNetwork(active, emitChange = true)
            }
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            evaluateCapabilities(network, networkCapabilities, emitChange = true)
        }

        override fun onUnavailable() {
            synchronized(lock) {
                lastValidated = false
                lastValidatedNetwork = null
                _status.value = NetworkStatus.Offline
            }
        }
    }

    init {
        evaluateNetwork(emitChange = false)
        registered = runCatching {
            connectivityManager?.registerDefaultNetworkCallback(callback)
            connectivityManager != null
        }.getOrDefault(false)
    }

    override fun refresh() {
        evaluateNetwork(emitChange = true)
    }

    override fun dispose() {
        if (registered) {
            registered = false
            runCatching {
                connectivityManager?.unregisterNetworkCallback(callback)
            }
        }
    }

    private fun evaluateNetwork(
        network: Network? = connectivityManager?.activeNetwork,
        emitChange: Boolean = true,
    ) {
        val cm = connectivityManager ?: run {
            synchronized(lock) {
                _status.value = NetworkStatus.Online
            }
            return
        }
        val target = network ?: run {
            synchronized(lock) {
                lastValidated = false
                lastValidatedNetwork = null
                _status.value = NetworkStatus.Offline
            }
            return
        }
        val caps = runCatching { cm.getNetworkCapabilities(target) }.getOrNull() ?: run {
            synchronized(lock) {
                lastValidated = false
                if (lastValidatedNetwork == target) {
                    lastValidatedNetwork = null
                }
                _status.value = NetworkStatus.Offline
            }
            return
        }
        evaluateCapabilities(target, caps, emitChange)
    }

    private fun evaluateCapabilities(
        network: Network,
        caps: NetworkCapabilities,
        emitChange: Boolean,
    ) {
        val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        val isValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        val online = hasInternet && isValidated

        val shouldEmit = synchronized(lock) {
            val emit = if (online) {
                emitChange && (!lastValidated || lastValidatedNetwork != network)
            } else {
                false
            }
            if (online) {
                lastValidated = true
                lastValidatedNetwork = network
                _status.value = NetworkStatus.Online
            } else {
                lastValidated = false
                if (lastValidatedNetwork == network) {
                    lastValidatedNetwork = null
                }
                _status.value = NetworkStatus.Offline
            }
            emit
        }
        if (shouldEmit) {
            _networkChanges.tryEmit(Unit)
        }
    }
}
