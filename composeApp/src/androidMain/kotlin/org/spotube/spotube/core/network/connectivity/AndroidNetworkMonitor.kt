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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class AndroidNetworkMonitor(context: Context) : NetworkMonitor {
    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val _status = MutableStateFlow(evaluateNetwork())
    override val status: StateFlow<NetworkStatus> = _status.asStateFlow()

    private var registered = false

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            _status.value = evaluateNetwork(network)
        }

        override fun onLost(network: Network) {
            _status.value = evaluateNetwork()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            _status.value = evaluateCapabilities(networkCapabilities)
        }

        override fun onUnavailable() {
            _status.value = NetworkStatus.Offline
        }
    }

    init {
        registered = runCatching {
            connectivityManager?.registerDefaultNetworkCallback(callback)
            connectivityManager != null
        }.getOrDefault(false)
    }

    override fun refresh() {
        _status.value = evaluateNetwork()
    }

    override fun dispose() {
        if (registered) {
            registered = false
            runCatching {
                connectivityManager?.unregisterNetworkCallback(callback)
            }
        }
    }

    private fun evaluateNetwork(network: Network? = connectivityManager?.activeNetwork): NetworkStatus {
        val cm = connectivityManager ?: return NetworkStatus.Online
        val target = network ?: return NetworkStatus.Offline
        val caps = runCatching { cm.getNetworkCapabilities(target) }.getOrNull() ?: return NetworkStatus.Offline
        return evaluateCapabilities(caps)
    }

    private fun evaluateCapabilities(caps: NetworkCapabilities): NetworkStatus {
        val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        val isValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        return if (hasInternet && isValidated) NetworkStatus.Online else NetworkStatus.Offline
    }
}
