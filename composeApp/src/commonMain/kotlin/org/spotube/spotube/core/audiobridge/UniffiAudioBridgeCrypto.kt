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

import uniffi.compose_app.AudioBridgeException
import uniffi.compose_app.audioBridgeConstantTimeEq
import uniffi.compose_app.audioBridgeDeriveSessionKeys
import uniffi.compose_app.audioBridgeGenerateEd25519Keypair
import uniffi.compose_app.audioBridgeGenerateX25519Keypair
import uniffi.compose_app.audioBridgeHmacSha256
import uniffi.compose_app.audioBridgeRandomBytes
import uniffi.compose_app.audioBridgeSignEd25519
import uniffi.compose_app.audioBridgeVerifyEd25519

/**
 * Production [AudioBridgeCrypto] backed by the shared Rust UniFFI library (`compose_app`).
 * Used once per session for handshake cryptography and control-channel HMAC on JVM, Android, and iOS.
 */
class UniffiAudioBridgeCrypto : AudioBridgeCrypto {
    override fun randomBytes(length: Int): ByteArray {
        require(length >= 0) { "randomBytes length must be non-negative: $length" }
        return audioBridgeRandomBytes(length.toUInt())
    }

    override fun generateEd25519KeyPair(): AudioBridgeKeyPair {
        val pair = audioBridgeGenerateEd25519Keypair()
        return AudioBridgeKeyPair(
            publicB64 = pair.publicB64,
            privateB64 = pair.privateB64,
        )
    }

    override fun generateX25519KeyPair(): AudioBridgeKeyPair {
        val pair = audioBridgeGenerateX25519Keypair()
        return AudioBridgeKeyPair(
            publicB64 = pair.publicB64,
            privateB64 = pair.privateB64,
        )
    }

    override fun deriveSessionKeys(
        myPrivateB64: String,
        peerPublicB64: String,
        transcript: ByteArray,
    ): AudioBridgeDerivedKeys {
        val derived = audioBridgeDeriveSessionKeys(
            myPrivateB64 = myPrivateB64,
            peerPublicB64 = peerPublicB64,
            transcript = transcript,
        )
        return AudioBridgeDerivedKeys(
            s2rKey = derived.s2rKey,
            controlKey = derived.controlKey,
            authKey = derived.authKey,
            sasCode = derived.sasCode,
        )
    }

    override fun signEd25519(privateB64: String, message: ByteArray): String =
        audioBridgeSignEd25519(privateB64 = privateB64, message = message)

    override fun verifyEd25519(
        publicB64: String,
        message: ByteArray,
        signatureB64: String,
    ): Boolean = try {
        audioBridgeVerifyEd25519(
            publicB64 = publicB64,
            message = message,
            signatureB64 = signatureB64,
        )
    } catch (_: AudioBridgeException) {
        false
    }

    override fun hmacSha256(key: ByteArray, message: ByteArray): ByteArray =
        audioBridgeHmacSha256(key = key, message = message)

    override fun constantTimeEq(a: ByteArray, b: ByteArray): Boolean =
        audioBridgeConstantTimeEq(a = a, b = b)
}
