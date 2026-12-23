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
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.header
import io.ktor.client.request.url
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.close
import io.ktor.websocket.readReason
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.spotube.spotube.core.network.HttpClientFactory
import org.spotube.spotube.modules.settings.AudioBridgeBufferPreset
import org.spotube.spotube.modules.settings.TrustedAudioBridgeDevice
import org.spotube.spotube.modules.settings.UserSettingsStore
import kotlin.time.Clock

sealed interface AudioBridgeRawFrame {
    data class Text(val text: String, val byteLength: Int) : AudioBridgeRawFrame
    data object BinaryRejected : AudioBridgeRawFrame
    data object OversizedRejected : AudioBridgeRawFrame
    data class Closed(val code: Short, val reason: String) : AudioBridgeRawFrame
}

/**
 * Transport abstraction over a single WebSocket control session.
 * Allows [AudioBridgeSessionManager] to run identically over Ktor WebSockets in production
 * and deterministic in-memory channels in virtual-time unit tests.
 */
interface AudioBridgeControlTransport {
    suspend fun sendText(text: String)
    suspend fun receiveFrame(): AudioBridgeRawFrame?
    suspend fun close(code: Short = CloseReason.Codes.NORMAL.code, reason: String = "")
}

enum class AudioBridgePermissionDecision {
    ALLOW,
    ALLOW_ALWAYS,
    DENY,
}

data class AudioBridgePermissionRequest(
    val requestId: String,
    val clientDeviceId: String,
    val clientDeviceName: String,
    val clientIp: String,
    val sasCode: String,
    val identityPublicKey: String?,
    val createdAtMs: Long,
)

data class QrPairingPayload(
    val uri: AudioBridgeQrUri,
    val uriString: String,
    val expiresAtMs: Long,
)

sealed interface AudioBridgeHostState {
    data object Idle : AudioBridgeHostState
    data object HostingReady : AudioBridgeHostState
    data class Streaming(
        val clientDeviceId: String,
        val clientDeviceName: String,
        val clientIp: String,
        val sessionId: UInt,
        val serverUdpPort: Int,
        val latestStats: AudioBridgeMessage.HeartbeatStats? = null,
    ) : AudioBridgeHostState

    data class Error(val message: String) : AudioBridgeHostState
}

sealed interface AudioBridgeReceiverState {
    data object Disconnected : AudioBridgeReceiverState
    data class Connecting(val host: String, val port: Int, val hostName: String) : AudioBridgeReceiverState
    data class WaitingForApproval(
        val host: String,
        val port: Int,
        val hostName: String,
        val sasCode: String,
    ) : AudioBridgeReceiverState

    data class Connected(
        val host: String,
        val port: Int,
        val hostName: String,
        val serverDeviceId: String,
        val sessionId: UInt,
        val serverUdpPort: Int,
    ) : AudioBridgeReceiverState

    data class Reconnecting(
        val host: String,
        val port: Int,
        val hostName: String,
        val attempt: Int,
    ) : AudioBridgeReceiverState

    data class Error(val code: String, val message: String) : AudioBridgeReceiverState
}

/**
 * Coordinates 1-to-1 LAN Audio Bridge sessions on both Host (sender) and Client (receiver).
 *
 * Acyclic DI: never injects `LocalServer`; callers pass `(host, port)` into [generateQrUri].
 */
class AudioBridgeSessionManager(
    private val settingsStore: UserSettingsStore,
    private val identityRepository: AudioBridgeIdentityRepository,
    private val crypto: AudioBridgeCrypto,
    private val hostBridge: AudioBridgeHostBridge,
    private val receiverBridge: AudioBridgeReceiverBridge,
    private val httpClientFactory: HttpClientFactory? = null,
    private val clockMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
    private val clientTransportDialer: (suspend (host: String, port: Int, deviceId: String, deviceName: String) -> AudioBridgeControlTransport)? = null,
) {
    private val logger = Logger.withTag("AudioBridgeSessionManager")

    private val wsHttpClient by lazy {
        httpClientFactory?.create {
            install(WebSockets)
            install(HttpTimeout) {
                connectTimeoutMillis = 10_000
                requestTimeoutMillis = 35_000
            }
        }
    }

    private val _hostState = MutableStateFlow<AudioBridgeHostState>(AudioBridgeHostState.Idle)
    val hostState: StateFlow<AudioBridgeHostState> = _hostState.asStateFlow()

    private val _receiverState = MutableStateFlow<AudioBridgeReceiverState>(AudioBridgeReceiverState.Disconnected)
    val receiverState: StateFlow<AudioBridgeReceiverState> = _receiverState.asStateFlow()

    private val _pendingPermissionRequests = MutableStateFlow<List<AudioBridgePermissionRequest>>(emptyList())
    val pendingPermissionRequests: StateFlow<List<AudioBridgePermissionRequest>> = _pendingPermissionRequests.asStateFlow()

    private val _activeQrTokenExpiryMs = MutableStateFlow<Long?>(null)
    val activeQrTokenExpiryMs: StateFlow<Long?> = _activeQrTokenExpiryMs.asStateFlow()

    // QR token state (single-use, 120s TTL, >=128-bit CSPRNG)
    private data class ActiveQrToken(
        val token: String,
        val createdAtMs: Long,
        val expiresAtMs: Long,
    )

    private val qrMutex = Mutex()
    private var activeQrToken: ActiveQrToken? = null

    // Bounded permission queue (max 4, never overwrites pending entries) + per-IP Deny cooldown
    private data class PendingPermissionEntry(
        val request: AudioBridgePermissionRequest,
        val deferred: CompletableDeferred<AudioBridgePermissionDecision>,
    )

    private val permissionMutex = Mutex()
    private val permissionQueue = ArrayDeque<PendingPermissionEntry>()
    private val deniedIpCooldownUntil = mutableMapOf<String, Long>()

    // Active 1-to-1 host session state
    private class ActiveHostSession(
        val sessionId: UInt,
        val clientDeviceId: String,
        val clientDeviceName: String,
        val clientIp: String,
        val verifiedIdentityPublicKey: String?,
        val serverUdpPort: Int,
        val controlKey: ByteArray,
        val transport: AudioBridgeControlTransport,
        @kotlin.concurrent.Volatile var lastHeartbeatMs: Long,
        var txCounter: Long = 0L,
    ) {
        val sendMutex = Mutex()
        val replacedSignal = CompletableDeferred<Unit>()
    }

    private val sessionMutex = Mutex()
    private var activeHostSession: ActiveHostSession? = null

    // Client receiver session state
    private val receiverMutex = Mutex()
    private val clientControlMutex = Mutex()
    private var receiverJob: Job? = null
    private var activeClientTransport: AudioBridgeControlTransport? = null
    private var activeClientControlKey: ByteArray? = null
    private var activeClientTxCounter: Long = 0L

    /**
     * Generates a fresh single-use >=128-bit CSPRNG QR pairing URI valid for 120 seconds.
     * Invalidates any previously active QR token.
     */
    suspend fun generateQrUri(host: String, port: Int): Result<QrPairingPayload> {
        val identity = identityRepository.getOrCreateIdentity()
        val tokenBytes = crypto.randomBytes(AudioBridgeConstants.MIN_QR_TOKEN_BYTES)
        val token = encodeBase64UrlNoPad(tokenBytes)
        val built = AudioBridgeQrUri.build(
            host = host,
            port = port,
            token = token,
            deviceId = identity.deviceId,
        )
        val qrUri = built.getOrElse { return Result.failure(it) }
        val now = clockMs()
        val expiresAt = now + AudioBridgeConstants.QR_TOKEN_TTL_MS
        qrMutex.withLock {
            activeQrToken = ActiveQrToken(token = token, createdAtMs = now, expiresAtMs = expiresAt)
            _activeQrTokenExpiryMs.value = expiresAt
        }
        return Result.success(
            QrPairingPayload(
                uri = qrUri,
                uriString = qrUri.toUriString(),
                expiresAtMs = expiresAt,
            )
        )
    }

    suspend fun invalidateQrToken() {
        qrMutex.withLock {
            activeQrToken = null
            _activeQrTokenExpiryMs.value = null
        }
    }

    /**
     * Resolves an interactive pairing permission request by its server-generated [requestId].
     */
    suspend fun resolvePermissionRequest(
        requestId: String,
        decision: AudioBridgePermissionDecision,
    ): Boolean {
        val entry = permissionMutex.withLock {
            val found = permissionQueue.firstOrNull { it.request.requestId == requestId }
            if (found != null) {
                permissionQueue.remove(found)
                _pendingPermissionRequests.value = permissionQueue.map { it.request }
            }
            found
        } ?: return false
        entry.deferred.complete(decision)
        return true
    }

    suspend fun onHostingEnabledChanged(enabled: Boolean) {
        if (enabled) {
            sessionMutex.withLock {
                if (activeHostSession == null) {
                    _hostState.value = AudioBridgeHostState.HostingReady
                }
            }
        } else {
            invalidateQrToken()
            denyAllPendingPermissions()
            stopHostingSession(reason = "hosting_disabled")
            _hostState.value = AudioBridgeHostState.Idle
        }
    }

    suspend fun stopHostingSession(reason: String = "host_stopped") {
        val existing = sessionMutex.withLock {
            val current = activeHostSession
            activeHostSession = null
            current
        } ?: return

        sendSignedSafe(existing, AudioBridgeMessage.Stop(reason))
        existing.replacedSignal.complete(Unit)
        runCatching { existing.transport.close(CloseReason.Codes.NORMAL.code, reason) }
        runCatching { hostBridge.stopSender() }
        updateIdleHostState()
    }

    suspend fun revokeTrustedDevice(deviceId: String) {
        val current = settingsStore.userSettings.value
        val updated = current.allowedAudioBridgeDevices.filterNot { it.deviceId == deviceId }
        if (updated.size != current.allowedAudioBridgeDevices.size) {
            settingsStore.updateSettings(current.copy(allowedAudioBridgeDevices = updated))
        }
        val activeMatches = sessionMutex.withLock { activeHostSession?.clientDeviceId == deviceId }
        if (activeMatches) {
            stopHostingSession(reason = "device_revoked")
        }
    }

    /**
     * Handles an incoming `/audio-bridge` WebSocket connection on the Host.
     */
    suspend fun handleHostConnection(
        transport: AudioBridgeControlTransport,
        peerIp: String,
        headerDeviceId: String?,
        headerDeviceName: String?,
    ) {
        val normalizedPeerIp = normalizePeerIp(peerIp)
        val initialSettings = settingsStore.userSettings.value
        if (!initialSettings.audioBridgeHostingEnabled) {
            logger.w { "Rejecting /audio-bridge connection: hosting is disabled" }
            transport.close(CloseReason.Codes.VIOLATED_POLICY.code, "Audio Bridge hosting is disabled")
            return
        }

        val cleanDeviceId = headerDeviceId?.trim().orEmpty()
        if (cleanDeviceId.isEmpty() || cleanDeviceId.length > 128) {
            logger.w { "Rejecting /audio-bridge connection: missing or invalid X-Device-Id" }
            transport.close(CloseReason.Codes.VIOLATED_POLICY.code, "Missing X-Device-Id")
            return
        }

        if (!isAllowedUdpPeerIp(normalizedPeerIp)) {
            logger.w { "Rejecting /audio-bridge connection from disallowed peer IP: $peerIp" }
            transport.close(CloseReason.Codes.VIOLATED_POLICY.code, "Invalid peer IP")
            return
        }

        val cleanDeviceName = headerDeviceName?.trim()?.take(64).takeUnless { it.isNullOrBlank() } ?: "Unknown"
        val hostIdentity = identityRepository.getOrCreateIdentity()
        val serverX25519 = crypto.generateX25519KeyPair()
        val serverNonce = encodeBase64(crypto.randomBytes(AudioBridgeConstants.NONCE_BYTES))
        val sessionId = generateNonZeroSessionId()
        val frameDurationMs = AudioBridgeConstants.DEFAULT_FRAME_DURATION_MS

        // 1. Host immediately emits ServerHello before waiting for ClientHello.
        val serverHello = AudioBridgeMessage.ServerHello(
            protocolVersion = AudioBridgeConstants.PROTOCOL_VERSION,
            serverDeviceId = hostIdentity.deviceId,
            serverPublicKey = serverX25519.publicB64,
            serverNonce = serverNonce,
            sessionId = sessionId,
            supportedCodecs = listOf(AudioBridgeConstants.CODEC_PCM_S16LE),
            frameDurationMs = frameDurationMs,
        )
        runCatching {
            transport.sendText(AudioBridgeJson.encodeToString(AudioBridgeMessage.serializer(), serverHello))
        }.onFailure {
            logger.w(it) { "Failed to send ServerHello to $peerIp" }
            return
        }

        // 2. Receive ClientHello within 5-second handshake timeout.
        val rawHello = withTimeoutOrNull(AudioBridgeConstants.HANDSHAKE_TIMEOUT_MS) {
            transport.receiveFrame()
        }
        if (rawHello == null) {
            sendPlainErrorAndClose(transport, "handshake_timeout", "Handshake timed out", CloseReason.Codes.VIOLATED_POLICY.code)
            return
        }
        val clientHelloText = when (rawHello) {
            is AudioBridgeRawFrame.BinaryRejected -> {
                sendPlainErrorAndClose(transport, "binary_frame", "Binary frames are forbidden", CloseReason.Codes.VIOLATED_POLICY.code)
                return
            }
            is AudioBridgeRawFrame.OversizedRejected -> {
                sendPlainErrorAndClose(transport, "frame_too_large", "Control frame exceeds 4 KB limit", CloseReason.Codes.TOO_BIG.code)
                return
            }
            is AudioBridgeRawFrame.Closed -> {
                logger.d { "Client $cleanDeviceId closed during handshake: ${rawHello.code} ${rawHello.reason}" }
                return
            }
            is AudioBridgeRawFrame.Text -> {
                if (rawHello.byteLength > AudioBridgeConstants.MAX_CONTROL_FRAME_BYTES) {
                    sendPlainErrorAndClose(transport, "frame_too_large", "Control frame exceeds 4 KB limit", CloseReason.Codes.TOO_BIG.code)
                    return
                }
                rawHello.text
            }
        }

        val parsedHello = runCatching {
            AudioBridgeJson.decodeFromString(AudioBridgeMessage.serializer(), clientHelloText)
        }.getOrNull() as? AudioBridgeMessage.ClientHello
        if (parsedHello == null) {
            sendPlainErrorAndClose(transport, "invalid_client_hello", "Expected ClientHello", CloseReason.Codes.VIOLATED_POLICY.code)
            return
        }

        // Validate ClientHello fields
        if (parsedHello.protocolVersion != AudioBridgeConstants.PROTOCOL_VERSION ||
            AudioBridgeConstants.CODEC_PCM_S16LE !in parsedHello.supportedCodecs ||
            parsedHello.udpPort !in AudioBridgeConstants.MIN_DYNAMIC_PORT..AudioBridgeConstants.MAX_PORT ||
            parsedHello.clientDeviceId.trim() != cleanDeviceId
        ) {
            sendPlainErrorAndClose(transport, "invalid_handshake_params", "Invalid ClientHello parameters", CloseReason.Codes.VIOLATED_POLICY.code)
            return
        }

        val clientNonceBytes = decodeBase64Strict(parsedHello.clientNonce)
        if (clientNonceBytes == null || clientNonceBytes.size < AudioBridgeConstants.NONCE_BYTES) {
            sendPlainErrorAndClose(transport, "invalid_nonce", "Invalid client nonce", CloseReason.Codes.VIOLATED_POLICY.code)
            return
        }

        // 3. Build canonical transcript and derive session keys + local 6-digit SAS
        val transcript = buildHandshakeTranscript(
            protocolVersion = AudioBridgeConstants.PROTOCOL_VERSION,
            serverDeviceId = hostIdentity.deviceId,
            clientDeviceId = cleanDeviceId,
            serverPublicKey = serverX25519.publicB64,
            clientPublicKey = parsedHello.clientPublicKey,
            serverNonce = serverNonce,
            clientNonce = parsedHello.clientNonce,
            sessionId = sessionId,
            selectedCodec = AudioBridgeConstants.CODEC_PCM_S16LE,
            frameDurationMs = frameDurationMs,
        )

        val derivedKeys = runCatching {
            crypto.deriveSessionKeys(
                myPrivateB64 = serverX25519.privateB64,
                peerPublicB64 = parsedHello.clientPublicKey,
                transcript = transcript,
            )
        }.getOrElse { err ->
            logger.w(err) { "Key derivation failed for $cleanDeviceId" }
            sendPlainErrorAndClose(transport, "key_derivation_failed", "Invalid ephemeral key", CloseReason.Codes.VIOLATED_POLICY.code)
            return
        }

        var sessionRecord: ActiveHostSession? = null
        var senderFailureReason: String? = null
        try {
            val clientDisplayName = parsedHello.clientDeviceName.trim().take(64)
                .takeUnless { it.isBlank() } ?: cleanDeviceName

            // Verify client's self-reported Ed25519 identity signature over the transcript if provided
            val verifiedClaimedPubKey: String? = if (
                !parsedHello.identityPublicKey.isNullOrBlank() &&
                !parsedHello.identitySignature.isNullOrBlank() &&
                runCatching {
                    crypto.verifyEd25519(parsedHello.identityPublicKey, transcript, parsedHello.identitySignature)
                }.getOrDefault(false)
            ) {
                parsedHello.identityPublicKey
            } else {
                null
            }

            var authenticated = false
            var verifiedIdentityPubKey: String? = verifiedClaimedPubKey
            var shouldPersistTrustedDevice = false
            var consumedQrToken: String? = null

            // Path A: QR HMAC token proof (single-use, 120s TTL, constant-time)
            if (parsedHello.tokenProof != null) {
                consumedQrToken = consumeQrTokenIfValid(
                    serverDeviceId = hostIdentity.deviceId,
                    clientDeviceId = cleanDeviceId,
                    clientPublicKey = parsedHello.clientPublicKey,
                    clientNonce = parsedHello.clientNonce,
                    providedProofB64 = parsedHello.tokenProof,
                )
                if (consumedQrToken == null) {
                    sendPlainErrorAndClose(transport, "invalid_qr_token", "QR token is invalid or expired", CloseReason.Codes.VIOLATED_POLICY.code)
                    return
                }
                authenticated = true
                // QR authorizes 1 session unless rememberDevice == true with verified Ed25519 key
                shouldPersistTrustedDevice = parsedHello.rememberDevice && verifiedClaimedPubKey != null
            }

            // Path B: Pinned Ed25519 Allow Always reconnect (never trusts X-Device-Id alone)
            if (!authenticated) {
                val currentSettings = settingsStore.userSettings.value
                val trusted = currentSettings.allowedAudioBridgeDevices.firstOrNull { it.deviceId == cleanDeviceId }
                if (trusted != null && !parsedHello.identitySignature.isNullOrBlank()) {
                    val pinnedOk = runCatching {
                        crypto.verifyEd25519(trusted.pinnedPublicKey, transcript, parsedHello.identitySignature)
                    }.getOrDefault(false)
                    if (pinnedOk) {
                        authenticated = true
                        verifiedIdentityPubKey = trusted.pinnedPublicKey
                    }
                }
            }

            // Path C: Interactive SAS permission dialog (bounded queue + 30s timeout + 30s Deny cooldown)
            if (!authenticated) {
                val now = clockMs()
                val cooldownUntil = permissionMutex.withLock {
                    deniedIpCooldownUntil[normalizedPeerIp]?.takeIf { it > now }
                        ?: run {
                            deniedIpCooldownUntil.remove(normalizedPeerIp)
                            null
                        }
                }
                if (cooldownUntil != null) {
                    sendPlainErrorAndClose(transport, "deny_cooldown", "Too many denied requests; wait before retrying", CloseReason.Codes.VIOLATED_POLICY.code)
                    return
                }

                // Reject unrelated clients before prompting if a session is already active
                val busyBlocked = sessionMutex.withLock {
                    val existing = activeHostSession
                    existing != null && !canTakeOver(existing, verifiedIdentityPubKey)
                }
                if (busyBlocked) {
                    sendPlainMessage(transport, AudioBridgeMessage.Busy())
                    transport.close(CloseReason.Codes.NORMAL.code, "Host busy")
                    return
                }

                // Generate request ID strictly server-side with CSPRNG (ignore client X-Request-Id)
                val serverRequestId = bytesToHex(crypto.randomBytes(16))
                val request = AudioBridgePermissionRequest(
                    requestId = serverRequestId,
                    clientDeviceId = cleanDeviceId,
                    clientDeviceName = clientDisplayName,
                    clientIp = normalizedPeerIp,
                    sasCode = derivedKeys.sasCode,
                    identityPublicKey = verifiedClaimedPubKey,
                    createdAtMs = now,
                )
                val deferred = CompletableDeferred<AudioBridgePermissionDecision>()
                val enqueued = permissionMutex.withLock {
                    if (permissionQueue.size >= AudioBridgeConstants.MAX_PERMISSION_QUEUE_SIZE) {
                        false
                    } else {
                        permissionQueue.addLast(PendingPermissionEntry(request, deferred))
                        _pendingPermissionRequests.value = permissionQueue.map { it.request }
                        true
                    }
                }
                if (!enqueued) {
                    sendPlainMessage(transport, AudioBridgeMessage.Busy("Too many pending pairing requests"))
                    transport.close(CloseReason.Codes.NORMAL.code, "Permission queue full")
                    return
                }

                // Send WaitingForPermission with NO plaintext sasCode on the wire
                sendPlainMessage(
                    transport,
                    AudioBridgeMessage.WaitingForPermission("Waiting for approval on host"),
                )

                val decision = try {
                    withTimeoutOrNull(AudioBridgeConstants.PERMISSION_DIALOG_TIMEOUT_MS) {
                        deferred.await()
                    }
                } finally {
                    removePendingPermission(serverRequestId)
                }

                when (decision) {
                    AudioBridgePermissionDecision.ALLOW -> {
                        authenticated = true
                    }
                    AudioBridgePermissionDecision.ALLOW_ALWAYS -> {
                        authenticated = true
                        shouldPersistTrustedDevice = verifiedClaimedPubKey != null
                    }
                    AudioBridgePermissionDecision.DENY -> {
                        permissionMutex.withLock {
                            deniedIpCooldownUntil[normalizedPeerIp] = clockMs() + AudioBridgeConstants.DENY_COOLDOWN_MS
                        }
                        sendPlainErrorAndClose(transport, "permission_denied", "Connection denied by host", CloseReason.Codes.VIOLATED_POLICY.code)
                        return
                    }
                    null -> {
                        sendPlainErrorAndClose(transport, "permission_timeout", "Approval request timed out", CloseReason.Codes.VIOLATED_POLICY.code)
                        return
                    }
                }
            }

            // Re-verify hosting is still enabled after potentially awaiting user input
            val latestSettings = settingsStore.userSettings.value
            if (!latestSettings.audioBridgeHostingEnabled) {
                sendPlainErrorAndClose(transport, "hosting_disabled", "Audio Bridge hosting is disabled", CloseReason.Codes.VIOLATED_POLICY.code)
                return
            }

            // 4. Enforce 1-to-1 session or perform authenticated same-device Ed25519 takeover
            val startResult: Result<ActiveHostSession> = sessionMutex.withLock {
                val existing = activeHostSession
                if (existing != null) {
                    if (!canTakeOver(existing, verifiedIdentityPubKey)) {
                        return@withLock Result.failure(BusyHostException())
                    }
                    logger.i { "Authenticated same-device takeover replacing stale session ${existing.sessionId}" }
                    activeHostSession = null
                    existing.replacedSignal.complete(Unit)
                    runCatching { existing.transport.close(CloseReason.Codes.NORMAL.code, "Replaced by authenticated reconnect") }
                    runCatching { hostBridge.stopSender() }
                }

                val senderConfig = AudioBridgeHostStartConfig(
                    targetIp = normalizedPeerIp,
                    targetPort = parsedHello.udpPort,
                    sessionId = sessionId,
                    s2rKey = derivedKeys.s2rKey.copyOf(),
                    frameDurationMs = frameDurationMs,
                    outputDeviceId = latestSettings.audioBridgeOutputDeviceId,
                    useVirtualSink = latestSettings.audioBridgeVirtualSinkEnabled,
                )
                val boundUdpPort = hostBridge.startSender(senderConfig).getOrElse { err ->
                    return@withLock Result.failure(err)
                }

                val created = ActiveHostSession(
                    sessionId = sessionId,
                    clientDeviceId = cleanDeviceId,
                    clientDeviceName = clientDisplayName,
                    clientIp = normalizedPeerIp,
                    verifiedIdentityPublicKey = verifiedIdentityPubKey,
                    serverUdpPort = boundUdpPort,
                    controlKey = derivedKeys.controlKey.copyOf(),
                    transport = transport,
                    lastHeartbeatMs = clockMs(),
                )
                activeHostSession = created
                Result.success(created)
            }

            if (startResult.isFailure) {
                val err = startResult.exceptionOrNull()
                if (err is BusyHostException) {
                    sendPlainMessage(transport, AudioBridgeMessage.Busy())
                    transport.close(CloseReason.Codes.NORMAL.code, "Host busy")
                } else {
                    val errorMsg = err?.message ?: "Failed to start audio sender"
                    _hostState.value = AudioBridgeHostState.Error(errorMsg)
                    sendPlainErrorAndClose(
                        transport,
                        "sender_start_failed",
                        errorMsg,
                        CloseReason.Codes.INTERNAL_ERROR.code,
                    )
                }
                return
            }

            val active = startResult.getOrThrow()
            sessionRecord = active

            if (shouldPersistTrustedDevice && verifiedIdentityPubKey != null) {
                upsertTrustedDevice(
                    TrustedAudioBridgeDevice(
                        deviceId = cleanDeviceId,
                        deviceName = clientDisplayName,
                        pinnedPublicKey = verifiedIdentityPubKey,
                        pairedAtEpochMs = clockMs(),
                    )
                )
            }

            // 5. Send SessionAccepted with HMAC-SHA256 key confirmation (binding qrToken when QR-paired)
            val serverProof = computeServerProof(
                crypto = crypto,
                authKey = derivedKeys.authKey,
                transcript = transcript,
                qrToken = consumedQrToken,
                serverDeviceId = hostIdentity.deviceId,
                serverPublicKey = serverX25519.publicB64,
                serverNonce = serverNonce,
            )
            val accepted = AudioBridgeMessage.SessionAccepted(
                protocolVersion = AudioBridgeConstants.PROTOCOL_VERSION,
                sessionId = sessionId,
                serverDeviceId = hostIdentity.deviceId,
                serverUdpPort = active.serverUdpPort,
                serverProof = serverProof,
                sampleRate = AudioBridgeConstants.SAMPLE_RATE_HZ,
                channels = AudioBridgeConstants.CHANNELS,
                bitDepth = AudioBridgeConstants.BIT_DEPTH,
                frameDurationMs = frameDurationMs,
                codec = AudioBridgeConstants.CODEC_PCM_S16LE,
            )
            sendPlainMessage(transport, accepted)
            logger.i {
                "AudioBridge session started: client='$clientDisplayName' ip=$normalizedPeerIp clientUdp=${parsedHello.udpPort} hostUdp=${active.serverUdpPort} sessionId=$sessionId frameMs=$frameDurationMs outputDevice=${settingsStore.userSettings.value.audioBridgeOutputDeviceId ?: "default"}"
            }
            _hostState.value = AudioBridgeHostState.Streaming(
                clientDeviceId = cleanDeviceId,
                clientDeviceName = clientDisplayName,
                clientIp = normalizedPeerIp,
                sessionId = sessionId,
                serverUdpPort = active.serverUdpPort,
            )

            // 6. Post-handshake control loop with 10-second HeartbeatStats watchdog
            senderFailureReason = runHostControlLoop(active)
        } finally {
            derivedKeys.zeroize()
            sessionRecord?.controlKey?.fill(0)
            if (sessionRecord != null) {
                val shouldCleanup = sessionMutex.withLock {
                    if (activeHostSession === sessionRecord) {
                        activeHostSession = null
                        true
                    } else {
                        false
                    }
                }
                if (shouldCleanup) {
                    runCatching { hostBridge.stopSender() }
                    if (senderFailureReason != null) {
                        _hostState.value = AudioBridgeHostState.Error(senderFailureReason)
                    } else {
                        updateIdleHostState()
                    }
                }
            }
        }
    }

    private suspend fun runHostControlLoop(active: ActiveHostSession): String? {
        var lastRxCounter = 0L
        var senderFailureReason: String? = null
        coroutineScope {
            val watchdogJob = launch {
                while (isActive && !active.replacedSignal.isCompleted) {
                    val senderStats = hostBridge.senderStats()
                    if (!senderStats.isRunning) {
                        val reason = senderStats.lastError?.takeIf { it.isNotBlank() }
                            ?: "Audio sender stopped unexpectedly"
                        logger.w { "Host audio sender stopped while session active: $reason" }
                        senderFailureReason = reason
                        sendSignedSafe(active, AudioBridgeMessage.Error("sender_stopped", reason))
                        runCatching {
                            active.transport.close(CloseReason.Codes.INTERNAL_ERROR.code, reason.take(120))
                        }
                        break
                    }
                    val elapsed = clockMs() - active.lastHeartbeatMs
                    val remaining = AudioBridgeConstants.HEARTBEAT_WATCHDOG_TIMEOUT_MS - elapsed
                    if (remaining <= 0L) {
                        logger.w { "HeartbeatStats watchdog expired for ${active.clientDeviceId}; terminating session" }
                        sendSignedSafe(active, AudioBridgeMessage.Stop("heartbeat_timeout"))
                        runCatching { active.transport.close(CloseReason.Codes.GOING_AWAY.code, "Heartbeat timeout") }
                        break
                    }
                    delay(minOf(remaining, 500L))
                }
            }

            try {
                while (isActive && !active.replacedSignal.isCompleted) {
                    val frame = active.transport.receiveFrame() ?: break
                    val text = when (frame) {
                        is AudioBridgeRawFrame.BinaryRejected -> {
                            sendSignedSafe(active, AudioBridgeMessage.Error("binary_frame", "Binary frames are forbidden"))
                            active.transport.close(CloseReason.Codes.VIOLATED_POLICY.code, "Binary frame rejected")
                            break
                        }
                        is AudioBridgeRawFrame.OversizedRejected -> {
                            sendSignedSafe(active, AudioBridgeMessage.Error("frame_too_large", "Frame exceeds 4 KB limit"))
                            active.transport.close(CloseReason.Codes.TOO_BIG.code, "Frame too large")
                            break
                        }
                        is AudioBridgeRawFrame.Closed -> {
                            logger.d { "Client closed Audio Bridge session: ${frame.code} ${frame.reason}" }
                            break
                        }
                        is AudioBridgeRawFrame.Text -> {
                            if (frame.byteLength > AudioBridgeConstants.MAX_CONTROL_FRAME_BYTES) {
                                active.transport.close(CloseReason.Codes.TOO_BIG.code, "Frame too large")
                                break
                            }
                            frame.text
                        }
                    }

                    val envelope = runCatching {
                        AudioBridgeJson.decodeFromString(AudioBridgeMessage.serializer(), text)
                    }.getOrNull() as? AudioBridgeMessage.SignedControlEnvelope
                    if (envelope == null) {
                        sendSignedSafe(active, AudioBridgeMessage.Error("unsigned_control", "Post-handshake messages must be signed"))
                        active.transport.close(CloseReason.Codes.VIOLATED_POLICY.code, "Unsigned control frame")
                        break
                    }

                    val verified = verifyAndDecodeControlMessage(
                        crypto = crypto,
                        controlKey = active.controlKey,
                        expectedDirection = ControlDirection.CLIENT_TO_SERVER,
                        lastAcceptedCounter = lastRxCounter,
                        envelope = envelope,
                    )
                    if (verified == null) {
                        sendSignedSafe(active, AudioBridgeMessage.Error("invalid_control_mac", "Invalid HMAC or counter"))
                        active.transport.close(CloseReason.Codes.VIOLATED_POLICY.code, "Invalid control envelope")
                        break
                    }
                    lastRxCounter = envelope.counter

                    when (verified) {
                        is AudioBridgeMessage.HeartbeatStats -> {
                            active.lastHeartbeatMs = clockMs()
                            val hostDiag = hostBridge.senderStats().diagnostics ?: "n/a"
                            logger.i { "[HOST] $hostDiag" }
                            logger.i {
                                "[CLIENT] loss=${verified.packetLossPct}% jitter=${verified.jitterMs}ms buf=${verified.bufferDepthMs}ms ${verified.diagnostics.orEmpty()}"
                            }
                            val currentState = _hostState.value
                            if (currentState is AudioBridgeHostState.Streaming && currentState.sessionId == active.sessionId) {
                                _hostState.value = currentState.copy(latestStats = verified)
                            }
                        }
                        is AudioBridgeMessage.Stop -> {
                            logger.i { "Client stopped Audio Bridge session: ${verified.reason}" }
                            break
                        }
                        is AudioBridgeMessage.Error -> {
                            logger.w { "Client reported Audio Bridge error [${verified.code}]: ${verified.message}" }
                            break
                        }
                        else -> break
                    }
                }
            } finally {
                watchdogJob.cancel()
            }
        }
        return senderFailureReason
    }

    /**
     * Parses a scanned or deep-linked `spotube-bridge://connect?...` QR URI and connects to the host.
     */
    suspend fun connectFromQrUri(
        rawUri: String,
        rememberDevice: Boolean = false,
        hostDisplayName: String? = null,
    ): Result<Unit> {
        val parsed = AudioBridgeQrUri.parse(rawUri).getOrElse { return Result.failure(it) }
        connectToHost(
            host = parsed.host,
            port = parsed.port,
            hostDisplayName = hostDisplayName ?: parsed.host,
            expectedServerDeviceId = parsed.deviceId,
            qrToken = parsed.token,
            rememberDevice = rememberDevice,
        )
        return Result.success(Unit)
    }

    /**
     * Initiates a receiver connection to a LAN Audio Bridge host, performing full X25519/Ed25519
     * authentication and automatic backoff reconnect (up to 15 seconds) on transient drops.
     */
    fun clearHostError() {
        if (_hostState.value is AudioBridgeHostState.Error) {
            _hostState.value = if (settingsStore.userSettings.value.audioBridgeHostingEnabled) {
                AudioBridgeHostState.HostingReady
            } else {
                AudioBridgeHostState.Idle
            }
        }
    }

    fun clearReceiverError() {
        if (_receiverState.value is AudioBridgeReceiverState.Error) {
            _receiverState.value = AudioBridgeReceiverState.Disconnected
        }
    }

    fun connectToHost(
        host: String,
        port: Int,
        hostDisplayName: String = host,
        expectedServerDeviceId: String? = null,
        qrToken: String? = null,
        rememberDevice: Boolean = false,
    ) {
        scope.launch {
            receiverMutex.withLock {
                disconnectReceiverLocked("reconnecting")
                receiverJob = scope.launch {
                    runClientConnectionLoop(
                        host = host,
                        port = port,
                        hostDisplayName = hostDisplayName,
                        expectedServerDeviceId = expectedServerDeviceId,
                        initialQrToken = qrToken,
                        rememberDevice = rememberDevice,
                    )
                }
            }
        }
    }

    suspend fun disconnectReceiver(reason: String = "client_disconnected") {
        receiverMutex.withLock {
            disconnectReceiverLocked(reason)
        }
    }

    private suspend fun disconnectReceiverLocked(reason: String) {
        val jobToCancel = receiverJob
        receiverJob = null
        val transport = activeClientTransport
        val key = activeClientControlKey
        if (transport != null && key != null) {
            clientControlMutex.withLock {
                runCatching {
                    activeClientTxCounter += 1L
                    val env = signControlMessage(
                        crypto = crypto,
                        controlKey = key,
                        direction = ControlDirection.CLIENT_TO_SERVER,
                        counter = activeClientTxCounter,
                        message = AudioBridgeMessage.Stop(reason),
                    )
                    transport.sendText(AudioBridgeJson.encodeToString(AudioBridgeMessage.serializer(), env))
                }
            }
        }
        runCatching { transport?.close(CloseReason.Codes.NORMAL.code, reason) }
        activeClientTransport = null
        activeClientControlKey?.fill(0)
        activeClientControlKey = null
        jobToCancel?.cancel()
        jobToCancel?.join()
        runCatching { receiverBridge.stopReceiver() }
        _receiverState.value = AudioBridgeReceiverState.Disconnected
    }

    private suspend fun runClientConnectionLoop(
        host: String,
        port: Int,
        hostDisplayName: String,
        expectedServerDeviceId: String?,
        initialQrToken: String?,
        rememberDevice: Boolean,
    ) {
        var qrTokenToUse = initialQrToken
        var expectedServerId = expectedServerDeviceId
        var hadConnectedOnce = false
        var reconnectStartMs: Long? = null
        var attempt = 0

        while (scope.isActive) {
            attempt++
            if (hadConnectedOnce) {
                val start = reconnectStartMs ?: clockMs().also { reconnectStartMs = it }
                if (clockMs() - start >= AudioBridgeConstants.RECONNECT_WINDOW_MS) {
                    runCatching { receiverBridge.stopReceiver() }
                    _receiverState.value = AudioBridgeReceiverState.Error(
                        code = "reconnect_timeout",
                        message = "Connection lost and reconnect window expired",
                    )
                    return
                }
                _receiverState.value = AudioBridgeReceiverState.Reconnecting(host, port, hostDisplayName, attempt)
            } else {
                _receiverState.value = AudioBridgeReceiverState.Connecting(host, port, hostDisplayName)
            }

            val outcome = runSingleClientSession(
                host = host,
                port = port,
                hostDisplayName = hostDisplayName,
                expectedServerDeviceId = expectedServerId,
                qrToken = qrTokenToUse,
                rememberDevice = rememberDevice,
            )
            // Single-use QR token must never be replayed on reconnect attempts
            qrTokenToUse = null

            when (outcome) {
                is ClientSessionOutcome.CleanStop -> {
                    runCatching { receiverBridge.stopReceiver() }
                    _receiverState.value = AudioBridgeReceiverState.Disconnected
                    return
                }
                is ClientSessionOutcome.FatalError -> {
                    runCatching { receiverBridge.stopReceiver() }
                    _receiverState.value = AudioBridgeReceiverState.Error(outcome.code, outcome.message)
                    return
                }
                is ClientSessionOutcome.Dropped -> {
                    if (outcome.wasEstablished) {
                        hadConnectedOnce = true
                        expectedServerId = outcome.serverDeviceId ?: expectedServerId
                        if (reconnectStartMs == null) reconnectStartMs = clockMs()
                    } else if (!hadConnectedOnce) {
                        runCatching { receiverBridge.stopReceiver() }
                        _receiverState.value = AudioBridgeReceiverState.Error(
                            code = "connect_failed",
                            message = outcome.reason,
                        )
                        return
                    }
                    val backoffMs = minOf(5_000L, 1_000L shl minOf(attempt - 1, 2))
                    delay(backoffMs)
                }
            }
        }
    }

    private sealed interface ClientSessionOutcome {
        data object CleanStop : ClientSessionOutcome
        data class FatalError(val code: String, val message: String) : ClientSessionOutcome
        data class Dropped(
            val wasEstablished: Boolean,
            val reason: String,
            val serverDeviceId: String? = null,
        ) : ClientSessionOutcome
    }

    private suspend fun runSingleClientSession(
        host: String,
        port: Int,
        hostDisplayName: String,
        expectedServerDeviceId: String?,
        qrToken: String?,
        rememberDevice: Boolean,
    ): ClientSessionOutcome {
        val identity = identityRepository.getOrCreateIdentity()
        val settings = settingsStore.userSettings.value
        val deviceName = settings.remoteControlDeviceName.ifBlank { "Spotube Receiver" }
        val localUdpPort = receiverBridge.allocateUdpPort().getOrElse { err ->
            return ClientSessionOutcome.FatalError("udp_bind_failed", err.message ?: "Unable to bind UDP port")
        }

        val transport = runCatching {
            dialClientTransport(host, port, identity.deviceId, deviceName)
        }.getOrElse { err ->
            if (err is CancellationException) throw err
            return ClientSessionOutcome.Dropped(false, err.message ?: "Failed to connect to host")
        }

        activeClientTransport = transport
        var derivedKeys: AudioBridgeDerivedKeys? = null
        var sessionControlKey: ByteArray? = null
        var established = false
        var verifiedServerDeviceId: String? = null

        try {
            // 1. Wait up to 5s for ServerHello
            val rawServerHello = withTimeoutOrNull(AudioBridgeConstants.HANDSHAKE_TIMEOUT_MS) {
                transport.receiveFrame()
            } ?: return ClientSessionOutcome.Dropped(false, "Timed out waiting for ServerHello")

            if (rawServerHello is AudioBridgeRawFrame.Closed) {
                val detail = rawServerHello.reason.ifBlank { "code ${rawServerHello.code}" }
                return ClientSessionOutcome.FatalError("host_rejected", "Host rejected connection: $detail")
            }
            val serverHelloText = (rawServerHello as? AudioBridgeRawFrame.Text)?.text
                ?: return ClientSessionOutcome.FatalError("protocol_error", "Unexpected non-text frame during handshake")
            val serverHello = runCatching {
                AudioBridgeJson.decodeFromString(AudioBridgeMessage.serializer(), serverHelloText)
            }.getOrNull() as? AudioBridgeMessage.ServerHello
                ?: return ClientSessionOutcome.FatalError("protocol_error", "Expected ServerHello")

            if (serverHello.protocolVersion != AudioBridgeConstants.PROTOCOL_VERSION ||
                AudioBridgeConstants.CODEC_PCM_S16LE !in serverHello.supportedCodecs
            ) {
                return ClientSessionOutcome.FatalError("unsupported_protocol", "Host protocol version or codec unsupported")
            }

            if (serverHello.frameDurationMs != AudioBridgeConstants.FRAME_DURATION_5MS &&
                serverHello.frameDurationMs != AudioBridgeConstants.FRAME_DURATION_7MS
            ) {
                return ClientSessionOutcome.FatalError(
                    "invalid_audio_format",
                    "Host requested unsupported frame duration (${serverHello.frameDurationMs} ms)",
                )
            }

            if (expectedServerDeviceId != null && serverHello.serverDeviceId != expectedServerDeviceId) {
                return ClientSessionOutcome.FatalError(
                    "server_identity_mismatch",
                    "Host device ID does not match QR code",
                )
            }

            // 2. Derive keys + local 6-digit SAS, sign transcript with Ed25519, send ClientHello
            val clientX25519 = crypto.generateX25519KeyPair()
            val clientNonce = encodeBase64(crypto.randomBytes(AudioBridgeConstants.NONCE_BYTES))
            val transcript = buildHandshakeTranscript(
                protocolVersion = AudioBridgeConstants.PROTOCOL_VERSION,
                serverDeviceId = serverHello.serverDeviceId,
                clientDeviceId = identity.deviceId,
                serverPublicKey = serverHello.serverPublicKey,
                clientPublicKey = clientX25519.publicB64,
                serverNonce = serverHello.serverNonce,
                clientNonce = clientNonce,
                sessionId = serverHello.sessionId,
                selectedCodec = AudioBridgeConstants.CODEC_PCM_S16LE,
                frameDurationMs = serverHello.frameDurationMs,
            )

            val keys = crypto.deriveSessionKeys(
                myPrivateB64 = clientX25519.privateB64,
                peerPublicB64 = serverHello.serverPublicKey,
                transcript = transcript,
            )
            derivedKeys = keys

            val identitySig = crypto.signEd25519(identity.ed25519PrivateKey, transcript)
            val tokenProof = qrToken?.let { token ->
                computeQrTokenProof(
                    crypto = crypto,
                    qrToken = token,
                    serverDeviceId = serverHello.serverDeviceId,
                    clientDeviceId = identity.deviceId,
                    clientPublicKey = clientX25519.publicB64,
                    clientNonce = clientNonce,
                )
            }

            val clientHello = AudioBridgeMessage.ClientHello(
                protocolVersion = AudioBridgeConstants.PROTOCOL_VERSION,
                supportedCodecs = listOf(AudioBridgeConstants.CODEC_PCM_S16LE),
                clientDeviceId = identity.deviceId,
                clientDeviceName = deviceName,
                clientPublicKey = clientX25519.publicB64,
                clientNonce = clientNonce,
                udpPort = localUdpPort,
                bufferPreset = AudioBridgeBufferPreset.LOW_LATENCY,
                rememberDevice = rememberDevice,
                tokenProof = tokenProof,
                identityPublicKey = identity.ed25519PublicKey,
                identitySignature = identitySig,
            )
            sendPlainMessage(transport, clientHello)

            // 3. Await WaitingForPermission / SessionAccepted / Busy / Error
            var accepted: AudioBridgeMessage.SessionAccepted? = null
            var waitTimeoutMs = AudioBridgeConstants.HANDSHAKE_TIMEOUT_MS
            while (accepted == null) {
                val raw = withTimeoutOrNull(waitTimeoutMs) { transport.receiveFrame() }
                    ?: return ClientSessionOutcome.FatalError("handshake_timeout", "Timed out waiting for host response")
                if (raw is AudioBridgeRawFrame.Closed) {
                    val detail = raw.reason.ifBlank { "code ${raw.code}" }
                    return ClientSessionOutcome.FatalError("host_rejected", "Host closed connection: $detail")
                }
                val text = (raw as? AudioBridgeRawFrame.Text)?.text
                    ?: return ClientSessionOutcome.FatalError("protocol_error", "Invalid frame during handshake")
                val msg = runCatching {
                    AudioBridgeJson.decodeFromString(AudioBridgeMessage.serializer(), text)
                }.getOrNull() ?: return ClientSessionOutcome.FatalError("protocol_error", "Malformed control message")

                when (msg) {
                    is AudioBridgeMessage.WaitingForPermission -> {
                        // Display locally derived SAS code (never transmitted on wire)
                        _receiverState.value = AudioBridgeReceiverState.WaitingForApproval(
                            host = host,
                            port = port,
                            hostName = hostDisplayName,
                            sasCode = keys.sasCode,
                        )
                        waitTimeoutMs = AudioBridgeConstants.PERMISSION_DIALOG_TIMEOUT_MS + 5_000L
                    }
                    is AudioBridgeMessage.SessionAccepted -> {
                        accepted = msg
                    }
                    is AudioBridgeMessage.Busy -> {
                        return ClientSessionOutcome.FatalError("host_busy", msg.message)
                    }
                    is AudioBridgeMessage.Error -> {
                        return ClientSessionOutcome.FatalError(msg.code, msg.message)
                    }
                    else -> {
                        return ClientSessionOutcome.FatalError("protocol_error", "Unexpected message during handshake")
                    }
                }
            }

            // 4. Verify SessionAccepted audio parameters & key confirmation proof
            if (accepted.codec != AudioBridgeConstants.CODEC_PCM_S16LE ||
                accepted.sampleRate != AudioBridgeConstants.SAMPLE_RATE_HZ ||
                accepted.channels != AudioBridgeConstants.CHANNELS ||
                accepted.bitDepth != AudioBridgeConstants.BIT_DEPTH ||
                accepted.frameDurationMs != serverHello.frameDurationMs
            ) {
                return ClientSessionOutcome.FatalError(
                    "invalid_audio_format",
                    "Host negotiated unsupported audio format parameters",
                )
            }

            if (accepted.sessionId != serverHello.sessionId ||
                accepted.serverDeviceId != serverHello.serverDeviceId ||
                accepted.serverUdpPort !in AudioBridgeConstants.MIN_DYNAMIC_PORT..AudioBridgeConstants.MAX_PORT ||
                !verifyServerProof(
                    crypto = crypto,
                    authKey = keys.authKey,
                    transcript = transcript,
                    providedProofB64 = accepted.serverProof,
                    qrToken = qrToken,
                    serverDeviceId = serverHello.serverDeviceId,
                    serverPublicKey = serverHello.serverPublicKey,
                    serverNonce = serverHello.serverNonce,
                )
            ) {
                return ClientSessionOutcome.FatalError("server_proof_invalid", "Host key confirmation failed")
            }

            // 5. Start platform receiver engine
            val receiverConfig = AudioBridgeReceiverConfig(
                hostIp = host,
                hostName = hostDisplayName,
                serverUdpPort = accepted.serverUdpPort,
                localUdpPort = localUdpPort,
                sessionId = accepted.sessionId,
                s2rKey = keys.s2rKey.copyOf(),
                frameDurationMs = accepted.frameDurationMs,
                sampleRate = accepted.sampleRate,
                channels = accepted.channels,
                bitDepth = accepted.bitDepth,
                bufferPreset = AudioBridgeBufferPreset.LOW_LATENCY,
                uplinkKeepAwakeEnabled = settings.audioBridgeUplinkKeepAwakeEnabled,
            )
            receiverBridge.startReceiver(receiverConfig).getOrElse { err ->
                return ClientSessionOutcome.FatalError("receiver_start_failed", err.message ?: "Failed to start receiver")
            }

            established = true
            verifiedServerDeviceId = accepted.serverDeviceId
            val controlKeyCopy = keys.controlKey.copyOf()
            sessionControlKey = controlKeyCopy
            clientControlMutex.withLock {
                activeClientControlKey = controlKeyCopy
                activeClientTxCounter = 0L
            }
            _receiverState.value = AudioBridgeReceiverState.Connected(
                host = host,
                port = port,
                hostName = hostDisplayName,
                serverDeviceId = accepted.serverDeviceId,
                sessionId = accepted.sessionId,
                serverUdpPort = accepted.serverUdpPort,
            )

            // 6. Post-handshake HeartbeatStats loop & server control listener
            var lastServerRxCounter = 0L
            var outcome: ClientSessionOutcome = ClientSessionOutcome.Dropped(true, "WebSocket closed", verifiedServerDeviceId)
            coroutineScope {
                val heartbeatJob = launch {
                    while (isActive) {
                        val currentStats = receiverBridge.stats.value
                        val hb = AudioBridgeMessage.HeartbeatStats(
                            packetLossPct = currentStats.packetLossPct,
                            jitterMs = currentStats.jitterMs,
                            bufferDepthMs = currentStats.bufferDepthMs,
                            diagnostics = currentStats.diagnostics,
                        )
                        val sent = clientControlMutex.withLock {
                            activeClientTxCounter += 1L
                            val envelope = signControlMessage(
                                crypto = crypto,
                                controlKey = keys.controlKey,
                                direction = ControlDirection.CLIENT_TO_SERVER,
                                counter = activeClientTxCounter,
                                message = hb,
                            )
                            runCatching {
                                transport.sendText(AudioBridgeJson.encodeToString(AudioBridgeMessage.serializer(), envelope))
                            }.isSuccess
                        }
                        if (!sent) break
                        delay(AudioBridgeConstants.HEARTBEAT_INTERVAL_MS)
                    }
                }

                val receiverErrorJob = launch {
                    receiverBridge.stats.collect { stats ->
                        if (stats.status == ReceiverPlaybackStatus.ERROR) {
                            val reason = stats.lastError?.takeIf { it.isNotBlank() } ?: "Audio receiver failed"
                            outcome = ClientSessionOutcome.FatalError("receiver_error", reason)
                            runCatching {
                                transport.close(CloseReason.Codes.INTERNAL_ERROR.code, "Receiver error")
                            }
                        }
                    }
                }

                try {
                    while (isActive) {
                        val raw = transport.receiveFrame() ?: break
                        val text = (raw as? AudioBridgeRawFrame.Text)?.text ?: break
                        val env = runCatching {
                            AudioBridgeJson.decodeFromString(AudioBridgeMessage.serializer(), text)
                        }.getOrNull() as? AudioBridgeMessage.SignedControlEnvelope ?: break
                        val verified = verifyAndDecodeControlMessage(
                            crypto = crypto,
                            controlKey = keys.controlKey,
                            expectedDirection = ControlDirection.SERVER_TO_CLIENT,
                            lastAcceptedCounter = lastServerRxCounter,
                            envelope = env,
                        ) ?: break
                        lastServerRxCounter = env.counter

                        when (verified) {
                            is AudioBridgeMessage.Stop -> {
                                outcome = ClientSessionOutcome.CleanStop
                                break
                            }
                            is AudioBridgeMessage.Error -> {
                                outcome = ClientSessionOutcome.FatalError(verified.code, verified.message)
                                break
                            }
                            else -> Unit
                        }
                    }
                } finally {
                    heartbeatJob.cancel()
                    receiverErrorJob.cancel()
                }
            }
            return outcome
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return ClientSessionOutcome.Dropped(established, e.message ?: "Connection dropped", verifiedServerDeviceId)
        } finally {
            derivedKeys?.zeroize()
            sessionControlKey?.fill(0)
            if (activeClientControlKey === sessionControlKey) {
                activeClientControlKey = null
            }
            if (activeClientTransport === transport) {
                activeClientTransport = null
            }
            runCatching { transport.close(CloseReason.Codes.NORMAL.code, "") }
        }
    }

    private suspend fun dialClientTransport(
        host: String,
        port: Int,
        deviceId: String,
        deviceName: String,
    ): AudioBridgeControlTransport {
        clientTransportDialer?.let { return it(host, port, deviceId, deviceName) }
        val client = wsHttpClient ?: error("HttpClientFactory is required for WebSocket connections")
        val authority = if (':' in host && !host.startsWith("[")) "[$host]" else host
        // Notice: NEVER sends X-Pairing-Token header on HTTP Upgrade!
        val wsSession = client.webSocketSession {
            url("ws://$authority:$port/audio-bridge")
            header("X-Device-Id", deviceId)
            header("X-Device-Name", deviceName)
        }
        return KtorWebSocketControlTransport(wsSession)
    }

    private suspend fun consumeQrTokenIfValid(
        serverDeviceId: String,
        clientDeviceId: String,
        clientPublicKey: String,
        clientNonce: String,
        providedProofB64: String,
    ): String? = qrMutex.withLock {
        val current = activeQrToken ?: return null
        if (clockMs() > current.expiresAtMs) {
            activeQrToken = null
            _activeQrTokenExpiryMs.value = null
            return null
        }
        val ok = verifyQrTokenProof(
            crypto = crypto,
            qrToken = current.token,
            serverDeviceId = serverDeviceId,
            clientDeviceId = clientDeviceId,
            clientPublicKey = clientPublicKey,
            clientNonce = clientNonce,
            providedProofB64 = providedProofB64,
        )
        if (ok) {
            // Single-use: invalidate immediately on first valid handshake
            activeQrToken = null
            _activeQrTokenExpiryMs.value = null
            current.token
        } else {
            null
        }
    }

    private fun canTakeOver(
        existing: ActiveHostSession,
        verifiedCandidatePubKey: String?,
    ): Boolean {
        return !existing.verifiedIdentityPublicKey.isNullOrBlank() &&
            !verifiedCandidatePubKey.isNullOrBlank() &&
            existing.verifiedIdentityPublicKey == verifiedCandidatePubKey
    }

    private suspend fun upsertTrustedDevice(device: TrustedAudioBridgeDevice) {
        val current = settingsStore.userSettings.value
        val filtered = current.allowedAudioBridgeDevices.filterNot { it.deviceId == device.deviceId }
        settingsStore.updateSettings(current.copy(allowedAudioBridgeDevices = filtered + device))
    }

    private suspend fun removePendingPermission(requestId: String) {
        permissionMutex.withLock {
            val removed = permissionQueue.removeAll { it.request.requestId == requestId }
            if (removed) {
                _pendingPermissionRequests.value = permissionQueue.map { it.request }
            }
        }
    }

    private suspend fun denyAllPendingPermissions() {
        val toDeny = permissionMutex.withLock {
            val list = permissionQueue.toList()
            permissionQueue.clear()
            _pendingPermissionRequests.value = emptyList()
            list
        }
        toDeny.forEach { it.deferred.complete(AudioBridgePermissionDecision.DENY) }
    }

    private suspend fun updateIdleHostState() {
        val enabled = settingsStore.userSettings.value.audioBridgeHostingEnabled
        _hostState.value = if (enabled) AudioBridgeHostState.HostingReady else AudioBridgeHostState.Idle
    }

    private fun generateNonZeroSessionId(): UInt {
        while (true) {
            val bytes = crypto.randomBytes(4)
            val id = ((bytes[0].toUInt() and 0xFFu) shl 24) or
                ((bytes[1].toUInt() and 0xFFu) shl 16) or
                ((bytes[2].toUInt() and 0xFFu) shl 8) or
                (bytes[3].toUInt() and 0xFFu)
            if (id != 0u) return id
        }
    }

    private suspend fun sendPlainMessage(transport: AudioBridgeControlTransport, msg: AudioBridgeMessage) {
        transport.sendText(AudioBridgeJson.encodeToString(AudioBridgeMessage.serializer(), msg))
    }

    private suspend fun sendPlainErrorAndClose(
        transport: AudioBridgeControlTransport,
        code: String,
        message: String,
        closeCode: Short,
    ) {
        runCatching {
            sendPlainMessage(transport, AudioBridgeMessage.Error(code = code, message = message))
        }
        runCatching { transport.close(closeCode, message) }
    }

    private suspend fun sendSignedSafe(active: ActiveHostSession, msg: AudioBridgeMessage) {
        runCatching {
            active.sendMutex.withLock {
                active.txCounter += 1L
                val envelope = signControlMessage(
                    crypto = crypto,
                    controlKey = active.controlKey,
                    direction = ControlDirection.SERVER_TO_CLIENT,
                    counter = active.txCounter,
                    message = msg,
                )
                active.transport.sendText(AudioBridgeJson.encodeToString(AudioBridgeMessage.serializer(), envelope))
            }
        }
    }

    private class BusyHostException : Exception("Host busy")
}

internal class KtorWebSocketControlTransport(
    private val session: WebSocketSession,
) : AudioBridgeControlTransport {
    override suspend fun sendText(text: String) {
        session.send(Frame.Text(text))
    }

    override suspend fun receiveFrame(): AudioBridgeRawFrame? {
        for (frame in session.incoming) {
            return when (frame) {
                is Frame.Text -> {
                    val size = frame.data.size
                    if (size > AudioBridgeConstants.MAX_CONTROL_FRAME_BYTES) {
                        AudioBridgeRawFrame.OversizedRejected
                    } else {
                        AudioBridgeRawFrame.Text(frame.readText(), size)
                    }
                }
                is Frame.Binary -> AudioBridgeRawFrame.BinaryRejected
                is Frame.Close -> {
                    val reason = frame.readReason()
                    AudioBridgeRawFrame.Closed(
                        code = reason?.code ?: CloseReason.Codes.NORMAL.code,
                        reason = reason?.message.orEmpty(),
                    )
                }
                else -> continue
            }
        }
        return null
    }

    override suspend fun close(code: Short, reason: String) {
        val reasonCode = CloseReason.Codes.byCode(code) ?: CloseReason.Codes.NORMAL
        session.close(CloseReason(reasonCode, reason))
    }
}
