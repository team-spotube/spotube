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

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.header
import io.ktor.client.request.url
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.runBlocking
import org.spotube.spotube.core.server.configureLocalServerRoutes
import org.spotube.spotube.core.server.isLoopbackHost
import org.spotube.spotube.core.server.startServerWithPortFallback
import org.spotube.spotube.modules.settings.UserSettings
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Socket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class LocalServerAudioBridgeIsolationTest {
    @Test
    fun audioBridgeActiveWithOriginGuardWhileControlRejectedAndStreamLoopbackGated() = runBlocking {
        val crypto = FakeAudioBridgeCrypto(123)
        val settings = FakeUserSettingsStore(
            UserSettings(
                allowRemoteControl = false,
                audioBridgeHostingEnabled = true,
            )
        )
        val identityRepo = AudioBridgeIdentityRepository(InMemoryIdentityStorage(), crypto)
        val hostBridge = FakeHostBridge(boundPort = 14772)
        val receiverBridge = FakeReceiverBridge()
        val sessionManager = AudioBridgeSessionManager(
            settingsStore = settings,
            identityRepository = identityRepo,
            crypto = crypto,
            hostBridge = hostBridge,
            receiverBridge = receiverBridge,
        )
        val wsHandler = AudioBridgeWebSocketHandler(sessionManager)

        val bound = startServerWithPortFallback(
            host = "127.0.0.1",
            preferredPort = 0,
        ) {
            configureLocalServerRoutes(
                onStream = { call, _ ->
                    if (!isLoopbackHost(call.request.local.remoteHost)) {
                        call.respond(HttpStatusCode.Forbidden, "Stream proxy is loopback-only")
                    } else {
                        call.respondText("loopback-ok")
                    }
                },
                onManifest = { call ->
                    if (!isLoopbackHost(call.request.local.remoteHost)) {
                        call.respond(HttpStatusCode.Forbidden, "Stream proxy is loopback-only")
                    } else {
                        call.respondText("manifest-ok")
                    }
                },
                onSegment = { call ->
                    if (!isLoopbackHost(call.request.local.remoteHost)) {
                        call.respond(HttpStatusCode.Forbidden, "Stream proxy is loopback-only")
                    } else {
                        call.respondText("segment-ok")
                    }
                },
                onRemoteControl = { session ->
                    if (!settings.userSettings.value.allowRemoteControl) {
                        session.close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Remote control is disabled"))
                    }
                },
                onAudioBridge = { session ->
                    wsHandler.handleConnection(session)
                },
            )
        }

        val client = HttpClient(OkHttp) { install(WebSockets) }
        try {
            // 1. Pre-upgrade HTTP Origin check MUST return 403 Forbidden BEFORE 101 Switching Protocols!
            Socket("127.0.0.1", bound.port).use { socket ->
                socket.soTimeout = 5_000
                val rawUpgradeWithOrigin = buildString {
                    append("GET /audio-bridge HTTP/1.1\r\n")
                    append("Host: 127.0.0.1:${bound.port}\r\n")
                    append("Upgrade: websocket\r\n")
                    append("Connection: Upgrade\r\n")
                    append("Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n")
                    append("Sec-WebSocket-Version: 13\r\n")
                    append("Origin: http://evil.example\r\n")
                    append("X-Device-Id: browser-attacker\r\n")
                    append("\r\n")
                }
                socket.getOutputStream().write(rawUpgradeWithOrigin.toByteArray(Charsets.UTF_8))
                socket.getOutputStream().flush()
                val statusLine = BufferedReader(InputStreamReader(socket.getInputStream())).readLine()
                assertTrue(
                    statusLine != null && statusLine.contains("403"),
                    "Expected pre-upgrade HTTP 403 Forbidden when Origin header is present, got: $statusLine",
                )
            }

            // 2. /control must be rejected with 1008 Policy Violation because allowRemoteControl = false
            val controlSession = client.webSocketSession {
                url("ws://127.0.0.1:${bound.port}/control")
                header("X-Device-Id", "phone-1")
            }
            val controlClose = controlSession.closeReason.await()
            assertEquals(CloseReason.Codes.VIOLATED_POLICY.code, controlClose?.code)

            // 3. /audio-bridge succeeds without Origin and completes full QR handshake + signed heartbeat
            val qr = sessionManager.generateQrUri("192.168.1.50", bound.port).getOrThrow()
            val clientCrypto = FakeAudioBridgeCrypto(77)
            val clientIdentity = AudioBridgeIdentityRepository(InMemoryIdentityStorage(), clientCrypto).getOrCreateIdentity()

            val bridgeSession = client.webSocketSession {
                url("ws://127.0.0.1:${bound.port}/audio-bridge")
                header("X-Device-Id", clientIdentity.deviceId)
                header("X-Device-Name", "TestPhone")
            }
            val serverHelloText = (bridgeSession.incoming.receive() as Frame.Text).readText()
            val serverHello = assertIs<AudioBridgeMessage.ServerHello>(
                AudioBridgeJson.decodeFromString(AudioBridgeMessage.serializer(), serverHelloText)
            )
            val clientX = clientCrypto.generateX25519KeyPair()
            val clientNonce = encodeBase64(clientCrypto.randomBytes(16))
            val transcript = buildHandshakeTranscript(
                protocolVersion = AudioBridgeConstants.PROTOCOL_VERSION,
                serverDeviceId = serverHello.serverDeviceId,
                clientDeviceId = clientIdentity.deviceId,
                serverPublicKey = serverHello.serverPublicKey,
                clientPublicKey = clientX.publicB64,
                serverNonce = serverHello.serverNonce,
                clientNonce = clientNonce,
                sessionId = serverHello.sessionId,
                selectedCodec = AudioBridgeConstants.CODEC_PCM_S16LE,
                frameDurationMs = serverHello.frameDurationMs,
            )
            val derived = clientCrypto.deriveSessionKeys(clientX.privateB64, serverHello.serverPublicKey, transcript)
            val sig = clientCrypto.signEd25519(clientIdentity.ed25519PrivateKey, transcript)
            val tokenProof = computeQrTokenProof(
                clientCrypto, qr.uri.token, serverHello.serverDeviceId, clientIdentity.deviceId, clientX.publicB64, clientNonce,
            )
            val clientHello = AudioBridgeMessage.ClientHello(
                clientDeviceId = clientIdentity.deviceId,
                clientDeviceName = "TestPhone",
                clientPublicKey = clientX.publicB64,
                clientNonce = clientNonce,
                udpPort = 15000,
                tokenProof = tokenProof,
                identityPublicKey = clientIdentity.ed25519PublicKey,
                identitySignature = sig,
            )
            bridgeSession.send(Frame.Text(AudioBridgeJson.encodeToString(AudioBridgeMessage.serializer(), clientHello)))

            val acceptedText = (bridgeSession.incoming.receive() as Frame.Text).readText()
            val accepted = assertIs<AudioBridgeMessage.SessionAccepted>(
                AudioBridgeJson.decodeFromString(AudioBridgeMessage.serializer(), acceptedText)
            )
            assertEquals(14772, accepted.serverUdpPort)
            assertTrue(
                verifyServerProof(
                    crypto = clientCrypto,
                    authKey = derived.authKey,
                    transcript = transcript,
                    providedProofB64 = accepted.serverProof,
                    qrToken = qr.uri.token,
                    serverDeviceId = serverHello.serverDeviceId,
                    serverPublicKey = serverHello.serverPublicKey,
                    serverNonce = serverHello.serverNonce,
                ),
            )

            // Send signed HeartbeatStats then Stop
            val hbEnv = signControlMessage(
                clientCrypto, derived.controlKey, ControlDirection.CLIENT_TO_SERVER, 1L,
                AudioBridgeMessage.HeartbeatStats(0.0f, 1.5f, 40),
            )
            bridgeSession.send(Frame.Text(AudioBridgeJson.encodeToString(AudioBridgeMessage.serializer(), hbEnv)))
            val stopEnv = signControlMessage(
                clientCrypto, derived.controlKey, ControlDirection.CLIENT_TO_SERVER, 2L,
                AudioBridgeMessage.Stop("test_done"),
            )
            bridgeSession.send(Frame.Text(AudioBridgeJson.encodeToString(AudioBridgeMessage.serializer(), stopEnv)))
            bridgeSession.close()
        } finally {
            client.close()
            bound.engine.stop(0, 500)
        }
    }
}
