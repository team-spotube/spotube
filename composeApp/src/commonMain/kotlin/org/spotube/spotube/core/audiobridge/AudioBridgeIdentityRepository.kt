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

import co.touchlab.kermit.Logger
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class AudioBridgeIdentity(
    val deviceId: String,
    val ed25519PublicKey: String,
    val ed25519PrivateKey: String,
) {
    override fun toString(): String =
        "AudioBridgeIdentity(deviceId=$deviceId, ed25519PublicKey=$ed25519PublicKey, ed25519PrivateKey=<redacted>)"
}

/**
 * Manages the per-install LAN Audio Bridge Ed25519 identity outside `UserSettings`.
 * Generates all IDs and keypairs via CSPRNG (`AudioBridgeCrypto`).
 */
class AudioBridgeIdentityRepository(
    private val storage: AudioBridgeIdentityStorage,
    private val crypto: AudioBridgeCrypto,
) {
    private val logger = Logger.withTag("AudioBridgeIdentityRepository")
    private val mutex = Mutex()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @kotlin.concurrent.Volatile
    private var cached: AudioBridgeIdentity? = null

    fun peekCachedIdentity(): AudioBridgeIdentity? = cached

    suspend fun getOrCreateIdentity(): AudioBridgeIdentity {
        cached?.let { return it }
        return mutex.withLock {
            cached?.let { return it }
            val loaded = runCatching {
                storage.readIdentity()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { json.decodeFromString(AudioBridgeIdentity.serializer(), it) }
            }.onFailure { err ->
                logger.w(err) { "Stored Audio Bridge identity was unreadable; regenerating" }
            }.getOrNull()

            if (loaded != null &&
                loaded.deviceId.isNotBlank() &&
                loaded.ed25519PublicKey.isNotBlank() &&
                loaded.ed25519PrivateKey.isNotBlank()
            ) {
                cached = loaded
                return loaded
            }

            val keyPair = crypto.generateEd25519KeyPair()
            val deviceId = bytesToHex(crypto.randomBytes(16))
            val created = AudioBridgeIdentity(
                deviceId = deviceId,
                ed25519PublicKey = keyPair.publicB64,
                ed25519PrivateKey = keyPair.privateB64,
            )
            runCatching {
                storage.writeIdentity(json.encodeToString(AudioBridgeIdentity.serializer(), created))
            }.onFailure { err ->
                logger.w(err) { "Failed to persist Audio Bridge identity; keeping in-memory identity for this run" }
            }
            cached = created
            created
        }
    }
}
