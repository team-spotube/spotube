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

package org.spotube.spotube.core.audiobridge

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.spotube.spotube.core.discovery.DeviceDiscoveryService
import org.spotube.spotube.core.discovery.DeviceDiscoveryStore
import org.spotube.spotube.core.discovery.DiscoveredDevice
import org.spotube.spotube.core.discovery.DiscoveryState
import org.spotube.spotube.core.discovery.parseDeviceTxtRecords
import org.spotube.spotube.core.server.isLoopbackHost
import org.spotube.spotube.modules.settings.AudioBridgeBufferPreset
import org.spotube.spotube.modules.settings.TrustedAudioBridgeDevice
import org.spotube.spotube.modules.settings.UserSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class DiscoveryAndSettingsTest {
    @Test
    fun parsesAudioBridgePlatformAndBridgeIdTxtRecords() {
        val full = parseDeviceTxtRecords(
            mapOf(
                DeviceDiscoveryService.TXT_DEVICE_ID to "rc-123".encodeToByteArray(),
                DeviceDiscoveryService.TXT_AUDIO_BRIDGE to "1".encodeToByteArray(),
                DeviceDiscoveryService.TXT_PLATFORM to "windows".encodeToByteArray(),
                DeviceDiscoveryService.TXT_BRIDGE_ID to "bridge-abc".encodeToByteArray(),
            )
        )
        assertEquals("rc-123", full.deviceId)
        assertTrue(full.audioBridge)
        assertEquals("windows", full.platform)
        assertEquals("bridge-abc", full.bridgeDeviceId)

        val legacy = parseDeviceTxtRecords(
            mapOf(DeviceDiscoveryService.TXT_DEVICE_ID to "legacy-1".encodeToByteArray())
        )
        assertEquals("legacy-1", legacy.deviceId)
        assertFalse(legacy.audioBridge)
        assertNull(legacy.platform)
        assertNull(legacy.bridgeDeviceId)
    }

    @Test
    fun deviceDiscoveryStoreSharesSingleUpstreamFlowAcrossMultipleCollectors() = runTest {
        var upstreamSubscriptions = 0
        val upstream = MutableSharedFlow<DiscoveryState>(extraBufferCapacity = 8)
        val store = DeviceDiscoveryStore(
            discoveryService = DeviceDiscoveryService(),
            scope = backgroundScope,
            stopTimeoutMs = 0L,
            discoverFlowProvider = {
                upstream.onSubscription { upstreamSubscriptions++ }
            },
        )

        val job1 = launch { store.state.collect {} }
        val job2 = launch { store.state.collect {} }
        runCurrent()
        assertEquals(1, upstreamSubscriptions, "Multiple collectors must share one mDNS browser")

        val laptop = DiscoveredDevice(
            name = "MyLaptop",
            type = DeviceDiscoveryService.SERVICE_TYPE,
            host = "192.168.1.40",
            port = 14769,
            deviceId = "dev-laptop",
            audioBridge = true,
            platform = "linux",
            bridgeDeviceId = "bridge-laptop",
        )
        upstream.emit(DiscoveryState.Resolved(laptop))
        runCurrent()
        assertEquals(laptop, store.state.value.devices[laptop.key])

        upstream.emit(DiscoveryState.Removed(laptop))
        runCurrent()
        assertTrue(store.state.value.devices.isEmpty())

        job1.cancel()
        job2.cancel()
        advanceUntilIdle()
    }

    @Test
    fun userSettingsDecodesLegacyJsonWithSafeAudioBridgeDefaults() {
        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
        val legacyJson = """{"allowRemoteControl":true,"playbackProxyServerPort":14769}"""
        val decoded = json.decodeFromString<UserSettings>(legacyJson)

        assertTrue(decoded.allowRemoteControl)
        assertFalse(decoded.audioBridgeHostingEnabled)
        assertEquals(AudioBridgeBufferPreset.LOW_LATENCY, decoded.audioBridgeBufferPreset)
        assertFalse(decoded.audioBridgeVirtualSinkEnabled)
        assertNull(decoded.audioBridgeOutputDeviceId)
        assertTrue(decoded.allowedAudioBridgeDevices.isEmpty())
        assertFalse(decoded.audioBridgeUplinkKeepAwakeEnabled)

        val trusted = TrustedAudioBridgeDevice(
            deviceId = "phone-1",
            deviceName = "Pixel",
            pinnedPublicKey = "pubB64==",
            pairedAtEpochMs = 1_700_000_000_000L,
        )
        val updated = decoded.copy(
            audioBridgeHostingEnabled = true,
            audioBridgeBufferPreset = AudioBridgeBufferPreset.LOW_LATENCY,
            allowedAudioBridgeDevices = listOf(trusted),
        )
        val roundTripped = json.decodeFromString<UserSettings>(json.encodeToString(updated))
        assertEquals(updated, roundTripped)

        // Verify backwards-compatible enum name deserialization & per-preset latency caps
        assertEquals(
            AudioBridgeBufferPreset.LOW_LATENCY,
            json.decodeFromString<UserSettings>("""{"audioBridgeBufferPreset":"LOW_LATENCY"}""").audioBridgeBufferPreset,
        )
        assertEquals(
            AudioBridgeBufferPreset.BALANCED,
            json.decodeFromString<UserSettings>("""{"audioBridgeBufferPreset":"BALANCED"}""").audioBridgeBufferPreset,
        )
        assertEquals(
            AudioBridgeBufferPreset.STABLE,
            json.decodeFromString<UserSettings>("""{"audioBridgeBufferPreset":"STABLE"}""").audioBridgeBufferPreset,
        )

        assertEquals(15, AudioBridgeBufferPreset.LOW_LATENCY.targetMs)
        assertEquals(75, AudioBridgeBufferPreset.LOW_LATENCY.maxScreenOnTargetMs)
        assertEquals(110, AudioBridgeBufferPreset.LOW_LATENCY.maxScreenOffTargetMs)
        assertEquals(20, AudioBridgeBufferPreset.LOW_LATENCY.maxHeadroomMs)

        assertEquals(35, AudioBridgeBufferPreset.BALANCED.targetMs)
        assertEquals(75, AudioBridgeBufferPreset.BALANCED.maxScreenOnTargetMs)
        assertEquals(110, AudioBridgeBufferPreset.BALANCED.maxScreenOffTargetMs)
        assertEquals(30, AudioBridgeBufferPreset.BALANCED.maxHeadroomMs)

        assertEquals(65, AudioBridgeBufferPreset.STABLE.targetMs)
        assertEquals(100, AudioBridgeBufferPreset.STABLE.maxScreenOnTargetMs)
        assertEquals(150, AudioBridgeBufferPreset.STABLE.maxScreenOffTargetMs)
        assertEquals(40, AudioBridgeBufferPreset.STABLE.maxHeadroomMs)
    }

    @Test
    fun isLoopbackHostAcceptsIpv4Ipv6AndMappedLoopbackAndRejectsLanPeers() {
        val allowed = listOf(
            "127.0.0.1",
            "127.0.0.2",
            "127.255.255.254",
            "::1",
            "[::1]",
            "0:0:0:0:0:0:0:1",
            "[0:0:0:0:0:0:0:1]",
            "::ffff:127.0.0.1",
            "[::ffff:127.0.0.1]",
            "::FFFF:127.1.2.3",
            "0:0:0:0:0:ffff:127.0.0.1",
            "::ffff:7f00:1",
        )
        for (host in allowed) {
            assertTrue(isLoopbackHost(host), "Expected loopback accepted: $host")
        }

        val rejected = listOf(
            "",
            "0.0.0.0",
            "192.168.1.10",
            "10.0.0.1",
            "172.16.0.1",
            "128.0.0.1",
            "127.0.0.1.evil.com",
            "127.999.0.1",
            "::ffff:192.168.1.10",
            "::ffff:c0a8:010a",
            "fe80::1",
            "fd00::1",
            "::",
        )
        for (host in rejected) {
            assertFalse(isLoopbackHost(host), "Expected non-loopback rejected: $host")
        }
    }
}
