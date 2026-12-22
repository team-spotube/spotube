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

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.spotube.spotube.modules.settings.AudioBridgeBufferPreset

class IosAudioBridgeCapabilities : AudioBridgeCapabilities {
    override val canHostDesktopAudio: Boolean = false
    override val canReceiveAudio: Boolean = false
    override val supportsLinuxVirtualSink: Boolean = false
    override val supportsQrScanner: Boolean = false
}

class IosAudioBridgeIdentityStorage : AudioBridgeIdentityStorage {
    private var cached: String? = null
    override suspend fun readIdentity(): String? = cached
    override suspend fun writeIdentity(serialized: String) {
        cached = serialized
    }
}

class IosAudioBridgeHostBridge : AudioBridgeHostBridge {
    override suspend fun listOutputDevices(): Result<List<AudioBridgeOutputDevice>> =
        Result.success(emptyList())

    override suspend fun startSender(config: AudioBridgeHostStartConfig): Result<Int> =
        Result.failure(UnsupportedOperationException("Audio Bridge host is not supported on iOS"))

    override suspend fun stopSender() = Unit
    override fun senderStats(): AudioBridgeHostStats = AudioBridgeHostStats()
    override suspend fun cleanupOrphanVirtualSinks(): Boolean = false
}

class IosAudioBridgeReceiverBridge : AudioBridgeReceiverBridge {
    private val _stats = MutableStateFlow(AudioBridgeReceiverStats())
    override val stats: StateFlow<AudioBridgeReceiverStats> = _stats.asStateFlow()

    override suspend fun allocateUdpPort(): Result<Int> =
        Result.failure(UnsupportedOperationException("Audio Bridge receiver is not supported on iOS"))

    override suspend fun startReceiver(config: AudioBridgeReceiverConfig): Result<Unit> =
        Result.failure(UnsupportedOperationException("Audio Bridge receiver is not supported on iOS"))

    override suspend fun updateBufferPreset(preset: AudioBridgeBufferPreset) = Unit
    override suspend fun updateUplinkKeepAwake(enabled: Boolean) = Unit
    override suspend fun stopReceiver() = Unit
    override fun hasNotificationPermission(): Boolean = true
    override suspend fun requestNotificationPermission(): Boolean = true
}
