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

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.spotube.spotube.modules.settings.AudioBridgeBufferPreset
import org.spotube.spotube.modules.settings.UserSettings
import org.spotube.spotube.modules.settings.UserSettingsStore
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Pure-Kotlin deterministic fake [AudioBridgeCrypto] for Wave 1 tests (prior to Rust UniFFI merge).
 * Implements real RFC 2104 HMAC-SHA256 + RFC 5869 HKDF-SHA256 using [sha256], symmetric commutative
 * DH over 32-byte keys (with RFC 7748 all-zero rejection), and deterministic Ed25519-like MAC signing
 * bound to each keypair's private/public key.
 */
@OptIn(ExperimentalEncodingApi::class)
internal class FakeAudioBridgeCrypto(seed: Int = 1) : AudioBridgeCrypto {
    private var counter: Long = seed.toLong() * 0x9E37_79B9_7F4A_7C15UL.toLong()

    override fun randomBytes(length: Int): ByteArray {
        val out = ByteArray(length)
        var filled = 0
        while (filled < length) {
            counter += 1L
            val block = sha256("fake-rng-$counter".encodeToByteArray())
            val take = minOf(block.size, length - filled)
            block.copyInto(out, filled, 0, take)
            filled += take
        }
        return out
    }

    override fun generateEd25519KeyPair(): AudioBridgeKeyPair {
        val priv = randomBytes(32)
        val pub = sha256("ed25519-pub".encodeToByteArray() + priv)
        return AudioBridgeKeyPair(publicB64 = Base64.encode(pub), privateB64 = Base64.encode(priv))
    }

    override fun generateX25519KeyPair(): AudioBridgeKeyPair {
        val priv = randomBytes(32)
        // Store pub = priv xor mask so fake DH(privA, pubB) == fake DH(privB, pubA)
        val pub = ByteArray(32) { i -> (priv[i].toInt() xor 0x5A).toByte() }
        return AudioBridgeKeyPair(publicB64 = Base64.encode(pub), privateB64 = Base64.encode(priv))
    }

    override fun deriveSessionKeys(
        myPrivateB64: String,
        peerPublicB64: String,
        transcript: ByteArray,
    ): AudioBridgeDerivedKeys {
        val myPriv = Base64.decode(myPrivateB64)
        val peerPub = Base64.decode(peerPublicB64)
        require(myPriv.size == 32 && peerPub.size == 32) { "Invalid X25519 key length" }
        if (peerPub.all { it == 0.toByte() }) {
            throw IllegalArgumentException("Weak all-zero shared secret")
        }
        val myPub = ByteArray(32) { i -> (myPriv[i].toInt() xor 0x5A).toByte() }
        // Commutative shared secret: XOR of both public keys hashed with domain tag
        val shared = sha256(ByteArray(32) { i -> (myPub[i].toInt() xor peerPub[i].toInt()).toByte() })

        val salt = sha256(transcript)
        val prk = hmacSha256(salt, shared)
        val s2rKey = hkdfExpand(prk, "spotube-bridge-v1-s2r-key".encodeToByteArray(), 32)
        val controlKey = hkdfExpand(prk, "spotube-bridge-v1-control-key".encodeToByteArray(), 32)
        val authKey = hkdfExpand(prk, "spotube-bridge-v1-auth".encodeToByteArray(), 32)
        val sasBytes = hkdfExpand(prk, "spotube-bridge-v1-sas".encodeToByteArray(), 4)
        val sasU32 = ((sasBytes[0].toUInt() and 0xFFu) shl 24) or
            ((sasBytes[1].toUInt() and 0xFFu) shl 16) or
            ((sasBytes[2].toUInt() and 0xFFu) shl 8) or
            (sasBytes[3].toUInt() and 0xFFu)
        val sasCode = (sasU32 % 1_000_000u).toString().padStart(6, '0')
        return AudioBridgeDerivedKeys(
            s2rKey = s2rKey,
            controlKey = controlKey,
            authKey = authKey,
            sasCode = sasCode,
        )
    }

    override fun signEd25519(privateB64: String, message: ByteArray): String {
        val priv = Base64.decode(privateB64)
        require(priv.size == 32) { "Invalid Ed25519 private key" }
        val pub = sha256("ed25519-pub".encodeToByteArray() + priv)
        val sig = hmacSha256(pub, "ed25519-sig".encodeToByteArray() + message)
        return Base64.encode(sig)
    }

    override fun verifyEd25519(publicB64: String, message: ByteArray, signatureB64: String): Boolean {
        val pub = runCatching { Base64.decode(publicB64) }.getOrNull() ?: return false
        val sig = runCatching { Base64.decode(signatureB64) }.getOrNull() ?: return false
        if (pub.size != 32) return false
        val expected = hmacSha256(pub, "ed25519-sig".encodeToByteArray() + message)
        return constantTimeEq(expected, sig)
    }

    override fun hmacSha256(key: ByteArray, message: ByteArray): ByteArray {
        val blockSize = 64
        val normalizedKey = if (key.size > blockSize) sha256(key) else key
        val oKeyPad = ByteArray(blockSize) { i -> ((normalizedKey.getOrNull(i)?.toInt() ?: 0) xor 0x5C).toByte() }
        val iKeyPad = ByteArray(blockSize) { i -> ((normalizedKey.getOrNull(i)?.toInt() ?: 0) xor 0x36).toByte() }
        val inner = sha256(iKeyPad + message)
        return sha256(oKeyPad + inner)
    }

    override fun constantTimeEq(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) {
            diff = diff or (a[i].toInt() xor b[i].toInt())
        }
        return diff == 0
    }

    private fun hkdfExpand(prk: ByteArray, info: ByteArray, length: Int): ByteArray {
        val out = ByteArray(length)
        var t = ByteArray(0)
        var offset = 0
        var counterByte = 1
        while (offset < length) {
            t = hmacSha256(prk, t + info + byteArrayOf(counterByte.toByte()))
            val copy = minOf(t.size, length - offset)
            t.copyInto(out, offset, 0, copy)
            offset += copy
            counterByte++
        }
        return out
    }
}

internal class InMemoryIdentityStorage(initial: String? = null) : AudioBridgeIdentityStorage {
    var stored: String? = initial
    override suspend fun readIdentity(): String? = stored
    override suspend fun writeIdentity(serialized: String) {
        stored = serialized
    }
}

internal class FakeUserSettingsStore(initial: UserSettings = UserSettings()) : UserSettingsStore {
    private val state = MutableStateFlow(initial)
    override val userSettings: StateFlow<UserSettings> = state.asStateFlow()
    override suspend fun updateSettings(newSettings: UserSettings) {
        state.value = newSettings
    }
}

internal class FakeHostBridge(
    var boundPort: Int = 14770,
    var startFailure: Throwable? = null,
) : AudioBridgeHostBridge {
    val startedConfigs = mutableListOf<AudioBridgeHostStartConfig>()
    var stopCount: Int = 0
    var running: Boolean = false
    var lastError: String? = null

    override suspend fun listOutputDevices(): Result<List<AudioBridgeOutputDevice>> =
        Result.success(listOf(AudioBridgeOutputDevice("default", "Default Output", isDefault = true, isVirtualCable = false)))

    override suspend fun startSender(config: AudioBridgeHostStartConfig): Result<Int> {
        startFailure?.let { return Result.failure(it) }
        startedConfigs += config
        running = true
        lastError = null
        return Result.success(boundPort)
    }

    override suspend fun stopSender() {
        stopCount++
        running = false
    }

    override fun senderStats(): AudioBridgeHostStats = AudioBridgeHostStats(
        isRunning = running,
        boundUdpPort = if (running) boundPort else 0,
        lastError = lastError,
    )

    override suspend fun cleanupOrphanVirtualSinks(): Boolean = true
}

internal class FakeReceiverBridge(
    var localUdpPort: Int = 15000,
) : AudioBridgeReceiverBridge {
    private val _stats = MutableStateFlow(AudioBridgeReceiverStats())
    override val stats: StateFlow<AudioBridgeReceiverStats> = _stats.asStateFlow()

    val startedConfigs = mutableListOf<AudioBridgeReceiverConfig>()
    var stopCount: Int = 0

    override suspend fun allocateUdpPort(): Result<Int> = Result.success(localUdpPort)

    override suspend fun startReceiver(config: AudioBridgeReceiverConfig): Result<Unit> {
        startedConfigs += config
        _stats.value = _stats.value.copy(status = ReceiverPlaybackStatus.STREAMING, bufferDepthMs = config.bufferPreset.targetMs)
        return Result.success(Unit)
    }

    override suspend fun updateBufferPreset(preset: AudioBridgeBufferPreset) = Unit
    override suspend fun updateUplinkKeepAwake(enabled: Boolean) = Unit

    override suspend fun stopReceiver() {
        stopCount++
        _stats.value = _stats.value.copy(status = ReceiverPlaybackStatus.IDLE)
    }

    fun emitStats(stats: AudioBridgeReceiverStats) {
        _stats.value = stats
    }

    override fun hasNotificationPermission(): Boolean = true
    override suspend fun requestNotificationPermission(): Boolean = true
}

internal class InMemoryControlTransportPair {
    private val clientToServer = Channel<AudioBridgeRawFrame>(Channel.UNLIMITED)
    private val serverToClient = Channel<AudioBridgeRawFrame>(Channel.UNLIMITED)

    var serverCloseCode: Short? = null
    var serverCloseReason: String? = null
    var clientCloseCode: Short? = null

    val serverEndpoint: AudioBridgeControlTransport = object : AudioBridgeControlTransport {
        override suspend fun sendText(text: String) {
            serverToClient.send(AudioBridgeRawFrame.Text(text, text.encodeToByteArray().size))
        }

        override suspend fun receiveFrame(): AudioBridgeRawFrame? =
            clientToServer.receiveCatching().getOrNull()

        override suspend fun close(code: Short, reason: String) {
            serverCloseCode = code
            serverCloseReason = reason
            serverToClient.close()
            clientToServer.close()
        }
    }

    val clientEndpoint: AudioBridgeControlTransport = object : AudioBridgeControlTransport {
        override suspend fun sendText(text: String) {
            clientToServer.send(AudioBridgeRawFrame.Text(text, text.encodeToByteArray().size))
        }

        override suspend fun receiveFrame(): AudioBridgeRawFrame? =
            serverToClient.receiveCatching().getOrNull()

        override suspend fun close(code: Short, reason: String) {
            clientCloseCode = code
            clientToServer.close()
            serverToClient.close()
        }
    }

    suspend fun sendRawFromClient(frame: AudioBridgeRawFrame) {
        clientToServer.send(frame)
    }
}
