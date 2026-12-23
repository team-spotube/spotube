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

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.spotube.spotube.PlatformType
import org.spotube.spotube.core.audiobridge.AudioBridgeCapabilities
import org.spotube.spotube.core.audiobridge.AudioBridgeConstants
import org.spotube.spotube.core.audiobridge.AudioBridgeHostBridge
import org.spotube.spotube.core.audiobridge.AudioBridgeHostState
import org.spotube.spotube.core.audiobridge.AudioBridgeIdentityRepository
import org.spotube.spotube.core.audiobridge.AudioBridgeOutputDevice
import org.spotube.spotube.core.audiobridge.AudioBridgeQrUri
import org.spotube.spotube.core.audiobridge.AudioBridgeReceiverBridge
import org.spotube.spotube.core.audiobridge.AudioBridgeReceiverState
import org.spotube.spotube.core.audiobridge.AudioBridgeReceiverStats
import org.spotube.spotube.core.audiobridge.AudioBridgeSessionManager
import org.spotube.spotube.core.audiobridge.QrPairingPayload
import org.spotube.spotube.core.audiobridge.ReceiverPlaybackStatus
import org.spotube.spotube.core.audiobridge.validatePrivateOrLinkLocalHost
import org.spotube.spotube.core.discovery.DeviceDiscoverySnapshot
import org.spotube.spotube.core.discovery.DeviceDiscoveryStore
import org.spotube.spotube.core.discovery.DiscoveredDevice
import org.spotube.spotube.core.discovery.preferredAdvertiseAddress
import org.spotube.spotube.core.i18n.getString
import org.spotube.spotube.core.remote.RemoteControlService
import org.spotube.spotube.core.server.LocalServer
import org.spotube.spotube.getPlatform
import org.spotube.spotube.modules.settings.TrustedAudioBridgeDevice
import org.spotube.spotube.modules.settings.UserSettingsStore
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.audio_bridge_host_qr_no_ip
import spotube.composeapp.generated.resources.audio_bridge_host_qr_no_port
import spotube.composeapp.generated.resources.audio_bridge_linux_flatpak_error
import spotube.composeapp.generated.resources.audio_bridge_receiver_manual_invalid
import spotube.composeapp.generated.resources.audio_bridge_receiver_notification_denied
import spotube.composeapp.generated.resources.audio_bridge_receiver_qr_error
import kotlin.math.roundToInt

data class AudioBridgeHostDeviceUi(
    val key: String,
    val name: String,
    val host: String,
    val port: Int,
    val platform: String?,
    val bridgeDeviceId: String?,
    val isConnected: Boolean,
    val isConnecting: Boolean,
)

data class AudioBridgeUiState(
    val canHostDesktopAudio: Boolean = false,
    val canReceiveAudio: Boolean = false,
    val supportsLinuxVirtualSink: Boolean = false,
    val supportsQrScanner: Boolean = false,
    val isWindows: Boolean = false,
    val isLinux: Boolean = false,
    // Host state
    val hostingEnabled: Boolean = false,
    val virtualSinkEnabled: Boolean = false,
    val selectedOutputDeviceId: String? = null,
    val outputDevices: List<AudioBridgeOutputDevice> = emptyList(),
    val hostState: AudioBridgeHostState = AudioBridgeHostState.Idle,
    val serverPort: Int? = null,
    val detectedLanIp: String? = null,
    val qrPayload: QrPairingPayload? = null,
    val showQrModal: Boolean = false,
    val qrError: String? = null,
    val showVirtualSinkFallbackError: Boolean = false,
    val hostError: String? = null,
    val trustedDevices: List<TrustedAudioBridgeDevice> = emptyList(),
    // Receiver state
    val discoveredHosts: List<AudioBridgeHostDeviceUi> = emptyList(),
    val receiverState: AudioBridgeReceiverState = AudioBridgeReceiverState.Disconnected,
    val receiverStats: AudioBridgeReceiverStats = AudioBridgeReceiverStats(),
    val uplinkKeepAwakeEnabled: Boolean = false,
    val rememberScannedDevice: Boolean = false,
    val showManualIpModal: Boolean = false,
    val manualIpInput: String = "",
    val manualPortInput: String = "14769",
    val manualIpError: String? = null,
    val receiverError: String? = null,
    val hostStatsFormattedLoss: String = "0.0",
    val hostStatsFormattedJitter: String = "0.0",
    val receiverStatsFormattedLoss: String = "0.0",
    val receiverStatsFormattedJitter: String = "0.0",
) {
    val isVisible: Boolean get() = canHostDesktopAudio || canReceiveAudio
    val showBluetoothWarning: Boolean get() = receiverStats.isBluetoothOutput
    val isReceiverActive: Boolean
        get() = receiverState is AudioBridgeReceiverState.Connecting ||
            receiverState is AudioBridgeReceiverState.WaitingForApproval ||
            receiverState is AudioBridgeReceiverState.Connected ||
            receiverState is AudioBridgeReceiverState.Reconnecting
    val isReceiverBuffering: Boolean
        get() = receiverStats.status == ReceiverPlaybackStatus.BUFFERING
}

class AudioBridgeViewModel(
    private val settingsStore: UserSettingsStore,
    private val localServerPortFlow: StateFlow<Int?>,
    private val discoveryStateFlow: StateFlow<DeviceDiscoverySnapshot>,
    private val sessionManager: AudioBridgeSessionManager,
    private val hostBridge: AudioBridgeHostBridge,
    private val receiverBridge: AudioBridgeReceiverBridge,
    private val capabilities: AudioBridgeCapabilities,
    private val identityRepository: AudioBridgeIdentityRepository,
    private val localRemoteDeviceIdProvider: () -> String,
    private val advertisedNameProvider: () -> String?,
    private val retryAdvertising: () -> Unit,
    private val platformType: PlatformType = getPlatform().type,
    private val advertiseAddressProvider: () -> String? = ::preferredAdvertiseAddress,
) : ViewModel() {

    constructor(
        settingsStore: UserSettingsStore,
        localServer: LocalServer,
        discoveryStore: DeviceDiscoveryStore,
        sessionManager: AudioBridgeSessionManager,
        hostBridge: AudioBridgeHostBridge,
        receiverBridge: AudioBridgeReceiverBridge,
        capabilities: AudioBridgeCapabilities,
        remoteControlService: RemoteControlService,
        identityRepository: AudioBridgeIdentityRepository,
    ) : this(
        settingsStore = settingsStore,
        localServerPortFlow = localServer.port,
        discoveryStateFlow = discoveryStore.state,
        sessionManager = sessionManager,
        hostBridge = hostBridge,
        receiverBridge = receiverBridge,
        capabilities = capabilities,
        identityRepository = identityRepository,
        localRemoteDeviceIdProvider = { remoteControlService.localDeviceId.value },
        advertisedNameProvider = { remoteControlService.advertisedName() },
        retryAdvertising = { remoteControlService.retryAdvertising() },
    )

    private val logger = Logger.withTag("AudioBridgeViewModel")

    private data class ModalState(
        val outputDevices: List<AudioBridgeOutputDevice> = emptyList(),
        val qrPayload: QrPairingPayload? = null,
        val showQrModal: Boolean = false,
        val qrError: String? = null,
        val showVirtualSinkFallbackError: Boolean = false,
        val hostError: String? = null,
        val rememberScannedDevice: Boolean = false,
        val showManualIpModal: Boolean = false,
        val manualIpInput: String = "",
        val manualPortInput: String = "14769",
        val manualIpError: String? = null,
        val receiverError: String? = null,
        val dismissedReceiverStatsError: String? = null,
    )

    private val _modals = MutableStateFlow(ModalState())

    val uiState: StateFlow<AudioBridgeUiState> = combine(
        settingsStore.userSettings,
        localServerPortFlow,
        discoveryStateFlow,
        combine(
            sessionManager.hostState,
            sessionManager.receiverState,
            receiverBridge.stats,
            ::Triple,
        ),
        _modals,
    ) { settings, port, discovery, (hostState, receiverState, receiverStats), modals ->
        val ownBridgeId = identityRepository.peekCachedIdentity()?.deviceId
        val ownRemoteId = localRemoteDeviceIdProvider().ifBlank { settings.remoteControlDeviceId }
        val ownName = advertisedNameProvider()

        val hosts = discovery.devices.values
            .asSequence()
            .filter { it.audioBridge && it.host.isNotBlank() && it.port > 0 }
            .filterNot { isSelf(it, ownRemoteId, ownBridgeId, ownName) }
            .map { device ->
                val connected = receiverState as? AudioBridgeReceiverState.Connected
                val connecting = receiverState as? AudioBridgeReceiverState.Connecting
                AudioBridgeHostDeviceUi(
                    key = device.key,
                    name = device.name.ifBlank { device.host },
                    host = device.host,
                    port = device.port,
                    platform = device.platform,
                    bridgeDeviceId = device.bridgeDeviceId,
                    isConnected = connected != null && connected.host == device.host && connected.port == device.port,
                    isConnecting = connecting != null && connecting.host == device.host && connecting.port == device.port,
                )
            }
            .sortedBy { it.name.lowercase() }
            .toList()

        val hostStats = (hostState as? AudioBridgeHostState.Streaming)?.latestStats
        val effectiveHostError = modals.hostError ?: (hostState as? AudioBridgeHostState.Error)?.message
        val visibleStatsError = receiverStats.lastError?.takeUnless { it == modals.dismissedReceiverStatsError }
        val effectiveReceiverError = modals.receiverError
            ?: (receiverState as? AudioBridgeReceiverState.Error)?.message
            ?: visibleStatsError

        AudioBridgeUiState(
            canHostDesktopAudio = capabilities.canHostDesktopAudio,
            canReceiveAudio = capabilities.canReceiveAudio,
            supportsLinuxVirtualSink = capabilities.supportsLinuxVirtualSink,
            supportsQrScanner = capabilities.supportsQrScanner,
            isWindows = platformType == PlatformType.Windows,
            isLinux = platformType == PlatformType.Linux,
            hostingEnabled = settings.audioBridgeHostingEnabled,
            virtualSinkEnabled = settings.audioBridgeVirtualSinkEnabled,
            selectedOutputDeviceId = settings.audioBridgeOutputDeviceId,
            outputDevices = modals.outputDevices,
            hostState = hostState,
            serverPort = port,
            detectedLanIp = advertiseAddressProvider(),
            qrPayload = modals.qrPayload,
            showQrModal = modals.showQrModal,
            qrError = modals.qrError,
            showVirtualSinkFallbackError = modals.showVirtualSinkFallbackError,
            hostError = effectiveHostError,
            trustedDevices = settings.allowedAudioBridgeDevices,
            discoveredHosts = hosts,
            receiverState = receiverState,
            receiverStats = receiverStats,
            uplinkKeepAwakeEnabled = settings.audioBridgeUplinkKeepAwakeEnabled,
            rememberScannedDevice = modals.rememberScannedDevice,
            showManualIpModal = modals.showManualIpModal,
            manualIpInput = modals.manualIpInput,
            manualPortInput = modals.manualPortInput,
            manualIpError = modals.manualIpError,
            receiverError = effectiveReceiverError,
            hostStatsFormattedLoss = formatOneDecimal(hostStats?.packetLossPct ?: 0f),
            hostStatsFormattedJitter = formatOneDecimal(hostStats?.jitterMs ?: 0f),
            receiverStatsFormattedLoss = formatOneDecimal(receiverStats.packetLossPct),
            receiverStatsFormattedJitter = formatOneDecimal(receiverStats.jitterMs),
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AudioBridgeUiState())

    init {
        if (capabilities.canHostDesktopAudio) {
            refreshOutputDevices()
        }
    }

    fun refreshOutputDevices() {
        if (!capabilities.canHostDesktopAudio) return
        viewModelScope.launch {
            hostBridge.listOutputDevices()
                .onSuccess { devices ->
                    _modals.update { it.copy(outputDevices = devices, hostError = null) }
                }
                .onFailure { err ->
                    logger.w(err) { "Unable to list Audio Bridge output devices" }
                }
        }
    }

    fun setHostingEnabled(enabled: Boolean) {
        viewModelScope.launch {
            val current = settingsStore.userSettings.value
            settingsStore.updateSettings(current.copy(audioBridgeHostingEnabled = enabled))
            sessionManager.onHostingEnabledChanged(enabled)
            if (enabled) {
                retryAdvertising()
                refreshOutputDevices()
            } else {
                _modals.update { it.copy(showQrModal = false, qrPayload = null, qrError = null) }
            }
        }
    }

    fun selectOutputDevice(deviceId: String?) {
        viewModelScope.launch {
            val current = settingsStore.userSettings.value
            settingsStore.updateSettings(current.copy(audioBridgeOutputDeviceId = deviceId))
        }
    }

    fun setVirtualSinkEnabled(enabled: Boolean) {
        viewModelScope.launch {
            val current = settingsStore.userSettings.value
            settingsStore.updateSettings(current.copy(audioBridgeVirtualSinkEnabled = enabled))
            if (!enabled) {
                _modals.update { it.copy(showVirtualSinkFallbackError = false) }
            } else if (platformType == PlatformType.Linux &&
                _modals.value.outputDevices.isEmpty()
            ) {
                // Keep hint available if sandbox blocks virtual sink later
                refreshOutputDevices()
            }
        }
    }

    fun reportVirtualSinkDenied() {
        viewModelScope.launch {
            val msg = getString(Res.string.audio_bridge_linux_flatpak_error)
            _modals.update { it.copy(showVirtualSinkFallbackError = true, hostError = msg) }
        }
    }

    fun stopHostSession() {
        viewModelScope.launch {
            sessionManager.stopHostingSession(reason = "host_stopped")
        }
    }

    fun revokeTrustedDevice(deviceId: String) {
        viewModelScope.launch {
            sessionManager.revokeTrustedDevice(deviceId)
        }
    }

    fun openQrModal() {
        _modals.update { it.copy(showQrModal = true, qrError = null) }
        regenerateQr()
    }

    fun dismissQrModal() {
        _modals.update { it.copy(showQrModal = false, qrError = null) }
    }

    fun regenerateQr() {
        viewModelScope.launch {
            val port = localServerPortFlow.value
            if (port == null || port !in AudioBridgeConstants.MIN_DYNAMIC_PORT..AudioBridgeConstants.MAX_PORT) {
                val msg = getString(Res.string.audio_bridge_host_qr_no_port)
                _modals.update { it.copy(qrPayload = null, qrError = msg) }
                return@launch
            }
            val hostIp = advertiseAddressProvider()?.trim().orEmpty()
            if (hostIp.isEmpty()) {
                val msg = getString(Res.string.audio_bridge_host_qr_no_ip)
                _modals.update { it.copy(qrPayload = null, qrError = msg) }
                return@launch
            }
            sessionManager.generateQrUri(host = hostIp, port = port)
                .onSuccess { payload ->
                    _modals.update { it.copy(qrPayload = payload, qrError = null) }
                }
                .onFailure { err ->
                    _modals.update { it.copy(qrPayload = null, qrError = err.message) }
                }
        }
    }

    fun setUplinkKeepAwakeEnabled(enabled: Boolean) {
        viewModelScope.launch {
            val current = settingsStore.userSettings.value
            settingsStore.updateSettings(current.copy(audioBridgeUplinkKeepAwakeEnabled = enabled))
            receiverBridge.updateUplinkKeepAwake(enabled)
        }
    }

    fun setRememberScannedDevice(remember: Boolean) {
        _modals.update { it.copy(rememberScannedDevice = remember) }
    }

    fun openManualIpModal() {
        val currentPort = localServerPortFlow.value?.toString() ?: "14769"
        _modals.update {
            it.copy(
                showManualIpModal = true,
                manualIpError = null,
                manualPortInput = it.manualPortInput.ifBlank { currentPort },
            )
        }
    }

    fun dismissManualIpModal() {
        _modals.update { it.copy(showManualIpModal = false, manualIpError = null) }
    }

    fun updateManualIpInput(value: String) {
        _modals.update { it.copy(manualIpInput = value, manualIpError = null) }
    }

    fun updateManualPortInput(value: String) {
        val filtered = value.filter(Char::isDigit).take(5)
        _modals.update { it.copy(manualPortInput = filtered, manualIpError = null) }
    }

    fun submitManualConnect() {
        viewModelScope.launch {
            val rawHost = _modals.value.manualIpInput.trim()
            val port = _modals.value.manualPortInput.trim().toIntOrNull()
            val normalizedHost = validatePrivateOrLinkLocalHost(rawHost, requireBracketsForIpv6 = false)
            if (normalizedHost == null ||
                port == null ||
                port !in AudioBridgeConstants.MIN_DYNAMIC_PORT..AudioBridgeConstants.MAX_PORT
            ) {
                val msg = getString(Res.string.audio_bridge_receiver_manual_invalid)
                _modals.update { it.copy(manualIpError = msg) }
                return@launch
            }
            if (!ensureNotificationPermission()) return@launch
            _modals.update { it.copy(showManualIpModal = false, manualIpError = null, receiverError = null) }
            sessionManager.connectToHost(
                host = normalizedHost,
                port = port,
                hostDisplayName = normalizedHost,
                rememberDevice = _modals.value.rememberScannedDevice,
            )
        }
    }

    fun connectToDiscoveredHost(key: String) {
        val device = discoveryStateFlow.value.devices[key] ?: return
        viewModelScope.launch {
            val normalizedHost = validatePrivateOrLinkLocalHost(device.host.trim(), requireBracketsForIpv6 = false)
            if (normalizedHost == null ||
                device.port !in AudioBridgeConstants.MIN_DYNAMIC_PORT..AudioBridgeConstants.MAX_PORT
            ) {
                val msg = getString(Res.string.audio_bridge_receiver_manual_invalid)
                _modals.update { it.copy(receiverError = msg) }
                return@launch
            }
            if (!ensureNotificationPermission()) return@launch
            _modals.update { it.copy(receiverError = null, dismissedReceiverStatsError = null) }
            sessionManager.connectToHost(
                host = normalizedHost,
                port = device.port,
                hostDisplayName = device.name.ifBlank { normalizedHost },
                expectedServerDeviceId = device.bridgeDeviceId,
                rememberDevice = _modals.value.rememberScannedDevice,
            )
        }
    }

    fun launchQrScanner() {
        viewModelScope.launch {
            val scanned = receiverBridge.scanQrCode()
            if (!scanned.isNullOrBlank()) {
                handleQrScanResult(scanned)
            } else if (!receiverBridge.hasCameraPermission()) {
                openManualIpModal()
            }
        }
    }

    fun handleQrScanResult(rawUri: String) {
        viewModelScope.launch {
            val parsed = AudioBridgeQrUri.parse(rawUri).getOrElse { err ->
                val msg = getString(Res.string.audio_bridge_receiver_qr_error, err.message ?: "")
                _modals.update { it.copy(receiverError = msg) }
                return@launch
            }
            if (!ensureNotificationPermission()) return@launch
            _modals.update { it.copy(receiverError = null) }
            sessionManager.connectFromQrUri(
                rawUri = parsed.toUriString(),
                rememberDevice = _modals.value.rememberScannedDevice,
                hostDisplayName = parsed.host,
            )
        }
    }

    fun handleDeepLinkUri(rawUri: String) {
        if (!rawUri.startsWith("${AudioBridgeConstants.QR_SCHEME}://", ignoreCase = true)) return
        handleQrScanResult(rawUri)
    }

    fun disconnectReceiver() {
        viewModelScope.launch {
            sessionManager.disconnectReceiver(reason = "user_disconnected")
        }
    }

    fun clearHostError() {
        sessionManager.clearHostError()
        _modals.update { it.copy(hostError = null, showVirtualSinkFallbackError = false) }
    }

    fun clearReceiverError() {
        sessionManager.clearReceiverError()
        val currentStatsErr = receiverBridge.stats.value.lastError
        _modals.update { it.copy(receiverError = null, dismissedReceiverStatsError = currentStatsErr) }
    }

    private suspend fun ensureNotificationPermission(): Boolean {
        if (receiverBridge.hasNotificationPermission()) return true
        val granted = receiverBridge.requestNotificationPermission()
        if (!granted) {
            val msg = getString(Res.string.audio_bridge_receiver_notification_denied)
            _modals.update { it.copy(receiverError = msg) }
        }
        return granted
    }

    private fun isSelf(
        device: DiscoveredDevice,
        ownRemoteId: String,
        ownBridgeId: String?,
        ownName: String?,
    ): Boolean {
        if (!ownBridgeId.isNullOrBlank() && device.bridgeDeviceId == ownBridgeId) return true
        if (ownRemoteId.isNotBlank() && device.deviceId == ownRemoteId) return true
        return !ownName.isNullOrBlank() && device.name == ownName
    }

    private fun formatOneDecimal(value: Float): String {
        val tenths = (value.coerceAtLeast(0f) * 10f).roundToInt()
        val whole = tenths / 10
        val frac = tenths % 10
        return "$whole.$frac"
    }
}
