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

import kotlinx.coroutines.flow.StateFlow
import org.spotube.spotube.modules.settings.AudioBridgeBufferPreset

object AudioBridgeConstants {
    const val PROTOCOL_VERSION = 1
    const val CODEC_PCM_S16LE = 0
    const val CODEC_OPUS_RESERVED = 1

    const val SAMPLE_RATE_HZ = 48_000
    const val CHANNELS = 2
    const val BIT_DEPTH = 16

    const val FRAME_DURATION_5MS = 5
    const val FRAME_DURATION_7MS = 7
    const val DEFAULT_FRAME_DURATION_MS = FRAME_DURATION_5MS

    const val DEFAULT_UDP_PORT_RANGE_START = 14770
    const val DEFAULT_UDP_PORT_RANGE_END = 14785

    const val MAX_CONTROL_FRAME_BYTES = 4_096
    const val HANDSHAKE_TIMEOUT_MS = 5_000L
    const val PERMISSION_DIALOG_TIMEOUT_MS = 30_000L
    const val DENY_COOLDOWN_MS = 30_000L
    const val HEARTBEAT_WATCHDOG_TIMEOUT_MS = 10_000L
    const val HEARTBEAT_INTERVAL_MS = 3_000L
    const val QR_TOKEN_TTL_MS = 120_000L
    const val MAX_PERMISSION_QUEUE_SIZE = 4
    const val RECONNECT_WINDOW_MS = 15_000L

    const val PACKET_MAGIC_0: Byte = 0x53 // 'S'
    const val PACKET_MAGIC_1: Byte = 0x42 // 'B'
    const val PACKET_HEADER_SIZE = 16
    const val AEAD_TAG_SIZE = 16
    const val FLAG_SILENCE = 0x10
    const val FLAG_PING = 0x20
    const val DIRECTION_S2R: Byte = 0x01
    const val DIRECTION_R2S: Byte = 0x02

    const val QR_SCHEME = "spotube-bridge"
    const val QR_HOST = "connect"
    const val MIN_DYNAMIC_PORT = 1024
    const val MAX_PORT = 65535
    const val MIN_QR_TOKEN_BYTES = 16
    const val NONCE_BYTES = 16
}

data class AudioBridgeKeyPair(
    val publicB64: String,
    val privateB64: String,
) {
    override fun toString(): String = "AudioBridgeKeyPair(publicB64=$publicB64, privateB64=<redacted>)"
}

data class AudioBridgeDerivedKeys(
    val s2rKey: ByteArray,
    val controlKey: ByteArray,
    val authKey: ByteArray,
    val sasCode: String,
) {
    fun zeroize() {
        s2rKey.fill(0)
        controlKey.fill(0)
        authKey.fill(0)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioBridgeDerivedKeys) return false
        return s2rKey.contentEquals(other.s2rKey) &&
            controlKey.contentEquals(other.controlKey) &&
            authKey.contentEquals(other.authKey) &&
            sasCode == other.sasCode
    }

    override fun hashCode(): Int {
        var result = s2rKey.contentHashCode()
        result = 31 * result + controlKey.contentHashCode()
        result = 31 * result + authKey.contentHashCode()
        result = 31 * result + sasCode.hashCode()
        return result
    }

    override fun toString(): String = "AudioBridgeDerivedKeys(sasCode=$sasCode, keys=<redacted>)"
}

/**
 * Cryptographic primitives for the LAN Audio Bridge handshake and control channel.
 * Backed by the shared Rust UniFFI library in production and fakeable in unit tests.
 */
interface AudioBridgeCrypto {
    fun randomBytes(length: Int): ByteArray
    fun generateEd25519KeyPair(): AudioBridgeKeyPair
    fun generateX25519KeyPair(): AudioBridgeKeyPair
    fun deriveSessionKeys(
        myPrivateB64: String,
        peerPublicB64: String,
        transcript: ByteArray,
    ): AudioBridgeDerivedKeys

    fun signEd25519(privateB64: String, message: ByteArray): String
    fun verifyEd25519(publicB64: String, message: ByteArray, signatureB64: String): Boolean
    fun hmacSha256(key: ByteArray, message: ByteArray): ByteArray
    fun constantTimeEq(a: ByteArray, b: ByteArray): Boolean
}

/**
 * Platform storage for the per-install Audio Bridge Ed25519 identity.
 * Stored outside `UserSettings` (e.g. `noBackupFilesDir` on Android, app data dir on desktop)
 * so private keys never leak through `UserSettings.toString()` or Android Auto Backup.
 */
interface AudioBridgeIdentityStorage {
    suspend fun readIdentity(): String?
    suspend fun writeIdentity(serialized: String)
}

interface AudioBridgeCapabilities {
    val canHostDesktopAudio: Boolean
    val canReceiveAudio: Boolean
    val supportsLinuxVirtualSink: Boolean
    val supportsQrScanner: Boolean
}

data class AudioBridgeOutputDevice(
    val id: String,
    val name: String,
    val isDefault: Boolean,
    val isVirtualCable: Boolean,
)

data class AudioBridgeHostStartConfig(
    val targetIp: String,
    val targetPort: Int,
    val udpPortRangeStart: Int = AudioBridgeConstants.DEFAULT_UDP_PORT_RANGE_START,
    val udpPortRangeEnd: Int = AudioBridgeConstants.DEFAULT_UDP_PORT_RANGE_END,
    val sessionId: UInt,
    val s2rKey: ByteArray,
    val frameDurationMs: Int = AudioBridgeConstants.DEFAULT_FRAME_DURATION_MS,
    val outputDeviceId: String? = null,
    val useVirtualSink: Boolean = false,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioBridgeHostStartConfig) return false
        return targetIp == other.targetIp &&
            targetPort == other.targetPort &&
            udpPortRangeStart == other.udpPortRangeStart &&
            udpPortRangeEnd == other.udpPortRangeEnd &&
            sessionId == other.sessionId &&
            s2rKey.contentEquals(other.s2rKey) &&
            frameDurationMs == other.frameDurationMs &&
            outputDeviceId == other.outputDeviceId &&
            useVirtualSink == other.useVirtualSink
    }

    override fun hashCode(): Int {
        var result = targetIp.hashCode()
        result = 31 * result + targetPort
        result = 31 * result + udpPortRangeStart
        result = 31 * result + udpPortRangeEnd
        result = 31 * result + sessionId.hashCode()
        result = 31 * result + s2rKey.contentHashCode()
        result = 31 * result + frameDurationMs
        result = 31 * result + (outputDeviceId?.hashCode() ?: 0)
        result = 31 * result + useVirtualSink.hashCode()
        return result
    }

    override fun toString(): String =
        "AudioBridgeHostStartConfig(targetIp=$targetIp, targetPort=$targetPort, sessionId=$sessionId, " +
            "frameDurationMs=$frameDurationMs, outputDeviceId=$outputDeviceId, useVirtualSink=$useVirtualSink, s2rKey=<redacted>)"
}

data class AudioBridgeHostStats(
    val isRunning: Boolean = false,
    val packetsSent: Long = 0L,
    val keepalivesSent: Long = 0L,
    val activeDeviceName: String? = null,
    val boundUdpPort: Int = 0,
    val lastError: String? = null,
    val diagnostics: String? = null,
)

interface AudioBridgeHostBridge {
    suspend fun listOutputDevices(): Result<List<AudioBridgeOutputDevice>>
    suspend fun startSender(config: AudioBridgeHostStartConfig): Result<Int>
    suspend fun stopSender()
    fun senderStats(): AudioBridgeHostStats
    suspend fun cleanupOrphanVirtualSinks(): Boolean
}

enum class ReceiverPlaybackStatus {
    IDLE,
    CONNECTING,
    BUFFERING,
    STREAMING,
    PAUSED_NOISY,
    PAUSED_AUDIO_FOCUS,
    RECONNECTING,
    ERROR,
}

data class AudioBridgeReceiverConfig(
    val hostIp: String,
    val hostName: String,
    val serverUdpPort: Int,
    val localUdpPort: Int,
    val sessionId: UInt,
    val s2rKey: ByteArray,
    val frameDurationMs: Int = AudioBridgeConstants.DEFAULT_FRAME_DURATION_MS,
    val sampleRate: Int = AudioBridgeConstants.SAMPLE_RATE_HZ,
    val channels: Int = AudioBridgeConstants.CHANNELS,
    val bitDepth: Int = AudioBridgeConstants.BIT_DEPTH,
    val bufferPreset: AudioBridgeBufferPreset = AudioBridgeBufferPreset.LOW_LATENCY,
    val uplinkKeepAwakeEnabled: Boolean = false,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioBridgeReceiverConfig) return false
        return hostIp == other.hostIp &&
            hostName == other.hostName &&
            serverUdpPort == other.serverUdpPort &&
            localUdpPort == other.localUdpPort &&
            sessionId == other.sessionId &&
            s2rKey.contentEquals(other.s2rKey) &&
            frameDurationMs == other.frameDurationMs &&
            sampleRate == other.sampleRate &&
            channels == other.channels &&
            bitDepth == other.bitDepth &&
            bufferPreset == other.bufferPreset &&
            uplinkKeepAwakeEnabled == other.uplinkKeepAwakeEnabled
    }

    override fun hashCode(): Int {
        var result = hostIp.hashCode()
        result = 31 * result + hostName.hashCode()
        result = 31 * result + serverUdpPort
        result = 31 * result + localUdpPort
        result = 31 * result + sessionId.hashCode()
        result = 31 * result + s2rKey.contentHashCode()
        result = 31 * result + frameDurationMs
        result = 31 * result + sampleRate
        result = 31 * result + channels
        result = 31 * result + bitDepth
        result = 31 * result + bufferPreset.hashCode()
        result = 31 * result + uplinkKeepAwakeEnabled.hashCode()
        return result
    }

    override fun toString(): String =
        "AudioBridgeReceiverConfig(hostIp=$hostIp, hostName=$hostName, serverUdpPort=$serverUdpPort, " +
            "localUdpPort=$localUdpPort, sessionId=$sessionId, frameDurationMs=$frameDurationMs, " +
            "bufferPreset=$bufferPreset, uplinkKeepAwakeEnabled=$uplinkKeepAwakeEnabled, s2rKey=<redacted>)"
}

data class AudioBridgeReceiverStats(
    val status: ReceiverPlaybackStatus = ReceiverPlaybackStatus.IDLE,
    val packetLossPct: Float = 0f,
    val jitterMs: Float = 0f,
    val bufferDepthMs: Int = 0,
    val estimatedLatencyMs: Int = 0,
    val isFastTrack: Boolean = true,
    val isBluetoothOutput: Boolean = false,
    val activeRouteName: String? = null,
    val lastError: String? = null,
    val diagnostics: String? = null,
)

interface AudioBridgeReceiverBridge {
    val stats: StateFlow<AudioBridgeReceiverStats>
    suspend fun allocateUdpPort(): Result<Int>
    suspend fun startReceiver(config: AudioBridgeReceiverConfig): Result<Unit>
    suspend fun updateBufferPreset(preset: AudioBridgeBufferPreset)
    suspend fun updateUplinkKeepAwake(enabled: Boolean)
    suspend fun stopReceiver()
    fun hasNotificationPermission(): Boolean
    suspend fun requestNotificationPermission(): Boolean
    fun hasCameraPermission(): Boolean = true
    suspend fun scanQrCode(): String? = null
}
