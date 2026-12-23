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

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AudioBridgeProtocolTest {
    @Test
    fun sha256MatchesNistTestVectors() {
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            bytesToHex(sha256(ByteArray(0))),
        )
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            bytesToHex(sha256("abc".encodeToByteArray())),
        )
        assertEquals(
            "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
            bytesToHex(sha256("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq".encodeToByteArray())),
        )
    }

    @Test
    fun buildHandshakeTranscriptMatchesExactCanonicalByteLayout() {
        val transcript = buildHandshakeTranscript(
            protocolVersion = 1,
            serverDeviceId = "srv",
            clientDeviceId = "cli",
            serverPublicKey = "SPUB",
            clientPublicKey = "CPUB",
            serverNonce = "SN",
            clientNonce = "CN",
            sessionId = 0x11223344u,
            selectedCodec = 0,
            frameDurationMs = 5,
        )

        val expected = byteArrayOf(
            0x00, 0x00, 0x00, 0x01, // protocolVersion = 1
            0x00, 0x00, 0x00, 0x03, 's'.code.toByte(), 'r'.code.toByte(), 'v'.code.toByte(),
            0x00, 0x00, 0x00, 0x03, 'c'.code.toByte(), 'l'.code.toByte(), 'i'.code.toByte(),
            0x00, 0x00, 0x00, 0x04, 'S'.code.toByte(), 'P'.code.toByte(), 'U'.code.toByte(), 'B'.code.toByte(),
            0x00, 0x00, 0x00, 0x04, 'C'.code.toByte(), 'P'.code.toByte(), 'U'.code.toByte(), 'B'.code.toByte(),
            0x00, 0x00, 0x00, 0x02, 'S'.code.toByte(), 'N'.code.toByte(),
            0x00, 0x00, 0x00, 0x02, 'C'.code.toByte(), 'N'.code.toByte(),
            0x11, 0x22, 0x33, 0x44, // sessionId u32BE
            0x00, // selectedCodec u8
            0x05, // frameDurationMs u8
        )
        assertContentEquals(expected, transcript)
    }

    @Test
    fun waitingForPermissionWireJsonContainsNoSasCode() {
        val encoded = AudioBridgeJson.encodeToString(
            AudioBridgeMessage.serializer(),
            AudioBridgeMessage.WaitingForPermission("Waiting for approval"),
        )
        assertFalse("sasCode" in encoded, "WaitingForPermission must never carry plaintext sasCode on the wire")
        val decoded = AudioBridgeJson.decodeFromString(AudioBridgeMessage.serializer(), encoded)
        assertEquals(AudioBridgeMessage.WaitingForPermission("Waiting for approval"), decoded)
    }

    @Test
    fun signedControlEnvelopeRejectsReplayTamperAndReflectedDirection() {
        val crypto = FakeAudioBridgeCrypto(7)
        val controlKey = crypto.randomBytes(32)
        val hb = AudioBridgeMessage.HeartbeatStats(packetLossPct = 0.5f, jitterMs = 3.2f, bufferDepthMs = 40)

        val env1 = signControlMessage(crypto, controlKey, ControlDirection.CLIENT_TO_SERVER, 1L, hb)
        val decoded = verifyAndDecodeControlMessage(
            crypto = crypto,
            controlKey = controlKey,
            expectedDirection = ControlDirection.CLIENT_TO_SERVER,
            lastAcceptedCounter = 0L,
            envelope = env1,
        )
        assertEquals(hb, decoded)

        // Replay of same counter rejected
        assertNull(
            verifyAndDecodeControlMessage(
                crypto, controlKey, ControlDirection.CLIENT_TO_SERVER, 1L, env1,
            )
        )
        // Reflected direction rejected
        assertNull(
            verifyAndDecodeControlMessage(
                crypto, controlKey, ControlDirection.SERVER_TO_CLIENT, 0L, env1,
            )
        )
        // Tampered payload rejected
        val tampered = env1.copy(payloadJson = env1.payloadJson.replace("40", "99"))
        assertNull(
            verifyAndDecodeControlMessage(
                crypto, controlKey, ControlDirection.CLIENT_TO_SERVER, 0L, tampered,
            )
        )
    }

    @Test
    fun qrUriAcceptsPrivateAndLinkLocalIpv4AndBracketedIpv6() {
        val token = "AbCdEfGhIjKlMnOpQrStUvWx"
        val validUris = listOf(
            "spotube-bridge://connect?host=192.168.1.42&port=14769&token=$token&deviceId=dev1",
            "spotube-bridge://connect?host=10.0.0.5&port=1024&token=$token&deviceId=dev2",
            "spotube-bridge://connect?host=172.16.8.1&port=65535&token=$token&deviceId=dev3",
            "spotube-bridge://connect?host=169.254.10.20&port=14769&token=$token&deviceId=dev4",
            "spotube-bridge://connect?host=%5Bfd12%3A3456%3A%3A1%5D&port=14769&token=$token&deviceId=dev5",
            "spotube-bridge://connect?host=[fe80::1%25wlan0]&port=14769&token=$token&deviceId=dev6",
        )
        for (raw in validUris) {
            val parsed = AudioBridgeQrUri.parse(raw)
            assertTrue(parsed.isSuccess, "Expected valid QR URI: $raw (got ${parsed.exceptionOrNull()})")
        }

        // Roundtrip IPv6 builder -> parser brackets IPv6 automatically
        val builtV6 = AudioBridgeQrUri.build("fd00::abcd", 14769, token, "laptop-1").getOrThrow()
        assertEquals("[fd00::abcd]", builtV6.authorityHost)
        val reparsed = AudioBridgeQrUri.parse(builtV6.toUriString()).getOrThrow()
        assertEquals("fd00::abcd", reparsed.host)
        assertEquals(14769, reparsed.port)
        assertEquals(token, reparsed.token)
        assertEquals("laptop-1", reparsed.deviceId)
    }

    @Test
    fun qrUriRejectsPublicIpsHostnamesLoopbackBadPortsAndWeakTokens() {
        val token = "AbCdEfGhIjKlMnOpQrStUvWx"
        val invalidUris = listOf(
            // Wrong scheme / host
            "https://connect?host=192.168.1.10&port=14769&token=$token&deviceId=dev1",
            "spotube-bridge://evil?host=192.168.1.10&port=14769&token=$token&deviceId=dev1",
            // Public IPs
            "spotube-bridge://connect?host=8.8.8.8&port=14769&token=$token&deviceId=dev1",
            "spotube-bridge://connect?host=172.32.0.1&port=14769&token=$token&deviceId=dev1",
            "spotube-bridge://connect?host=[2001:4860:4860::8888]&port=14769&token=$token&deviceId=dev1",
            // Loopback & multicast
            "spotube-bridge://connect?host=127.0.0.1&port=14769&token=$token&deviceId=dev1",
            "spotube-bridge://connect?host=[::1]&port=14769&token=$token&deviceId=dev1",
            "spotube-bridge://connect?host=[ff02::1]&port=14769&token=$token&deviceId=dev1",
            // Hostnames
            "spotube-bridge://connect?host=laptop.local&port=14769&token=$token&deviceId=dev1",
            "spotube-bridge://connect?host=example.com&port=14769&token=$token&deviceId=dev1",
            // Unbracketed IPv6 in URI
            "spotube-bridge://connect?host=fd00::1&port=14769&token=$token&deviceId=dev1",
            // Port out of 1024..65535
            "spotube-bridge://connect?host=192.168.1.10&port=1023&token=$token&deviceId=dev1",
            "spotube-bridge://connect?host=192.168.1.10&port=65536&token=$token&deviceId=dev1",
            "spotube-bridge://connect?host=192.168.1.10&port=80&token=$token&deviceId=dev1",
            // Weak / short token (< 128 bits = 22 base64url chars)
            "spotube-bridge://connect?host=192.168.1.10&port=14769&token=shorttoken&deviceId=dev1",
            // Missing deviceId
            "spotube-bridge://connect?host=192.168.1.10&port=14769&token=$token&deviceId=",
        )
        for (raw in invalidUris) {
            assertTrue(AudioBridgeQrUri.parse(raw).isFailure, "Expected invalid QR URI to be rejected: $raw")
        }
    }

    @Test
    fun allowedUdpPeerIpRejectsUnspecifiedMulticastAndBroadcast() {
        assertEquals("192.168.1.20", normalizePeerIp("/192.168.1.20"))
        assertEquals("192.168.1.20", normalizePeerIp("::ffff:192.168.1.20"))
        assertEquals("::1", normalizePeerIp("[::1]"))
        assertEquals("fe80::1", normalizePeerIp("fe80::1%eth0"))

        assertTrue(isAllowedUdpPeerIp("192.168.1.20"))
        assertTrue(isAllowedUdpPeerIp("/192.168.1.20"))
        assertTrue(isAllowedUdpPeerIp("127.0.0.1"))
        assertTrue(isAllowedUdpPeerIp("[fd00::10]"))
        assertTrue(isAllowedUdpPeerIp("::1"))
        assertTrue(isAllowedUdpPeerIp("::ffff:192.168.1.20"))

        assertFalse(isAllowedUdpPeerIp("codename_alfa_laptop"))
        assertFalse(isAllowedUdpPeerIp("0.0.0.0"))
        assertFalse(isAllowedUdpPeerIp("::"))
        assertFalse(isAllowedUdpPeerIp("224.0.0.251"))
        assertFalse(isAllowedUdpPeerIp("239.255.255.250"))
        assertFalse(isAllowedUdpPeerIp("ff02::1"))
        assertFalse(isAllowedUdpPeerIp("255.255.255.255"))
        assertFalse(isAllowedUdpPeerIp("not-an-ip"))
    }

    @Test
    fun identityRepositoryPersistsRecoversAndRedactsPrivateKey() = runTest {
        val storage = InMemoryIdentityStorage()
        val crypto = FakeAudioBridgeCrypto(99)
        val repo1 = AudioBridgeIdentityRepository(storage, crypto)

        val id1 = repo1.getOrCreateIdentity()
        assertEquals(32, id1.deviceId.length)
        assertNotNull(storage.stored)
        assertFalse(id1.ed25519PrivateKey in id1.toString(), "toString() must redact private key")

        // Reload from storage produces identical identity
        val repo2 = AudioBridgeIdentityRepository(storage, crypto)
        assertEquals(id1, repo2.getOrCreateIdentity())

        // Corrupt storage gracefully regenerates
        storage.stored = "{corrupt json"
        val repo3 = AudioBridgeIdentityRepository(storage, crypto)
        val regenerated = repo3.getOrCreateIdentity()
        assertNotEquals(id1.deviceId, regenerated.deviceId)
    }

    @Test
    fun packetFlagPingIsDistinctBitmask() {
        assertEquals(0x20, AudioBridgeConstants.FLAG_PING)
        assertEquals(0, AudioBridgeConstants.FLAG_PING and AudioBridgeConstants.FLAG_SILENCE)
        assertEquals(0, AudioBridgeConstants.FLAG_PING and AudioBridgeConstants.CODEC_OPUS_RESERVED)
    }
}
