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

package org.spotube.spotube.modules.devices

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.spotube.spotube.PlatformType
import org.spotube.spotube.core.audiobridge.AudioBridgeCapabilities
import org.spotube.spotube.core.audiobridge.AudioBridgeHostBridge
import org.spotube.spotube.core.audiobridge.AudioBridgeHostStartConfig
import org.spotube.spotube.core.audiobridge.AudioBridgeHostState
import org.spotube.spotube.core.audiobridge.AudioBridgeHostStats
import org.spotube.spotube.core.audiobridge.AudioBridgeIdentityRepository
import org.spotube.spotube.core.audiobridge.AudioBridgeIdentityStorage
import org.spotube.spotube.core.audiobridge.AudioBridgeOutputDevice
import org.spotube.spotube.core.audiobridge.AudioBridgeReceiverBridge
import org.spotube.spotube.core.audiobridge.AudioBridgeReceiverConfig
import org.spotube.spotube.core.audiobridge.AudioBridgeReceiverStats
import org.spotube.spotube.core.audiobridge.AudioBridgeSessionManager
import org.spotube.spotube.core.audiobridge.FakeAudioBridgeCrypto
import org.spotube.spotube.core.discovery.DeviceDiscoverySnapshot
import org.spotube.spotube.core.discovery.DiscoveredDevice
import org.spotube.spotube.modules.settings.AudioBridgeBufferPreset
import org.spotube.spotube.modules.settings.TrustedAudioBridgeDevice
import org.spotube.spotube.modules.settings.UserSettings
import org.spotube.spotube.modules.settings.UserSettingsStore
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class AudioBridgeViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeSettingsStore(initial: UserSettings = UserSettings()) : UserSettingsStore {
        private val _state = MutableStateFlow(initial)
        override val userSettings: StateFlow<UserSettings> = _state.asStateFlow()
        override suspend fun updateSettings(settings: UserSettings) {
            _state.value = settings
        }
    }

    private class InMemoryIdentityStorage : AudioBridgeIdentityStorage {
        private var stored: String? = null
        override suspend fun readIdentity(): String? = stored
        override suspend fun writeIdentity(serialized: String) {
            stored = serialized
        }
    }

    private class FakeHostBridge : AudioBridgeHostBridge {
        var devices: List<AudioBridgeOutputDevice> = listOf(
            AudioBridgeOutputDevice("dev-1", "Speakers", isDefault = true, isVirtualCable = false),
            AudioBridgeOutputDevice("vb-1", "VB-Cable Input", isDefault = false, isVirtualCable = true),
        )
        var stopCount = 0
        override suspend fun listOutputDevices(): Result<List<AudioBridgeOutputDevice>> = Result.success(devices)
        override suspend fun startSender(config: AudioBridgeHostStartConfig): Result<Int> = Result.success(14770)
        override suspend fun stopSender() {
            stopCount++
        }
        override fun senderStats(): AudioBridgeHostStats = AudioBridgeHostStats()
        override suspend fun cleanupOrphanVirtualSinks(): Boolean = false
    }

    private class FakeReceiverBridge : AudioBridgeReceiverBridge {
        private val _stats = MutableStateFlow(AudioBridgeReceiverStats())
        override val stats: StateFlow<AudioBridgeReceiverStats> = _stats.asStateFlow()
        var lastPreset: AudioBridgeBufferPreset? = null
        var lastKeepAwake: Boolean? = null
        var notificationGranted = true
        override suspend fun allocateUdpPort(): Result<Int> = Result.success(45000)
        override suspend fun startReceiver(config: AudioBridgeReceiverConfig): Result<Unit> = Result.success(Unit)
        override suspend fun updateBufferPreset(preset: AudioBridgeBufferPreset) {
            lastPreset = preset
        }
        override suspend fun updateUplinkKeepAwake(enabled: Boolean) {
            lastKeepAwake = enabled
        }
        override suspend fun stopReceiver() = Unit
        override fun hasNotificationPermission(): Boolean = notificationGranted
        override suspend fun requestNotificationPermission(): Boolean = notificationGranted
    }

    private data class TestCaps(
        override val canHostDesktopAudio: Boolean = false,
        override val canReceiveAudio: Boolean = false,
        override val supportsLinuxVirtualSink: Boolean = false,
        override val supportsQrScanner: Boolean = false,
    ) : AudioBridgeCapabilities

    private fun createViewModel(
        settingsStore: FakeSettingsStore,
        capabilities: AudioBridgeCapabilities,
        platformType: PlatformType,
        portFlow: MutableStateFlow<Int?> = MutableStateFlow(8080),
        discoveryFlow: MutableStateFlow<DeviceDiscoverySnapshot> = MutableStateFlow(DeviceDiscoverySnapshot()),
        hostBridge: FakeHostBridge = FakeHostBridge(),
        receiverBridge: FakeReceiverBridge = FakeReceiverBridge(),
        lanIp: String? = "192.168.1.42",
        localRemoteId: String = "local-remote-id",
    ): AudioBridgeViewModel {
        val crypto = FakeAudioBridgeCrypto()
        val identityRepo = AudioBridgeIdentityRepository(InMemoryIdentityStorage(), crypto)
        val sessionManager = AudioBridgeSessionManager(
            settingsStore = settingsStore,
            identityRepository = identityRepo,
            crypto = crypto,
            hostBridge = hostBridge,
            receiverBridge = receiverBridge,
            httpClientFactory = null,
        )
        return AudioBridgeViewModel(
            settingsStore = settingsStore,
            localServerPortFlow = portFlow,
            discoveryStateFlow = discoveryFlow,
            sessionManager = sessionManager,
            hostBridge = hostBridge,
            receiverBridge = receiverBridge,
            capabilities = capabilities,
            identityRepository = identityRepo,
            localRemoteDeviceIdProvider = { localRemoteId },
            advertisedNameProvider = { "ThisPC" },
            retryAdvertising = {},
            platformType = platformType,
            advertiseAddressProvider = { lanIp },
        )
    }

    @Test
    fun unsupportedPlatformHidesAudioBridgeSection() = runTest(testDispatcher) {
        val vm = createViewModel(
            settingsStore = FakeSettingsStore(),
            capabilities = TestCaps(),
            platformType = PlatformType.IOS,
        )
        val job = launch { vm.uiState.collect {} }
        advanceUntilIdle()
        assertFalse(vm.uiState.value.isVisible)
        job.cancel()
    }

    @Test
    fun hostTogglingUpdatesSettingsAndQrGeneration() = runTest(testDispatcher) {
        val settingsStore = FakeSettingsStore()
        val vm = createViewModel(
            settingsStore = settingsStore,
            capabilities = TestCaps(canHostDesktopAudio = true),
            platformType = PlatformType.Windows,
            portFlow = MutableStateFlow(9090),
            lanIp = "192.168.1.55",
        )
        val job = launch { vm.uiState.collect {} }
        advanceUntilIdle()

        assertTrue(vm.uiState.value.isVisible)
        assertTrue(vm.uiState.value.isWindows)
        assertEquals(2, vm.uiState.value.outputDevices.size)

        vm.setHostingEnabled(true)
        advanceUntilIdle()
        assertTrue(settingsStore.userSettings.value.audioBridgeHostingEnabled)
        assertEquals(AudioBridgeHostState.HostingReady, vm.uiState.value.hostState)

        vm.openQrModal()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.showQrModal)
        val qr = vm.uiState.value.qrPayload
        assertNotNull(qr)
        assertEquals("192.168.1.55", qr.uri.host)
        assertEquals(9090, qr.uri.port)
        assertNull(vm.uiState.value.qrError)

        vm.setHostingEnabled(false)
        advanceUntilIdle()
        assertFalse(settingsStore.userSettings.value.audioBridgeHostingEnabled)
        assertFalse(vm.uiState.value.showQrModal)
        assertNull(vm.uiState.value.qrPayload)
        job.cancel()
    }

    @Test
    fun revokeTrustedDeviceRemovesItFromSettings() = runTest(testDispatcher) {
        val trustedA = TrustedAudioBridgeDevice("dev-a", "Pixel 9", "pub-a", 100L)
        val trustedB = TrustedAudioBridgeDevice("dev-b", "Galaxy S24", "pub-b", 200L)
        val settingsStore = FakeSettingsStore(
            UserSettings(allowedAudioBridgeDevices = listOf(trustedA, trustedB))
        )
        val vm = createViewModel(
            settingsStore = settingsStore,
            capabilities = TestCaps(canHostDesktopAudio = true),
            platformType = PlatformType.Linux,
        )
        val job = launch { vm.uiState.collect {} }
        advanceUntilIdle()

        assertEquals(2, vm.uiState.value.trustedDevices.size)
        vm.revokeTrustedDevice("dev-a")
        advanceUntilIdle()
        assertEquals(listOf(trustedB), vm.uiState.value.trustedDevices)
        job.cancel()
    }

    @Test
    fun receiverFiltersOnlyAudioBridgeHostsAndExcludesSelf() = runTest(testDispatcher) {
        val discoveryFlow = MutableStateFlow(
            DeviceDiscoverySnapshot(
                devices = mapOf(
                    "remote-only" to DiscoveredDevice("TV", "_spotube-ctrl._tcp", "192.168.1.10", 8080, "tv-1", audioBridge = false),
                    "self" to DiscoveredDevice("ThisPC", "_spotube-ctrl._tcp", "192.168.1.11", 8080, "local-remote-id", audioBridge = true),
                    "laptop" to DiscoveredDevice("WorkLaptop", "_spotube-ctrl._tcp", "192.168.1.12", 8080, "lap-1", audioBridge = true, platform = "windows"),
                )
            )
        )
        val receiverBridge = FakeReceiverBridge()
        val settingsStore = FakeSettingsStore()
        val vm = createViewModel(
            settingsStore = settingsStore,
            capabilities = TestCaps(canReceiveAudio = true, supportsQrScanner = true),
            platformType = PlatformType.Android,
            discoveryFlow = discoveryFlow,
            receiverBridge = receiverBridge,
        )
        val job = launch { vm.uiState.collect {} }
        advanceUntilIdle()

        val hosts = vm.uiState.value.discoveredHosts
        assertEquals(1, hosts.size)
        assertEquals("WorkLaptop", hosts.first().name)
        assertEquals("192.168.1.12", hosts.first().host)

        vm.setBufferPreset(AudioBridgeBufferPreset.LOW_LATENCY)
        vm.setUplinkKeepAwakeEnabled(true)
        advanceUntilIdle()
        assertEquals(AudioBridgeBufferPreset.LOW_LATENCY, settingsStore.userSettings.value.audioBridgeBufferPreset)
        assertEquals(AudioBridgeBufferPreset.LOW_LATENCY, receiverBridge.lastPreset)
        assertTrue(settingsStore.userSettings.value.audioBridgeUplinkKeepAwakeEnabled)
        assertEquals(true, receiverBridge.lastKeepAwake)
        job.cancel()
    }
}
