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
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalEncodingApi::class)
class UniffiAudioBridgeCryptoTest {

    private val crypto = UniffiAudioBridgeCrypto()

    @Test
    fun realRustX25519HkdfTranscriptAndProofRoundtrip() {
        val serverX = crypto.generateX25519KeyPair()
        val clientX = crypto.generateX25519KeyPair()
        val serverNonce = Base64.encode(crypto.randomBytes(AudioBridgeConstants.NONCE_BYTES))
        val clientNonce = Base64.encode(crypto.randomBytes(AudioBridgeConstants.NONCE_BYTES))

        val transcript = buildHandshakeTranscript(
            protocolVersion = AudioBridgeConstants.PROTOCOL_VERSION,
            serverDeviceId = "server-dev-01",
            clientDeviceId = "client-dev-02",
            serverPublicKey = serverX.publicB64,
            clientPublicKey = clientX.publicB64,
            serverNonce = serverNonce,
            clientNonce = clientNonce,
            sessionId = 0x1234_5678u,
            selectedCodec = AudioBridgeConstants.CODEC_PCM_S16LE,
            frameDurationMs = AudioBridgeConstants.FRAME_DURATION_5MS,
        )

        val serverKeys = crypto.deriveSessionKeys(serverX.privateB64, clientX.publicB64, transcript)
        val clientKeys = crypto.deriveSessionKeys(clientX.privateB64, serverX.publicB64, transcript)

        assertEquals(32, serverKeys.s2rKey.size)
        assertEquals(32, serverKeys.controlKey.size)
        assertEquals(32, serverKeys.authKey.size)
        assertTrue(Regex("^[0-9]{6}$").matches(serverKeys.sasCode), "Expected 6-digit SAS, got ${serverKeys.sasCode}")

        assertContentEquals(serverKeys.s2rKey, clientKeys.s2rKey)
        assertContentEquals(serverKeys.controlKey, clientKeys.controlKey)
        assertContentEquals(serverKeys.authKey, clientKeys.authKey)
        assertEquals(serverKeys.sasCode, clientKeys.sasCode)

        // Mutating 1 byte of the transcript must produce distinct keys.
        val tamperedTranscript = transcript.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0x01).toByte() }
        val otherKeys = crypto.deriveSessionKeys(serverX.privateB64, clientX.publicB64, tamperedTranscript)
        assertFalse(serverKeys.s2rKey.contentEquals(otherKeys.s2rKey))
        assertFalse(serverKeys.authKey.contentEquals(otherKeys.authKey))

        // Server key confirmation proof over SHA-256(transcript).
        val serverProof = computeServerProof(crypto, serverKeys.authKey, transcript)
        assertTrue(verifyServerProof(crypto, clientKeys.authKey, transcript, serverProof))
        assertFalse(verifyServerProof(crypto, clientKeys.authKey, tamperedTranscript, serverProof))

        // QR HMAC proof roundtrip + mutual QR serverProof binding.
        val qrToken = encodeBase64UrlNoPad(crypto.randomBytes(AudioBridgeConstants.MIN_QR_TOKEN_BYTES))
        val qrServerProof = computeServerProof(
            crypto = crypto,
            authKey = serverKeys.authKey,
            transcript = transcript,
            qrToken = qrToken,
            serverDeviceId = "server-dev-01",
            serverPublicKey = serverX.publicB64,
            serverNonce = serverNonce,
        )
        assertTrue(
            verifyServerProof(
                crypto = crypto,
                authKey = clientKeys.authKey,
                transcript = transcript,
                providedProofB64 = qrServerProof,
                qrToken = qrToken,
                serverDeviceId = "server-dev-01",
                serverPublicKey = serverX.publicB64,
                serverNonce = serverNonce,
            ),
        )
        assertFalse(verifyServerProof(crypto, clientKeys.authKey, transcript, qrServerProof))
        assertFalse(
            verifyServerProof(
                crypto = crypto,
                authKey = clientKeys.authKey,
                transcript = transcript,
                providedProofB64 = qrServerProof,
                qrToken = "wrong-token-value-1234567890",
                serverDeviceId = "server-dev-01",
                serverPublicKey = serverX.publicB64,
                serverNonce = serverNonce,
            ),
        )
        val qrProof = computeQrTokenProof(
            crypto = crypto,
            qrToken = qrToken,
            serverDeviceId = "server-dev-01",
            clientDeviceId = "client-dev-02",
            clientPublicKey = clientX.publicB64,
            clientNonce = clientNonce,
        )
        assertTrue(
            verifyQrTokenProof(
                crypto = crypto,
                qrToken = qrToken,
                serverDeviceId = "server-dev-01",
                clientDeviceId = "client-dev-02",
                clientPublicKey = clientX.publicB64,
                clientNonce = clientNonce,
                providedProofB64 = qrProof,
            ),
        )
        assertFalse(
            verifyQrTokenProof(
                crypto = crypto,
                qrToken = "wrong-token-value-1234567890",
                serverDeviceId = "server-dev-01",
                clientDeviceId = "client-dev-02",
                clientPublicKey = clientX.publicB64,
                clientNonce = clientNonce,
                providedProofB64 = qrProof,
            ),
        )

        // Signed control envelope HMAC + monotonic counter + direction separation.
        val hb = AudioBridgeMessage.HeartbeatStats(packetLossPct = 0.25f, jitterMs = 3.5f, bufferDepthMs = 40)
        val signed = signControlMessage(crypto, clientKeys.controlKey, ControlDirection.CLIENT_TO_SERVER, 1L, hb)
        val verified = verifyAndDecodeControlMessage(
            crypto = crypto,
            controlKey = serverKeys.controlKey,
            expectedDirection = ControlDirection.CLIENT_TO_SERVER,
            lastAcceptedCounter = 0L,
            envelope = signed,
        )
        assertEquals(hb, verified)
        // Wrong direction rejected.
        assertNull(
            verifyAndDecodeControlMessage(
                crypto = crypto,
                controlKey = serverKeys.controlKey,
                expectedDirection = ControlDirection.SERVER_TO_CLIENT,
                lastAcceptedCounter = 0L,
                envelope = signed,
            ),
        )
        // Replayed counter rejected.
        assertNull(
            verifyAndDecodeControlMessage(
                crypto = crypto,
                controlKey = serverKeys.controlKey,
                expectedDirection = ControlDirection.CLIENT_TO_SERVER,
                lastAcceptedCounter = 1L,
                envelope = signed,
            ),
        )

        serverKeys.zeroize()
        clientKeys.zeroize()
    }

    @Test
    fun realRustEd25519TranscriptSignAndVerify() {
        val identity = crypto.generateEd25519KeyPair()
        val otherIdentity = crypto.generateEd25519KeyPair()
        val transcript = buildHandshakeTranscript(
            protocolVersion = AudioBridgeConstants.PROTOCOL_VERSION,
            serverDeviceId = "srv",
            clientDeviceId = "cli",
            serverPublicKey = "c2VydmVyLXB1Yg==",
            clientPublicKey = "Y2xpZW50LXB1Yg==",
            serverNonce = "c2VydmVyLW5vbmNl",
            clientNonce = "Y2xpZW50LW5vbmNl",
            sessionId = 42u,
            selectedCodec = AudioBridgeConstants.CODEC_PCM_S16LE,
            frameDurationMs = AudioBridgeConstants.FRAME_DURATION_5MS,
        )

        val sig = crypto.signEd25519(identity.privateB64, transcript)
        assertTrue(crypto.verifyEd25519(identity.publicB64, transcript, sig))
        assertFalse(crypto.verifyEd25519(otherIdentity.publicB64, transcript, sig))

        val altered = transcript.copyOf().also { it[0] = (it[0].toInt() xor 0xFF).toByte() }
        assertFalse(crypto.verifyEd25519(identity.publicB64, altered, sig))
        assertFalse(crypto.verifyEd25519("not-valid-base64!!!", transcript, sig))
    }

    @Test
    fun realRustRejectsWeakX25519KeyAndInvalidLength() {
        val myKeys = crypto.generateX25519KeyPair()
        val transcript = "spotube-test-transcript".encodeToByteArray()

        // RFC 7748 §6.1 all-zero public key -> WeakSharedSecret.
        val allZeroPub = Base64.encode(ByteArray(32))
        assertFailsWith<AudioBridgeException.WeakSharedSecret> {
            crypto.deriveSessionKeys(myKeys.privateB64, allZeroPub, transcript)
        }

        // Wrong key length (16 bytes instead of 32) -> InvalidKey.
        val shortPub = Base64.encode(ByteArray(16))
        assertFailsWith<AudioBridgeException.InvalidKey> {
            crypto.deriveSessionKeys(myKeys.privateB64, shortPub, transcript)
        }
    }

    @Test
    fun realRustConstantTimeEqAndRandomBytes() {
        val a = crypto.randomBytes(32)
        val b = crypto.randomBytes(32)
        assertEquals(32, a.size)
        assertEquals(32, b.size)
        assertNotEquals(Base64.encode(a), Base64.encode(b))
        assertTrue(crypto.constantTimeEq(a, a.copyOf()))
        assertFalse(crypto.constantTimeEq(a, b))
        assertFalse(crypto.constantTimeEq(a, a.copyOf(31)))
    }
}
