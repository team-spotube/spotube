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

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import platform.Network.nw_interface_type_cellular
import platform.Network.nw_interface_type_wifi
import platform.Network.nw_interface_type_wired
import platform.Network.nw_path_get_status
import platform.Network.nw_path_monitor_cancel
import platform.Network.nw_path_monitor_create
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.Network.nw_path_status_satisfied
import platform.Network.nw_path_uses_interface_type
import platform.darwin.DISPATCH_QUEUE_PRIORITY_DEFAULT
import platform.darwin.dispatch_get_global_queue
import kotlin.concurrent.Volatile

class IosNetworkMonitor : NetworkMonitor {
    private val _status = MutableStateFlow(NetworkStatus.Online)
    override val status: StateFlow<NetworkStatus> = _status.asStateFlow()

    private val _networkChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    override val networkChanges: Flow<Unit> = _networkChanges.asSharedFlow()

    @Volatile
    private var lastSatisfied: Boolean? = null

    @Volatile
    private var lastInterfaceSignature: Int = 0

    private val monitor = nw_path_monitor_create()

    init {
        nw_path_monitor_set_update_handler(monitor) { path ->
            val satisfied = path != null && nw_path_get_status(path) == nw_path_status_satisfied
            val signature = if (satisfied && path != null) {
                var mask = 0
                if (nw_path_uses_interface_type(path, nw_interface_type_wifi)) mask = mask or 1
                if (nw_path_uses_interface_type(path, nw_interface_type_cellular)) mask = mask or 2
                if (nw_path_uses_interface_type(path, nw_interface_type_wired)) mask = mask or 4
                mask
            } else {
                0
            }

            val prevSatisfied = lastSatisfied
            val prevSignature = lastInterfaceSignature
            lastSatisfied = satisfied
            lastInterfaceSignature = signature

            _status.value = if (satisfied) NetworkStatus.Online else NetworkStatus.Offline
            if (satisfied && prevSatisfied != null && (!prevSatisfied || signature != prevSignature)) {
                _networkChanges.tryEmit(Unit)
            }
        }
        nw_path_monitor_set_queue(
            monitor,
            dispatch_get_global_queue(DISPATCH_QUEUE_PRIORITY_DEFAULT.toLong(), 0u)
        )
        nw_path_monitor_start(monitor)
    }

    override fun dispose() {
        nw_path_monitor_cancel(monitor)
    }
}
