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

package org.spotube.spotube.core.discovery

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class DeviceDiscoverySnapshot(
    val devices: Map<String, DiscoveredDevice> = emptyMap(),
    val isDiscovering: Boolean = false,
    val error: String? = null,
)

/**
 * Ref-counted shared mDNS discovery stream so multiple ViewModels (`DevicesViewModel` and
 * `AudioBridgeViewModel`) share one underlying `DeviceDiscoveryService.discover()` browser
 * instead of spawning competing JmDNS / NsdManager instances.
 */
class DeviceDiscoveryStore(
    private val discoveryService: DeviceDiscoveryService,
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
    private val stopTimeoutMs: Long = 2_000L,
    private val discoverFlowProvider: () -> Flow<DiscoveryState> = { discoveryService.discover() },
) {
    private val logger = Logger.withTag("DeviceDiscoveryStore")

    val state: StateFlow<DeviceDiscoverySnapshot> = channelFlow {
        val discovered = linkedMapOf<String, DiscoveredDevice>()
        send(DeviceDiscoverySnapshot(devices = emptyMap(), isDiscovering = true, error = null))
        try {
            discoverFlowProvider().collect { event ->
                when (event) {
                    is DiscoveryState.Discovered -> {
                        launch {
                            runCatching { event.resolve() }
                                .onFailure { err ->
                                    if (err is CancellationException) throw err
                                    logger.w(err) { "Failed to resolve discovered device ${event.device.name}" }
                                }
                        }
                        discovered[event.device.key] = event.device.copy()
                        send(DeviceDiscoverySnapshot(devices = discovered.toMap(), isDiscovering = true))
                    }

                    is DiscoveryState.Resolved -> {
                        discovered[event.device.key] = event.device
                        send(DeviceDiscoverySnapshot(devices = discovered.toMap(), isDiscovering = true))
                    }

                    is DiscoveryState.Removed -> {
                        discovered.remove(event.device.key)
                        send(DeviceDiscoverySnapshot(devices = discovered.toMap(), isDiscovering = true))
                    }
                }
            }
            send(DeviceDiscoverySnapshot(devices = discovered.toMap(), isDiscovering = false))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.e(e) { "Shared device discovery failed" }
            send(
                DeviceDiscoverySnapshot(
                    devices = discovered.toMap(),
                    isDiscovering = false,
                    error = e.message ?: e::class.simpleName ?: "Discovery failed",
                )
            )
        }
    }.stateIn(
        scope = scope,
        started = SharingStarted.WhileSubscribed(stopTimeoutMillis = stopTimeoutMs, replayExpirationMillis = 0L),
        initialValue = DeviceDiscoverySnapshot(),
    )
}
