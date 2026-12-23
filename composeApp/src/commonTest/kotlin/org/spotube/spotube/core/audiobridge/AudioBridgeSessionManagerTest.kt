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

import io.ktor.websocket.CloseReason
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.spotube.spotube.modules.settings.UserSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class AudioBridgeSessionManagerTest {
    private data class Harness(
        val manager: AudioBridgeSessionManager,
        val settings: FakeUserSettingsStore,
        val crypto: FakeAudioBridgeCrypto,
        val hostBridge: FakeHostBridge,
        val receiverBridge: FakeReceiverBridge,
        val identityRepo: AudioBridgeIdentityRepository,
        var nowMs: Long,
    )

    private fun TestScope.createHarness(
        hostingEnabled: Boolean = true,
        seed: Int = 10,
    ): Harness {
        val crypto = FakeAudioBridgeCrypto(seed)
        val settings = FakeUserSettingsStore(UserSettings(audioBridgeHostingEnabled = hostingEnabled))
        val identityRepo = AudioBridgeIdentityRepository(InMemoryIdentityStorage(), crypto)
        val hostBridge = FakeHostBridge(boundPort = 14771)
        val receiverBridge = FakeReceiverBridge()
        lateinit var harness: Harness
        val manager = AudioBridgeSessionManager(
            settingsStore = settings,
            identityRepository = identityRepo,
            crypto = crypto,
            hostBridge = hostBridge,
            receiverBridge = receiverBridge,
            clockMs = { harness.nowMs },
            scope = CoroutineScope(coroutineContext + SupervisorJob()),
        )
        harness = Harness(manager, settings, crypto, hostBridge, receiverBridge, identityRepo, nowMs = 1_000_000L)
        return harness
    }

    private suspend fun performClientHandshake(
        transport: AudioBridgeControlTransport,
        crypto: FakeAudioBridgeCrypto,
        clientDeviceId: String,
        clientIdentity: AudioBridgeIdentity,
        qrToken: String? = null,
        rememberDevice: Boolean = false,
        udpPort: Int = 15000,
    ): Pair<AudioBridgeMessage.ServerHello, Pair<AudioBridgeDerivedKeys, ByteArray>> {
        val rawHello = assertIs<AudioBridgeRawFrame.Text>(transport.receiveFrame())
        val serverHello = assertIs<AudioBridgeMessage.ServerHello>(
            AudioBridgeJson.decodeFromString(AudioBridgeMessage.serializer(), rawHello.text)
        )
        val clientX = crypto.generateX25519KeyPair()
        val clientNonce = encodeBase64(crypto.randomBytes(16))
        val transcript = buildHandshakeTranscript(
            protocolVersion = AudioBridgeConstants.PROTOCOL_VERSION,
            serverDeviceId = serverHello.serverDeviceId,
            clientDeviceId = clientDeviceId,
            serverPublicKey = serverHello.serverPublicKey,
            clientPublicKey = clientX.publicB64,
            serverNonce = serverHello.serverNonce,
            clientNonce = clientNonce,
            sessionId = serverHello.sessionId,
            selectedCodec = AudioBridgeConstants.CODEC_PCM_S16LE,
            frameDurationMs = serverHello.frameDurationMs,
        )
        val keys = crypto.deriveSessionKeys(clientX.privateB64, serverHello.serverPublicKey, transcript)
        val sig = crypto.signEd25519(clientIdentity.ed25519PrivateKey, transcript)
        val tokenProof = qrToken?.let {
            computeQrTokenProof(crypto, it, serverHello.serverDeviceId, clientDeviceId, clientX.publicB64, clientNonce)
        }
        val clientHello = AudioBridgeMessage.ClientHello(
            clientDeviceId = clientDeviceId,
            clientDeviceName = "Phone",
            clientPublicKey = clientX.publicB64,
            clientNonce = clientNonce,
            udpPort = udpPort,
            rememberDevice = rememberDevice,
            tokenProof = tokenProof,
            identityPublicKey = clientIdentity.ed25519PublicKey,
            identitySignature = sig,
        )
        transport.sendText(AudioBridgeJson.encodeToString(AudioBridgeMessage.serializer(), clientHello))
        return serverHello to (keys to transcript)
    }

    @Test
    fun qrTokenIsSingleUseHonorsRememberDeviceAndExpiresAfter120s() = runTest {
        val h = createHarness()
        val clientCrypto = FakeAudioBridgeCrypto(20)
        val clientIdRepo = AudioBridgeIdentityRepository(InMemoryIdentityStorage(), clientCrypto)
        val clientId = clientIdRepo.getOrCreateIdentity()

        // Generate QR URI
        val qr = h.manager.generateQrUri("192.168.1.50", 14769).getOrThrow()
        assertEquals(h.nowMs + 120_000L, qr.expiresAtMs)

        // First handshake succeeds with rememberDevice = false (one session only)
        val pair1 = InMemoryControlTransportPair()
        val hostJob1 = launch {
            h.manager.handleHostConnection(pair1.serverEndpoint, "192.168.1.77", clientId.deviceId, "Phone")
        }
        val (serverHello1, keysAndTranscript1) = performClientHandshake(
            pair1.clientEndpoint, clientCrypto, clientId.deviceId, clientId, qrToken = qr.uri.token, rememberDevice = false,
        )
        val acceptedRaw = assertIs<AudioBridgeRawFrame.Text>(pair1.clientEndpoint.receiveFrame())
        val accepted = assertIs<AudioBridgeMessage.SessionAccepted>(
            AudioBridgeJson.decodeFromString(AudioBridgeMessage.serializer(), acceptedRaw.text)
        )
        // Mutual QR auth: proof must verify WITH qrToken and fail WITHOUT qrToken.
        assertTrue(
            verifyServerProof(
                crypto = clientCrypto,
                authKey = keysAndTranscript1.first.authKey,
                transcript = keysAndTranscript1.second,
                providedProofB64 = accepted.serverProof,
                qrToken = qr.uri.token,
                serverDeviceId = serverHello1.serverDeviceId,
                serverPublicKey = serverHello1.serverPublicKey,
                serverNonce = serverHello1.serverNonce,
            ),
        )
        assertFalse(
            verifyServerProof(
                crypto = clientCrypto,
                authKey = keysAndTranscript1.first.authKey,
                transcript = keysAndTranscript1.second,
                providedProofB64 = accepted.serverProof,
            ),
            "QR-paired serverProof must not validate without binding qrToken",
        )
        assertTrue(h.settings.userSettings.value.allowedAudioBridgeDevices.isEmpty(), "rememberDevice=false must not persist device")
        assertNull(h.manager.activeQrTokenExpiryMs.value, "Single-use QR token must be invalidated immediately")

        // Close session 1 cleanly
        val stopEnv = signControlMessage(clientCrypto, keysAndTranscript1.first.controlKey, ControlDirection.CLIENT_TO_SERVER, 1L, AudioBridgeMessage.Stop())
        pair1.clientEndpoint.sendText(AudioBridgeJson.encodeToString(AudioBridgeMessage.serializer(), stopEnv))
        hostJob1.join()

        // Replaying the same QR token must fail
        val pair2 = InMemoryControlTransportPair()
        val hostJob2 = launch {
            h.manager.handleHostConnection(pair2.serverEndpoint, "192.168.1.77", clientId.deviceId, "Phone")
        }
        performClientHandshake(pair2.clientEndpoint, clientCrypto, clientId.deviceId, clientId, qrToken = qr.uri.token)
        val errRaw = assertIs<AudioBridgeRawFrame.Text>(pair2.clientEndpoint.receiveFrame())
        val err = assertIs<AudioBridgeMessage.Error>(AudioBridgeJson.decodeFromString(AudioBridgeMessage.serializer(), errRaw.text))
        assertEquals("invalid_qr_token", err.code)
        hostJob2.join()

        // Fresh QR token expired after 120s must fail
        val qr2 = h.manager.generateQrUri("192.168.1.50", 14769).getOrThrow()
        h.nowMs += 120_001L
        val pair3 = InMemoryControlTransportPair()
        val hostJob3 = launch {
            h.manager.handleHostConnection(pair3.serverEndpoint, "192.168.1.77", clientId.deviceId, "Phone")
        }
        performClientHandshake(pair3.clientEndpoint, clientCrypto, clientId.deviceId, clientId, qrToken = qr2.uri.token)
        val err3 = assertIs<AudioBridgeMessage.Error>(
            AudioBridgeJson.decodeFromString(
                AudioBridgeMessage.serializer(),
                assertIs<AudioBridgeRawFrame.Text>(pair3.clientEndpoint.receiveFrame()).text,
            )
        )
        assertEquals("invalid_qr_token", err3.code)
        hostJob3.join()

        // Fresh QR token with rememberDevice = true saves pinned Ed25519 key
        val qr3 = h.manager.generateQrUri("192.168.1.50", 14769).getOrThrow()
        val pair4 = InMemoryControlTransportPair()
        val hostJob4 = launch {
            h.manager.handleHostConnection(pair4.serverEndpoint, "192.168.1.77", clientId.deviceId, "Phone")
        }
        val (_, kt4) = performClientHandshake(
            pair4.clientEndpoint, clientCrypto, clientId.deviceId, clientId, qrToken = qr3.uri.token, rememberDevice = true,
        )
        assertIs<AudioBridgeMessage.SessionAccepted>(
            AudioBridgeJson.decodeFromString(
                AudioBridgeMessage.serializer(),
                assertIs<AudioBridgeRawFrame.Text>(pair4.clientEndpoint.receiveFrame()).text,
            )
        )
        assertEquals(1, h.settings.userSettings.value.allowedAudioBridgeDevices.size)
        assertEquals(clientId.ed25519PublicKey, h.settings.userSettings.value.allowedAudioBridgeDevices.first().pinnedPublicKey)

        val stop4 = signControlMessage(clientCrypto, kt4.first.controlKey, ControlDirection.CLIENT_TO_SERVER, 1L, AudioBridgeMessage.Stop())
        pair4.clientEndpoint.sendText(AudioBridgeJson.encodeToString(AudioBridgeMessage.serializer(), stop4))
        hostJob4.join()
    }

    @Test
    fun interactiveSasMatchesLocallyAllowAlwaysPinsKeyAndSpoofedIdCannotBypass() = runTest {
        val h = createHarness()
        val clientCrypto = FakeAudioBridgeCrypto(30)
        val clientId = AudioBridgeIdentityRepository(InMemoryIdentityStorage(), clientCrypto).getOrCreateIdentity()

        val pair1 = InMemoryControlTransportPair()
        val hostJob1 = launch {
            h.manager.handleHostConnection(pair1.serverEndpoint, "192.168.1.88", clientId.deviceId, "MyPhone")
        }
        val (_, kt1) = performClientHandshake(pair1.clientEndpoint, clientCrypto, clientId.deviceId, clientId)
        val waitFrame = assertIs<AudioBridgeRawFrame.Text>(pair1.clientEndpoint.receiveFrame())
        assertIs<AudioBridgeMessage.WaitingForPermission>(
            AudioBridgeJson.decodeFromString(AudioBridgeMessage.serializer(), waitFrame.text)
        )
        // Both sides derived identical 6-digit SAS locally
        val pending = h.manager.pendingPermissionRequests.value.single()
        assertEquals(kt1.first.sasCode, pending.sasCode)
        assertTrue(pending.sasCode.length == 6 && pending.sasCode.all(Char::isDigit))

        h.manager.resolvePermissionRequest(pending.requestId, AudioBridgePermissionDecision.ALLOW_ALWAYS)
        assertIs<AudioBridgeMessage.SessionAccepted>(
            AudioBridgeJson.decodeFromString(
                AudioBridgeMessage.serializer(),
                assertIs<AudioBridgeRawFrame.Text>(pair1.clientEndpoint.receiveFrame()).text,
            )
        )
        assertEquals(1, h.settings.userSettings.value.allowedAudioBridgeDevices.size)

        // End session 1
        pair1.clientEndpoint.sendText(
            AudioBridgeJson.encodeToString(
                AudioBridgeMessage.serializer(),
                signControlMessage(clientCrypto, kt1.first.controlKey, ControlDirection.CLIENT_TO_SERVER, 1L, AudioBridgeMessage.Stop()),
            )
        )
        hostJob1.join()

        // Reconnect with same pinned Ed25519 key succeeds without permission prompt
        val pair2 = InMemoryControlTransportPair()
        val hostJob2 = launch {
            h.manager.handleHostConnection(pair2.serverEndpoint, "192.168.1.88", clientId.deviceId, "MyPhone")
        }
        val (_, kt2) = performClientHandshake(pair2.clientEndpoint, clientCrypto, clientId.deviceId, clientId)
        assertIs<AudioBridgeMessage.SessionAccepted>(
            AudioBridgeJson.decodeFromString(
                AudioBridgeMessage.serializer(),
                assertIs<AudioBridgeRawFrame.Text>(pair2.clientEndpoint.receiveFrame()).text,
            )
        )
        assertTrue(h.manager.pendingPermissionRequests.value.isEmpty())

        // Spoofed client using the SAME clientDeviceId but DIFFERENT Ed25519 key cannot bypass & gets Busy while active
        val attackerCrypto = FakeAudioBridgeCrypto(999)
        val attackerKey = attackerCrypto.generateEd25519KeyPair()
        val attackerId = AudioBridgeIdentity(clientId.deviceId, attackerKey.publicB64, attackerKey.privateB64)
        val pairAttack = InMemoryControlTransportPair()
        val attackJob = launch {
            h.manager.handleHostConnection(pairAttack.serverEndpoint, "192.168.1.99", clientId.deviceId, "Spoofer")
        }
        performClientHandshake(pairAttack.clientEndpoint, attackerCrypto, clientId.deviceId, attackerId)
        assertIs<AudioBridgeMessage.Busy>(
            AudioBridgeJson.decodeFromString(
                AudioBridgeMessage.serializer(),
                assertIs<AudioBridgeRawFrame.Text>(pairAttack.clientEndpoint.receiveFrame()).text,
            )
        )
        attackJob.join()

        // Authenticated same-device Ed25519 reconnect DOES take over active session instead of Busy
        val pairTakeover = InMemoryControlTransportPair()
        val takeoverJob = launch {
            h.manager.handleHostConnection(pairTakeover.serverEndpoint, "192.168.1.88", clientId.deviceId, "MyPhone")
        }
        val (_, ktTakeover) = performClientHandshake(pairTakeover.clientEndpoint, clientCrypto, clientId.deviceId, clientId)
        val takeoverAccepted = assertIs<AudioBridgeMessage.SessionAccepted>(
            AudioBridgeJson.decodeFromString(
                AudioBridgeMessage.serializer(),
                assertIs<AudioBridgeRawFrame.Text>(pairTakeover.clientEndpoint.receiveFrame()).text,
            )
        )
        assertNotNull(takeoverAccepted)
        hostJob2.join() // old session terminated

        // Clean shutdown
        pairTakeover.clientEndpoint.sendText(
            AudioBridgeJson.encodeToString(
                AudioBridgeMessage.serializer(),
                signControlMessage(clientCrypto, ktTakeover.first.controlKey, ControlDirection.CLIENT_TO_SERVER, 1L, AudioBridgeMessage.Stop()),
            )
        )
        takeoverJob.join()
    }

    @Test
    fun heartbeatWatchdogStopsStaleSessionAfter10Seconds() = runTest {
        val h = createHarness()
        val clientCrypto = FakeAudioBridgeCrypto(40)
        val clientId = AudioBridgeIdentityRepository(InMemoryIdentityStorage(), clientCrypto).getOrCreateIdentity()
        val qr = h.manager.generateQrUri("192.168.1.50", 14769).getOrThrow()

        val pair = InMemoryControlTransportPair()
        val hostJob = launch {
            h.manager.handleHostConnection(pair.serverEndpoint, "192.168.1.77", clientId.deviceId, "Phone")
        }
        val (_, kt) = performClientHandshake(pair.clientEndpoint, clientCrypto, clientId.deviceId, clientId, qrToken = qr.uri.token)
        assertIs<AudioBridgeMessage.SessionAccepted>(
            AudioBridgeJson.decodeFromString(
                AudioBridgeMessage.serializer(),
                assertIs<AudioBridgeRawFrame.Text>(pair.clientEndpoint.receiveFrame()).text,
            )
        )
        assertTrue(h.hostBridge.running)

        // Send one valid heartbeat at +5s to confirm watchdog resets
        h.nowMs += 5_000L
        advanceTimeBy(5_000L)
        runCurrent()
        val hb = signControlMessage(
            clientCrypto, kt.first.controlKey, ControlDirection.CLIENT_TO_SERVER, 1L,
            AudioBridgeMessage.HeartbeatStats(0.1f, 2.0f, 40),
        )
        pair.clientEndpoint.sendText(AudioBridgeJson.encodeToString(AudioBridgeMessage.serializer(), hb))
        runCurrent()
        assertTrue(h.hostBridge.running)

        // Stay silent for >10s -> watchdog terminates session & stops UDP sender
        h.nowMs += 10_500L
        advanceTimeBy(11_000L)
        runCurrent()
        hostJob.join()
        assertTrue(!h.hostBridge.running, "UDP sender must stop when 10s heartbeat watchdog fires")
        assertEquals(CloseReason.Codes.GOING_AWAY.code, pair.serverCloseCode)
    }

    @Test
    fun boundedPermissionQueueAndDenyCooldownAndTimeouts() = runTest {
        val h = createHarness()
        val clientCrypto = FakeAudioBridgeCrypto(50)

        // Enqueue 4 pending permission requests (max queue size = 4)
        val pairs = List(5) { InMemoryControlTransportPair() }
        val jobs = (0 until 4).map { idx ->
            val id = AudioBridgeIdentityRepository(InMemoryIdentityStorage(), FakeAudioBridgeCrypto(51 + idx)).getOrCreateIdentity()
            val j = launch {
                h.manager.handleHostConnection(pairs[idx].serverEndpoint, "192.168.1.${10 + idx}", id.deviceId, "Dev$idx")
            }
            performClientHandshake(pairs[idx].clientEndpoint, clientCrypto, id.deviceId, id)
            assertIs<AudioBridgeMessage.WaitingForPermission>(
                AudioBridgeJson.decodeFromString(
                    AudioBridgeMessage.serializer(),
                    assertIs<AudioBridgeRawFrame.Text>(pairs[idx].clientEndpoint.receiveFrame()).text,
                )
            )
            j
        }
        assertEquals(4, h.manager.pendingPermissionRequests.value.size)

        // 5th concurrent request gets Busy without overwriting any of the 4 queued items
        val fifthId = AudioBridgeIdentityRepository(InMemoryIdentityStorage(), FakeAudioBridgeCrypto(60)).getOrCreateIdentity()
        val fifthJob = launch {
            h.manager.handleHostConnection(pairs[4].serverEndpoint, "192.168.1.99", fifthId.deviceId, "Dev5")
        }
        performClientHandshake(pairs[4].clientEndpoint, clientCrypto, fifthId.deviceId, fifthId)
        assertIs<AudioBridgeMessage.Busy>(
            AudioBridgeJson.decodeFromString(
                AudioBridgeMessage.serializer(),
                assertIs<AudioBridgeRawFrame.Text>(pairs[4].clientEndpoint.receiveFrame()).text,
            )
        )
        fifthJob.join()
        assertEquals(4, h.manager.pendingPermissionRequests.value.size)

        // Deny request #0 -> puts 192.168.1.10 on 30s cooldown
        val req0 = h.manager.pendingPermissionRequests.value.first()
        h.manager.resolvePermissionRequest(req0.requestId, AudioBridgePermissionDecision.DENY)
        jobs[0].join()

        val retryPair = InMemoryControlTransportPair()
        val retryJob = launch {
            h.manager.handleHostConnection(retryPair.serverEndpoint, "192.168.1.10", fifthId.deviceId, "Retry")
        }
        performClientHandshake(retryPair.clientEndpoint, clientCrypto, fifthId.deviceId, fifthId)
        val cooldownErr = assertIs<AudioBridgeMessage.Error>(
            AudioBridgeJson.decodeFromString(
                AudioBridgeMessage.serializer(),
                assertIs<AudioBridgeRawFrame.Text>(retryPair.clientEndpoint.receiveFrame()).text,
            )
        )
        assertEquals("deny_cooldown", cooldownErr.code)
        retryJob.join()

        // Remaining 3 requests time out after 30s permission dialog timeout
        h.nowMs += 31_000L
        advanceTimeBy(31_000L)
        runCurrent()
        jobs.drop(1).forEach { it.join() }
        assertTrue(h.manager.pendingPermissionRequests.value.isEmpty())
    }

    @Test
    fun rejectsDisabledHostingBinaryFramesAndOversizedFrames() = runTest {
        val hDisabled = createHarness(hostingEnabled = false)
        val p0 = InMemoryControlTransportPair()
        hDisabled.manager.handleHostConnection(p0.serverEndpoint, "192.168.1.5", "dev1", "Phone")
        assertEquals(CloseReason.Codes.VIOLATED_POLICY.code, p0.serverCloseCode)

        val h = createHarness(hostingEnabled = true)
        val pBin = InMemoryControlTransportPair()
        val jBin = launch {
            h.manager.handleHostConnection(pBin.serverEndpoint, "192.168.1.5", "dev1", "Phone")
        }
        pBin.clientEndpoint.receiveFrame() // ServerHello
        pBin.sendRawFromClient(AudioBridgeRawFrame.BinaryRejected)
        val binErr = assertIs<AudioBridgeMessage.Error>(
            AudioBridgeJson.decodeFromString(
                AudioBridgeMessage.serializer(),
                assertIs<AudioBridgeRawFrame.Text>(pBin.clientEndpoint.receiveFrame()).text,
            )
        )
        assertEquals("binary_frame", binErr.code)
        jBin.join()

        val pBig = InMemoryControlTransportPair()
        val jBig = launch {
            h.manager.handleHostConnection(pBig.serverEndpoint, "192.168.1.5", "dev1", "Phone")
        }
        pBig.clientEndpoint.receiveFrame() // ServerHello
        pBig.sendRawFromClient(AudioBridgeRawFrame.Text("x".repeat(5000), 5000))
        val bigErr = assertIs<AudioBridgeMessage.Error>(
            AudioBridgeJson.decodeFromString(
                AudioBridgeMessage.serializer(),
                assertIs<AudioBridgeRawFrame.Text>(pBig.clientEndpoint.receiveFrame()).text,
            )
        )
        assertEquals("frame_too_large", bigErr.code)
        jBig.join()
    }

    @Test
    fun clientSurfacesHostCloseReasonInsteadOfTimeout() = runTest {
        val crypto = FakeAudioBridgeCrypto(70)
        val settings = FakeUserSettingsStore(UserSettings(audioBridgeHostingEnabled = false))
        val identityRepo = AudioBridgeIdentityRepository(InMemoryIdentityStorage(), crypto)
        val closedTransport = object : AudioBridgeControlTransport {
            private var returned = false
            override suspend fun sendText(text: String) = Unit
            override suspend fun receiveFrame(): AudioBridgeRawFrame? {
                if (returned) return null
                returned = true
                return AudioBridgeRawFrame.Closed(CloseReason.Codes.VIOLATED_POLICY.code, "Invalid peer IP")
            }
            override suspend fun close(code: Short, reason: String) = Unit
        }
        val manager = AudioBridgeSessionManager(
            settingsStore = settings,
            identityRepository = identityRepo,
            crypto = crypto,
            hostBridge = FakeHostBridge(boundPort = 14771),
            receiverBridge = FakeReceiverBridge(),
            clockMs = { 1_000_000L },
            scope = CoroutineScope(coroutineContext + SupervisorJob()),
            clientTransportDialer = { _, _, _, _ -> closedTransport },
        )

        manager.connectToHost(
            host = "192.168.1.20",
            port = 14769,
            hostDisplayName = "Laptop",
        )
        runCurrent()

        val state = assertIs<AudioBridgeReceiverState.Error>(manager.receiverState.value)
        assertTrue(state.message.contains("Invalid peer IP"), "Expected host rejection reason, got: ${state.message}")
    }

    @Test
    fun hostTerminatesSessionAndReportsErrorWhenSenderStopsUnexpectedly() = runTest {
        val h = createHarness()
        val clientCrypto = FakeAudioBridgeCrypto(80)
        val clientId = AudioBridgeIdentityRepository(InMemoryIdentityStorage(), clientCrypto).getOrCreateIdentity()
        val qr = h.manager.generateQrUri("192.168.1.50", 14769).getOrThrow()

        val pair = InMemoryControlTransportPair()
        val hostJob = launch {
            h.manager.handleHostConnection(pair.serverEndpoint, "192.168.1.77", clientId.deviceId, "Phone")
        }
        performClientHandshake(pair.clientEndpoint, clientCrypto, clientId.deviceId, clientId, qrToken = qr.uri.token)
        assertIs<AudioBridgeMessage.SessionAccepted>(
            AudioBridgeJson.decodeFromString(
                AudioBridgeMessage.serializer(),
                assertIs<AudioBridgeRawFrame.Text>(pair.clientEndpoint.receiveFrame()).text,
            )
        )
        assertTrue(h.hostBridge.running)

        // Simulate Rust sender exiting after Ready probe timeout
        h.hostBridge.running = false
        h.hostBridge.lastError = "Timed out waiting for authenticated UDP Ready probe"
        advanceTimeBy(600L)
        runCurrent()
        hostJob.join()

        val hostState = assertIs<AudioBridgeHostState.Error>(h.manager.hostState.value)
        assertTrue(hostState.message.contains("Ready probe"))
        assertEquals(CloseReason.Codes.INTERNAL_ERROR.code, pair.serverCloseCode)
    }

    @Test
    fun clientSurfacesReceiverEngineErrorInsteadOfStayingConnected() = runTest {
        val hostCrypto = FakeAudioBridgeCrypto(90)
        val hostIdRepo = AudioBridgeIdentityRepository(InMemoryIdentityStorage(), hostCrypto)
        val hostSettings = FakeUserSettingsStore(UserSettings(audioBridgeHostingEnabled = true))
        val hostBridge = FakeHostBridge(boundPort = 14770)
        val hostManager = AudioBridgeSessionManager(
            settingsStore = hostSettings,
            identityRepository = hostIdRepo,
            crypto = hostCrypto,
            hostBridge = hostBridge,
            receiverBridge = FakeReceiverBridge(),
            clockMs = { 1_000_000L },
            scope = CoroutineScope(coroutineContext + SupervisorJob()),
        )
        val qr = hostManager.generateQrUri("192.168.1.50", 14769).getOrThrow()

        val pair = InMemoryControlTransportPair()
        val clientCrypto = FakeAudioBridgeCrypto(91)
        val clientIdRepo = AudioBridgeIdentityRepository(InMemoryIdentityStorage(), clientCrypto)
        val clientIdentity = clientIdRepo.getOrCreateIdentity()
        val clientReceiver = FakeReceiverBridge(localUdpPort = 15001)
        val clientManager = AudioBridgeSessionManager(
            settingsStore = FakeUserSettingsStore(UserSettings(audioBridgeHostingEnabled = false)),
            identityRepository = clientIdRepo,
            crypto = clientCrypto,
            hostBridge = FakeHostBridge(boundPort = 14771),
            receiverBridge = clientReceiver,
            clockMs = { 1_000_000L },
            scope = CoroutineScope(coroutineContext + SupervisorJob()),
            clientTransportDialer = { _, _, _, _ -> pair.clientEndpoint },
        )

        val hostJob = launch {
            hostManager.handleHostConnection(pair.serverEndpoint, "192.168.1.77", clientIdentity.deviceId, "Phone")
        }
        clientManager.connectFromQrUri(qr.uriString, rememberDevice = false, hostDisplayName = "Laptop")
        runCurrent()
        assertIs<AudioBridgeReceiverState.Connected>(clientManager.receiverState.value)

        // Simulate Android receiver engine failing asynchronously
        clientReceiver.emitStats(
            AudioBridgeReceiverStats(
                status = ReceiverPlaybackStatus.ERROR,
                lastError = "NetworkOnMainThreadException",
            )
        )
        runCurrent()
        hostJob.join()

        val clientState = assertIs<AudioBridgeReceiverState.Error>(clientManager.receiverState.value)
        assertEquals("receiver_error", clientState.code)
        assertTrue(clientState.message.contains("NetworkOnMainThreadException"))
    }
}
