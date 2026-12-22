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

import com.appstractive.dnssd.DiscoveryEvent
import com.appstractive.dnssd.NetService
import com.appstractive.dnssd.createNetService
import com.appstractive.dnssd.discoverServices
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.text.decodeToString

data class DiscoveredDevice(
    val name: String,
    val type: String,
    val host: String,
    val port: Int,
    val deviceId: String,
    val audioBridge: Boolean = false,
    val platform: String? = null,
    val bridgeDeviceId: String? = null) {
    val key: String get() = "$name$type".replace(".", "")
}

internal data class ParsedDeviceTxt(
    val deviceId: String,
    val audioBridge: Boolean,
    val platform: String?,
    val bridgeDeviceId: String?)

internal fun parseDeviceTxtRecords(txt: Map<String, ByteArray?>): ParsedDeviceTxt {
    val deviceId = txt[DeviceDiscoveryService.TXT_DEVICE_ID]?.decodeToString().orEmpty()
    val rawAudioBridge = txt[DeviceDiscoveryService.TXT_AUDIO_BRIDGE]?.decodeToString()?.trim()
    val audioBridge = rawAudioBridge == "1" || rawAudioBridge.equals("true", ignoreCase = true)
    val platform = txt[DeviceDiscoveryService.TXT_PLATFORM]?.decodeToString()?.trim()?.takeIf { it.isNotEmpty() }
    val bridgeDeviceId = txt[DeviceDiscoveryService.TXT_BRIDGE_ID]?.decodeToString()?.trim()?.takeIf { it.isNotEmpty() }
    return ParsedDeviceTxt(
        deviceId = deviceId,
        audioBridge = audioBridge,
        platform = platform,
        bridgeDeviceId = bridgeDeviceId)
}

sealed interface DiscoveryState {
    /** [resolve] can block for seconds on desktop (JmDNS), so it's a suspend call that runs off the main thread. */
    data class Discovered(val device: DiscoveredDevice, val resolve: suspend () -> Unit) : DiscoveryState
    data class Resolved(val device: DiscoveredDevice) : DiscoveryState
    data class Removed(val device: DiscoveredDevice) : DiscoveryState
}

/**
 * Chooses the address other devices should dial. The platform's `host` is unreliable: on
 * Android it is a reverse-DNS name of the *first* resolved address, which is frequently an
 * IPv6 link-local address or a name a second phone can't resolve, so phone-to-phone
 * connections on the same Wi-Fi failed while desktop (IPv4) ones worked. Prefer a routable
 * IPv4 address, then any non-link-local address, and only then the reported host name.
 */
internal fun pickReachableHost(addresses: List<String>, fallbackHost: String): String {
    val cleaned = addresses.map { it.substringBefore('%').trim() }.filter { it.isNotEmpty() }
    fun isIpv4(a: String) = a.count { it == '.' } == 3 && a.none { it == ':' }
    fun isLinkLocal(a: String) = a.startsWith("169.254.") || a.startsWith("fe80", ignoreCase = true)
    return cleaned.firstOrNull { isIpv4(it) && !isLinkLocal(it) }
        ?: cleaned.firstOrNull { !isLinkLocal(it) }
        ?: fallbackHost
}

class DeviceDiscoveryService {
    companion object {
        const val SERVICE_TYPE = "_spotube-ctrl._tcp"
        const val TXT_DEVICE_ID = "deviceId"
        const val TXT_AUDIO_BRIDGE = "audioBridge"
        const val TXT_PLATFORM = "platform"
        const val TXT_BRIDGE_ID = "bridgeId"
    }

    /**
     * Runs on [Dispatchers.IO]: on desktop, cancelling the underlying flow calls the blocking
     * `JmDNS.close()` (it waits up to 5s for its shutdown), which froze the UI whenever the
     * collector was cancelled on the main thread.
     */
    fun discover(): Flow<DiscoveryState> = discoverServices(SERVICE_TYPE).map { event ->
        when (event) {
            is DiscoveryEvent.Discovered -> {
                val parsed = parseDeviceTxtRecords(event.service.txt)
                val device = DiscoveredDevice(
                    name = event.service.name,
                    type = event.service.type,
                    host = pickReachableHost(event.service.addresses, event.service.host),
                    port = event.service.port,
                    deviceId = parsed.deviceId,
                    audioBridge = parsed.audioBridge,
                    platform = parsed.platform,
                    bridgeDeviceId = parsed.bridgeDeviceId)
                DiscoveryState.Discovered(
                    device = device,
                    resolve = { withContext(Dispatchers.IO) { event.resolve() } })
            }

            is DiscoveryEvent.Resolved -> {
                val parsed = parseDeviceTxtRecords(event.service.txt)
                val device = DiscoveredDevice(
                    name = event.service.name,
                    type = event.service.type,
                    host = pickReachableHost(event.service.addresses, event.service.host),
                    port = event.service.port,
                    deviceId = parsed.deviceId,
                    audioBridge = parsed.audioBridge,
                    platform = parsed.platform,
                    bridgeDeviceId = parsed.bridgeDeviceId)
                DiscoveryState.Resolved(device = device)
            }

            is DiscoveryEvent.Removed -> {
                val device = DiscoveredDevice(
                    name = event.service.name,
                    type = event.service.type,
                    host = event.service.host,
                    port = event.service.port,
                    deviceId = "")
                DiscoveryState.Removed(device = device)
            }
        }
    }.flowOn(Dispatchers.IO)

    suspend fun advertise(
        name: String,
        port: Int,
        deviceId: String,
        registerTimeoutMs: Long = 5_000,
        extraTxt: Map<String, String> = emptyMap()): NetService {
        val service = createService(name, port, deviceId, extraTxt)
        service.register(timeoutInMs = registerTimeoutMs)
        return service
    }

    fun createService(
        name: String,
        port: Int,
        deviceId: String,
        extraTxt: Map<String, String> = emptyMap()): NetService = createNetService(
        type = SERVICE_TYPE,
        name = name,
        port = port,
        addresses = preferredAdvertiseAddress()?.let { listOf(it) },
        txt = mapOf(TXT_DEVICE_ID to deviceId) + extraTxt)
}