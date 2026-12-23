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

import io.ktor.http.decodeURLQueryComponent
import io.ktor.http.encodeURLParameter
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.spotube.spotube.modules.settings.AudioBridgeBufferPreset
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

val AudioBridgeJson = Json {
    ignoreUnknownKeys = true
    classDiscriminator = "type"
    encodeDefaults = true
}

@Serializable
sealed class AudioBridgeMessage {
    @Serializable
    @SerialName("server_hello")
    data class ServerHello(
        val protocolVersion: Int = AudioBridgeConstants.PROTOCOL_VERSION,
        val serverDeviceId: String,
        val serverPublicKey: String,
        val serverNonce: String,
        val sessionId: UInt,
        val supportedCodecs: List<Int> = listOf(AudioBridgeConstants.CODEC_PCM_S16LE),
        val frameDurationMs: Int = AudioBridgeConstants.DEFAULT_FRAME_DURATION_MS,
    ) : AudioBridgeMessage()

    @Serializable
    @SerialName("client_hello")
    data class ClientHello(
        val protocolVersion: Int = AudioBridgeConstants.PROTOCOL_VERSION,
        val supportedCodecs: List<Int> = listOf(AudioBridgeConstants.CODEC_PCM_S16LE),
        val clientDeviceId: String,
        val clientDeviceName: String = "Unknown",
        val clientPublicKey: String,
        val clientNonce: String,
        val udpPort: Int,
        val bufferPreset: AudioBridgeBufferPreset = AudioBridgeBufferPreset.LOW_LATENCY,
        val rememberDevice: Boolean = false,
        val tokenProof: String? = null,
        val identityPublicKey: String? = null,
        val identitySignature: String? = null,
    ) : AudioBridgeMessage()

    /**
     * Signals that the host is prompting the user for approval.
     * Deliberately carries NO plaintext `sasCode` on the wire so both sides
     * must derive and display the 6-digit SAS locally from X25519 + transcript.
     */
    @Serializable
    @SerialName("waiting_for_permission")
    data class WaitingForPermission(
        val message: String,
    ) : AudioBridgeMessage()

    @Serializable
    @SerialName("session_accepted")
    data class SessionAccepted(
        val protocolVersion: Int = AudioBridgeConstants.PROTOCOL_VERSION,
        val sessionId: UInt,
        val serverDeviceId: String,
        val serverUdpPort: Int,
        val serverProof: String,
        val sampleRate: Int = AudioBridgeConstants.SAMPLE_RATE_HZ,
        val channels: Int = AudioBridgeConstants.CHANNELS,
        val bitDepth: Int = AudioBridgeConstants.BIT_DEPTH,
        val frameDurationMs: Int = AudioBridgeConstants.DEFAULT_FRAME_DURATION_MS,
        val codec: Int = AudioBridgeConstants.CODEC_PCM_S16LE,
    ) : AudioBridgeMessage()

    @Serializable
    @SerialName("busy")
    data class Busy(
        val message: String = "Audio Bridge host is already streaming to another device",
    ) : AudioBridgeMessage()

    @Serializable
    @SerialName("heartbeat_stats")
    data class HeartbeatStats(
        val packetLossPct: Float,
        val jitterMs: Float,
        val bufferDepthMs: Int,
        val diagnostics: String? = null,
    ) : AudioBridgeMessage()

    @Serializable
    @SerialName("stop")
    data class Stop(
        val reason: String = "stopped",
    ) : AudioBridgeMessage()

    @Serializable
    @SerialName("error")
    data class Error(
        val code: String,
        val message: String,
    ) : AudioBridgeMessage()

    @Serializable
    @SerialName("signed_control")
    data class SignedControlEnvelope(
        val counter: Long,
        val payloadJson: String,
        val hmacB64: String,
    ) : AudioBridgeMessage()
}

enum class ControlDirection(val label: String) {
    CLIENT_TO_SERVER("c2s"),
    SERVER_TO_CLIENT("s2c"),
}

/**
 * Canonical handshake transcript byte layout:
 * `u32BE(protocolVersion) || lp(serverDeviceId) || lp(clientDeviceId) ||
 *  lp(serverPublicKey) || lp(clientPublicKey) || lp(serverNonce) || lp(clientNonce) ||
 *  u32BE(sessionId) || u8(selectedCodec) || u8(frameDurationMs)`
 * where `lp(s) = u32BE(utf8Bytes.size) || utf8Bytes`.
 */
fun buildHandshakeTranscript(
    protocolVersion: Int,
    serverDeviceId: String,
    clientDeviceId: String,
    serverPublicKey: String,
    clientPublicKey: String,
    serverNonce: String,
    clientNonce: String,
    sessionId: UInt,
    selectedCodec: Int,
    frameDurationMs: Int,
): ByteArray {
    val sDev = serverDeviceId.encodeToByteArray()
    val cDev = clientDeviceId.encodeToByteArray()
    val sPub = serverPublicKey.encodeToByteArray()
    val cPub = clientPublicKey.encodeToByteArray()
    val sNon = serverNonce.encodeToByteArray()
    val cNon = clientNonce.encodeToByteArray()

    val totalSize = 4 +
        (4 + sDev.size) +
        (4 + cDev.size) +
        (4 + sPub.size) +
        (4 + cPub.size) +
        (4 + sNon.size) +
        (4 + cNon.size) +
        4 + 1 + 1

    val out = ByteArray(totalSize)
    var offset = 0
    offset = writeU32BE(out, offset, protocolVersion.toUInt())
    offset = writeLengthPrefixed(out, offset, sDev)
    offset = writeLengthPrefixed(out, offset, cDev)
    offset = writeLengthPrefixed(out, offset, sPub)
    offset = writeLengthPrefixed(out, offset, cPub)
    offset = writeLengthPrefixed(out, offset, sNon)
    offset = writeLengthPrefixed(out, offset, cNon)
    offset = writeU32BE(out, offset, sessionId)
    out[offset++] = (selectedCodec and 0xFF).toByte()
    out[offset] = (frameDurationMs and 0xFF).toByte()
    return out
}

/**
 * Input bytes for QR pairing proof:
 * `HMAC-SHA256(qrToken, "spotube-bridge-v1-client" || serverDeviceId || clientDeviceId || clientPublicKey || clientNonce)`
 * Length-prefixed internally to avoid field boundary ambiguity.
 */
fun buildQrTokenProofInput(
    serverDeviceId: String,
    clientDeviceId: String,
    clientPublicKey: String,
    clientNonce: String,
): ByteArray {
    val domain = "spotube-bridge-v1-client".encodeToByteArray()
    val sDev = serverDeviceId.encodeToByteArray()
    val cDev = clientDeviceId.encodeToByteArray()
    val cPub = clientPublicKey.encodeToByteArray()
    val cNon = clientNonce.encodeToByteArray()

    val total = (4 + domain.size) + (4 + sDev.size) + (4 + cDev.size) + (4 + cPub.size) + (4 + cNon.size)
    val out = ByteArray(total)
    var offset = 0
    offset = writeLengthPrefixed(out, offset, domain)
    offset = writeLengthPrefixed(out, offset, sDev)
    offset = writeLengthPrefixed(out, offset, cDev)
    offset = writeLengthPrefixed(out, offset, cPub)
    writeLengthPrefixed(out, offset, cNon)
    return out
}

@OptIn(ExperimentalEncodingApi::class)
fun computeQrTokenProof(
    crypto: AudioBridgeCrypto,
    qrToken: String,
    serverDeviceId: String,
    clientDeviceId: String,
    clientPublicKey: String,
    clientNonce: String,
): String {
    val input = buildQrTokenProofInput(serverDeviceId, clientDeviceId, clientPublicKey, clientNonce)
    val mac = crypto.hmacSha256(qrToken.encodeToByteArray(), input)
    return Base64.encode(mac)
}

@OptIn(ExperimentalEncodingApi::class)
fun verifyQrTokenProof(
    crypto: AudioBridgeCrypto,
    qrToken: String,
    serverDeviceId: String,
    clientDeviceId: String,
    clientPublicKey: String,
    clientNonce: String,
    providedProofB64: String,
): Boolean {
    val providedBytes = decodeBase64Strict(providedProofB64) ?: return false
    val expectedBytes = crypto.hmacSha256(
        qrToken.encodeToByteArray(),
        buildQrTokenProofInput(serverDeviceId, clientDeviceId, clientPublicKey, clientNonce),
    )
    return crypto.constantTimeEq(expectedBytes, providedBytes)
}

fun buildQrServerProofInput(
    serverDeviceId: String,
    serverPublicKey: String,
    serverNonce: String,
): ByteArray {
    val domain = "spotube-bridge-v1-server".encodeToByteArray()
    val sDev = serverDeviceId.encodeToByteArray()
    val sPub = serverPublicKey.encodeToByteArray()
    val sNon = serverNonce.encodeToByteArray()

    val total = (4 + domain.size) + (4 + sDev.size) + (4 + sPub.size) + (4 + sNon.size)
    val out = ByteArray(total)
    var offset = 0
    offset = writeLengthPrefixed(out, offset, domain)
    offset = writeLengthPrefixed(out, offset, sDev)
    offset = writeLengthPrefixed(out, offset, sPub)
    writeLengthPrefixed(out, offset, sNon)
    return out
}

@OptIn(ExperimentalEncodingApi::class)
fun computeServerProof(
    crypto: AudioBridgeCrypto,
    authKey: ByteArray,
    transcript: ByteArray,
    qrToken: String? = null,
    serverDeviceId: String? = null,
    serverPublicKey: String? = null,
    serverNonce: String? = null,
): String {
    val digest = sha256(transcript)
    val macInput = if (qrToken != null &&
        serverDeviceId != null &&
        serverPublicKey != null &&
        serverNonce != null
    ) {
        val qrServerMac = crypto.hmacSha256(
            qrToken.encodeToByteArray(),
            buildQrServerProofInput(serverDeviceId, serverPublicKey, serverNonce),
        )
        digest + qrServerMac
    } else {
        digest
    }
    return Base64.encode(crypto.hmacSha256(authKey, macInput))
}

@OptIn(ExperimentalEncodingApi::class)
fun verifyServerProof(
    crypto: AudioBridgeCrypto,
    authKey: ByteArray,
    transcript: ByteArray,
    providedProofB64: String,
    qrToken: String? = null,
    serverDeviceId: String? = null,
    serverPublicKey: String? = null,
    serverNonce: String? = null,
): Boolean {
    val providedBytes = decodeBase64Strict(providedProofB64) ?: return false
    val digest = sha256(transcript)
    val macInput = if (qrToken != null &&
        serverDeviceId != null &&
        serverPublicKey != null &&
        serverNonce != null
    ) {
        val qrServerMac = crypto.hmacSha256(
            qrToken.encodeToByteArray(),
            buildQrServerProofInput(serverDeviceId, serverPublicKey, serverNonce),
        )
        digest + qrServerMac
    } else {
        digest
    }
    val expectedBytes = crypto.hmacSha256(authKey, macInput)
    return crypto.constantTimeEq(expectedBytes, providedBytes)
}

@OptIn(ExperimentalEncodingApi::class)
fun signControlMessage(
    crypto: AudioBridgeCrypto,
    controlKey: ByteArray,
    direction: ControlDirection,
    counter: Long,
    message: AudioBridgeMessage,
): AudioBridgeMessage.SignedControlEnvelope {
    require(counter > 0L) { "Control envelope counter must be positive" }
    require(message !is AudioBridgeMessage.SignedControlEnvelope) { "Cannot nest SignedControlEnvelope" }
    val payloadJson = AudioBridgeJson.encodeToString(AudioBridgeMessage.serializer(), message)
    val macInput = buildControlMacInput(direction, counter, payloadJson)
    val mac = crypto.hmacSha256(controlKey, macInput)
    return AudioBridgeMessage.SignedControlEnvelope(
        counter = counter,
        payloadJson = payloadJson,
        hmacB64 = Base64.encode(mac),
    )
}

@OptIn(ExperimentalEncodingApi::class)
fun verifyAndDecodeControlMessage(
    crypto: AudioBridgeCrypto,
    controlKey: ByteArray,
    expectedDirection: ControlDirection,
    lastAcceptedCounter: Long,
    envelope: AudioBridgeMessage.SignedControlEnvelope,
): AudioBridgeMessage? {
    if (envelope.counter <= lastAcceptedCounter) return null
    val providedMac = decodeBase64Strict(envelope.hmacB64) ?: return null
    val expectedMac = crypto.hmacSha256(
        controlKey,
        buildControlMacInput(expectedDirection, envelope.counter, envelope.payloadJson),
    )
    if (!crypto.constantTimeEq(expectedMac, providedMac)) return null
    val decoded = runCatching {
        AudioBridgeJson.decodeFromString(AudioBridgeMessage.serializer(), envelope.payloadJson)
    }.getOrNull() ?: return null
    // Reject nested envelopes or handshake messages inside post-handshake control frames.
    return when (decoded) {
        is AudioBridgeMessage.HeartbeatStats,
        is AudioBridgeMessage.Stop,
        is AudioBridgeMessage.Error,
        -> decoded
        else -> null
    }
}

private fun buildControlMacInput(
    direction: ControlDirection,
    counter: Long,
    payloadJson: String,
): ByteArray {
    val domain = "spotube-bridge-v1-ctrl-mac".encodeToByteArray()
    val dir = direction.label.encodeToByteArray()
    val payload = payloadJson.encodeToByteArray()
    val out = ByteArray((4 + domain.size) + (4 + dir.size) + 8 + (4 + payload.size))
    var offset = 0
    offset = writeLengthPrefixed(out, offset, domain)
    offset = writeLengthPrefixed(out, offset, dir)
    offset = writeU64BE(out, offset, counter)
    writeLengthPrefixed(out, offset, payload)
    return out
}

/**
 * Validated LAN-only QR pairing URI:
 * `spotube-bridge://connect?host=<ip>&port=<port>&token=<token>&deviceId=<id>`
 */
data class AudioBridgeQrUri(
    /** Normalized raw IP address without brackets (e.g. `192.168.1.50` or `fd00::1`). */
    val host: String,
    val port: Int,
    val token: String,
    val deviceId: String,
) {
    /** Authority-ready host (IPv6 literals bracketed). */
    val authorityHost: String
        get() = if (':' in host && !host.startsWith("[")) "[$host]" else host

    fun toUriString(): String {
        val hostParam = authorityHost.encodeURLParameter()
        val tokenParam = token.encodeURLParameter()
        val deviceParam = deviceId.encodeURLParameter()
        return "${AudioBridgeConstants.QR_SCHEME}://${AudioBridgeConstants.QR_HOST}" +
            "?host=$hostParam&port=$port&token=$tokenParam&deviceId=$deviceParam"
    }

    companion object {
        private val TOKEN_REGEX = Regex("^[A-Za-z0-9_-]{22,128}$")

        fun build(
            host: String,
            port: Int,
            token: String,
            deviceId: String,
        ): Result<AudioBridgeQrUri> {
            val trimmedHost = host.trim()
            val normalized = validatePrivateOrLinkLocalHost(trimmedHost, requireBracketsForIpv6 = false)
                ?: return Result.failure(IllegalArgumentException("Host must be a private or link-local LAN IP literal"))
            if (port !in AudioBridgeConstants.MIN_DYNAMIC_PORT..AudioBridgeConstants.MAX_PORT) {
                return Result.failure(IllegalArgumentException("Port must be in 1024..65535"))
            }
            if (!TOKEN_REGEX.matches(token)) {
                return Result.failure(IllegalArgumentException("QR token must be >=128-bit base64url"))
            }
            val cleanDeviceId = deviceId.trim()
            if (cleanDeviceId.isEmpty() || cleanDeviceId.length > 128) {
                return Result.failure(IllegalArgumentException("Invalid deviceId"))
            }
            return Result.success(AudioBridgeQrUri(normalized, port, token, cleanDeviceId))
        }

        fun parse(rawUri: String): Result<AudioBridgeQrUri> {
            val trimmed = rawUri.trim()
            val schemeSep = trimmed.indexOf("://")
            if (schemeSep <= 0) {
                return Result.failure(IllegalArgumentException("Missing URI scheme"))
            }
            val scheme = trimmed.substring(0, schemeSep)
            if (!scheme.equals(AudioBridgeConstants.QR_SCHEME, ignoreCase = true)) {
                return Result.failure(IllegalArgumentException("Unsupported scheme: $scheme"))
            }
            val remainder = trimmed.substring(schemeSep + 3)
            val queryIdx = remainder.indexOf('?')
            if (queryIdx <= 0) {
                return Result.failure(IllegalArgumentException("Missing query parameters"))
            }
            val authorityAndPath = remainder.substring(0, queryIdx)
            val cleanAuthority = authorityAndPath.trimEnd('/')
            if (!cleanAuthority.equals(AudioBridgeConstants.QR_HOST, ignoreCase = true)) {
                return Result.failure(IllegalArgumentException("Unsupported URI host: $authorityAndPath"))
            }

            val queryString = remainder.substring(queryIdx + 1).substringBefore('#')
            val params = mutableMapOf<String, String>()
            for (pair in queryString.split('&')) {
                if (pair.isEmpty()) continue
                val eq = pair.indexOf('=')
                if (eq <= 0) return Result.failure(IllegalArgumentException("Malformed query parameter"))
                val key = pair.substring(0, eq).decodeURLQueryComponent()
                val value = pair.substring(eq + 1).decodeURLQueryComponent()
                params[key] = value
            }

            val rawHost = params["host"]?.trim()
                ?: return Result.failure(IllegalArgumentException("Missing host parameter"))
            val normalizedHost = validatePrivateOrLinkLocalHost(rawHost, requireBracketsForIpv6 = true)
                ?: return Result.failure(IllegalArgumentException("Host must be a private or link-local IP literal (IPv6 must be bracketed)"))

            val port = params["port"]?.trim()?.toIntOrNull()
                ?: return Result.failure(IllegalArgumentException("Invalid port parameter"))
            if (port !in AudioBridgeConstants.MIN_DYNAMIC_PORT..AudioBridgeConstants.MAX_PORT) {
                return Result.failure(IllegalArgumentException("Port out of allowed range 1024..65535"))
            }

            val token = params["token"]?.trim().orEmpty()
            if (!TOKEN_REGEX.matches(token)) {
                return Result.failure(IllegalArgumentException("Invalid or weak pairing token"))
            }

            val deviceId = params["deviceId"]?.trim().orEmpty()
            if (deviceId.isEmpty() || deviceId.length > 128) {
                return Result.failure(IllegalArgumentException("Missing or invalid deviceId"))
            }

            return Result.success(
                AudioBridgeQrUri(
                    host = normalizedHost,
                    port = port,
                    token = token,
                    deviceId = deviceId,
                )
            )
        }
    }
}

/**
 * Validates that [rawHost] is strictly a private or link-local LAN IP literal:
 * - IPv4 RFC 1918 (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`) or link-local (`169.254.0.0/16`)
 * - IPv6 RFC 4193 Unique Local (`fc00::/7`) or link-local (`fe80::/10`)
 * Rejects hostnames, public IPs, loopback (`127.*`, `::1`), multicast, broadcast, and unspecified addresses.
 */
internal fun validatePrivateOrLinkLocalHost(
    rawHost: String,
    requireBracketsForIpv6: Boolean,
): String? {
    val trimmed = rawHost.trim()
    if (trimmed.isEmpty()) return null

    if (trimmed.startsWith("[") || trimmed.endsWith("]")) {
        if (!trimmed.startsWith("[") || !trimmed.endsWith("]")) return null
        val inner = trimmed.substring(1, trimmed.length - 1)
        return validatePrivateOrLinkLocalIpv6(inner)
    }

    if (':' in trimmed) {
        if (requireBracketsForIpv6) return null
        return validatePrivateOrLinkLocalIpv6(trimmed)
    }

    val octets = parseIpv4Strict(trimmed) ?: return null
    val isRfc1918 = octets[0] == 10 ||
        (octets[0] == 172 && octets[1] in 16..31) ||
        (octets[0] == 192 && octets[1] == 168)
    val isLinkLocal = octets[0] == 169 && octets[1] == 254
    return if (isRfc1918 || isLinkLocal) trimmed else null
}

private fun validatePrivateOrLinkLocalIpv6(inner: String): String? {
    if (inner.isEmpty() || '.' in inner) return null
    val percentIdx = inner.indexOf('%')
    val addrPart = if (percentIdx >= 0) inner.substring(0, percentIdx) else inner
    val zonePart = if (percentIdx >= 0) inner.substring(percentIdx + 1) else null
    if (zonePart != null && (zonePart.isEmpty() || !zonePart.all { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' })) {
        return null
    }
    val hextets = parseIpv6Hextets(addrPart) ?: return null
    val isAllZero = hextets.all { it == 0 }
    if (isAllZero) return null
    val isLoopback = (0..6).all { hextets[it] == 0 } && hextets[7] == 1
    if (isLoopback) return null

    val first = hextets[0]
    val isUniqueLocal = (first and 0xFE00) == 0xFC00 // fc00::/7 (includes fd00::/8)
    val isLinkLocal = (first and 0xFFC0) == 0xFE80 // fe80::/10
    if (zonePart != null && !isLinkLocal) return null
    return if (isUniqueLocal || isLinkLocal) inner.lowercase() else null
}

/**
 * Validates that a WebSocket peer IP is safe as a UDP audio target:
 * rejects unspecified (`0.0.0.0`, `::`), multicast (`224.0.0.0/4`, `ff00::/8`),
 * and limited broadcast (`255.255.255.255`), while allowing unicast IPv4/IPv6 peers.
 */
/**
 * Normalizes a peer IP literal reported by Ktor/JVM sockets (strips leading `/`, brackets,
 * `%zone` suffixes, lowercases, and unwraps IPv4-mapped IPv6 `::ffff:a.b.c.d` to `a.b.c.d`).
 */
fun normalizePeerIp(host: String): String {
    val cleaned = host.trim()
        .removePrefix("[")
        .removeSuffix("]")
        .removePrefix("/")
        .substringBefore('%')
        .lowercase()
    if (cleaned.startsWith("::ffff:") && '.' in cleaned) {
        val mapped = cleaned.removePrefix("::ffff:")
        if (parseIpv4Strict(mapped) != null) return mapped
    }
    return cleaned
}

fun isAllowedUdpPeerIp(host: String): Boolean {
    val cleaned = normalizePeerIp(host)
    if (cleaned.isEmpty()) return false

    if (':' !in cleaned) {
        val octets = parseIpv4Strict(cleaned) ?: return false
        if (octets.all { it == 0 }) return false // 0.0.0.0
        if (octets[0] in 224..239) return false // multicast
        if (octets.all { it == 255 }) return false // 255.255.255.255 broadcast
        return true
    }

    val hextets = parseIpv6Hextets(cleaned) ?: return false
    if (hextets.all { it == 0 }) return false // :: unspecified
    if ((hextets[0] and 0xFF00) == 0xFF00) return false // ff00::/8 multicast
    return true
}

internal fun parseIpv4Strict(address: String): IntArray? {
    val parts = address.split('.')
    if (parts.size != 4) return null
    val out = IntArray(4)
    for (i in 0 until 4) {
        val p = parts[i]
        if (p.isEmpty() || p.length > 3 || !p.all(Char::isDigit)) return null
        if (p.length > 1 && p[0] == '0') return null
        val v = p.toIntOrNull() ?: return null
        if (v !in 0..255) return null
        out[i] = v
    }
    return out
}

internal fun parseIpv6Hextets(address: String): IntArray? {
    if (address.isEmpty()) return null
    val doubleColonIdx = address.indexOf("::")
    if (doubleColonIdx != -1 && address.indexOf("::", doubleColonIdx + 2) != -1) return null
    val leftParts = if (doubleColonIdx == -1) {
        address.split(':')
    } else {
        val left = address.substring(0, doubleColonIdx)
        if (left.isEmpty()) emptyList() else left.split(':')
    }
    val rightParts = if (doubleColonIdx == -1) {
        emptyList()
    } else {
        val right = address.substring(doubleColonIdx + 2)
        if (right.isEmpty()) emptyList() else right.split(':')
    }
    val missing = if (doubleColonIdx == -1) 0 else 8 - (leftParts.size + rightParts.size)
    if (missing < 0) return null
    if (doubleColonIdx == -1 && leftParts.size != 8) return null
    if (doubleColonIdx != -1 && leftParts.size + rightParts.size >= 8) return null

    val result = IntArray(8)
    var idx = 0
    for (part in leftParts) {
        if (part.isEmpty() || part.length > 4) return null
        val value = part.toIntOrNull(16) ?: return null
        if (value !in 0..0xFFFF) return null
        result[idx++] = value
    }
    idx += missing
    for (part in rightParts) {
        if (part.isEmpty() || part.length > 4) return null
        val value = part.toIntOrNull(16) ?: return null
        if (value !in 0..0xFFFF) return null
        result[idx++] = value
    }
    return result
}

@OptIn(ExperimentalEncodingApi::class)
internal fun decodeBase64Strict(value: String): ByteArray? =
    runCatching { Base64.decode(value) }.getOrNull()

@OptIn(ExperimentalEncodingApi::class)
internal fun encodeBase64UrlNoPad(bytes: ByteArray): String =
    Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(bytes)

@OptIn(ExperimentalEncodingApi::class)
internal fun encodeBase64(bytes: ByteArray): String = Base64.encode(bytes)

internal fun bytesToHex(bytes: ByteArray): String {
    val hexChars = "0123456789abcdef"
    val out = CharArray(bytes.size * 2)
    for (i in bytes.indices) {
        val v = bytes[i].toInt() and 0xFF
        out[i * 2] = hexChars[v ushr 4]
        out[i * 2 + 1] = hexChars[v and 0x0F]
    }
    return out.concatToString()
}

private fun writeU32BE(buf: ByteArray, offset: Int, value: UInt): Int {
    buf[offset] = ((value shr 24) and 0xFFu).toByte()
    buf[offset + 1] = ((value shr 16) and 0xFFu).toByte()
    buf[offset + 2] = ((value shr 8) and 0xFFu).toByte()
    buf[offset + 3] = (value and 0xFFu).toByte()
    return offset + 4
}

private fun writeU64BE(buf: ByteArray, offset: Int, value: Long): Int {
    for (shift in 56 downTo 0 step 8) {
        buf[offset + (56 - shift) / 8] = ((value ushr shift) and 0xFFL).toByte()
    }
    return offset + 8
}

private fun writeLengthPrefixed(buf: ByteArray, offset: Int, bytes: ByteArray): Int {
    val next = writeU32BE(buf, offset, bytes.size.toUInt())
    bytes.copyInto(buf, next)
    return next + bytes.size
}

/**
 * Pure-Kotlin synchronous FIPS 180-4 SHA-256 implementation so transcript hashing
 * works uniformly across all KMP targets without suspend/platform overhead.
 */
internal fun sha256(input: ByteArray): ByteArray {
    val k = SHA256_K
    var h0 = 0x6a09e667
    var h1 = -0x4498517b // 0xbb67ae85
    var h2 = 0x3c6ef372
    var h3 = -0x5ab00ac6 // 0xa54ff53a
    var h4 = 0x510e527f
    var h5 = -0x64fa9774 // 0x9b05688c
    var h6 = 0x1f83d9ab
    var h7 = 0x5be0cd19

    val bitLen = input.size.toLong() * 8L
    val padLen = ((56 - (input.size + 1) % 64) + 64) % 64
    val totalLen = input.size + 1 + padLen + 8
    val padded = ByteArray(totalLen)
    input.copyInto(padded, 0)
    padded[input.size] = 0x80.toByte()
    writeU64BE(padded, totalLen - 8, bitLen)

    val w = IntArray(64)
    var blockOffset = 0
    while (blockOffset < totalLen) {
        for (i in 0 until 16) {
            val idx = blockOffset + i * 4
            w[i] = ((padded[idx].toInt() and 0xFF) shl 24) or
                ((padded[idx + 1].toInt() and 0xFF) shl 16) or
                ((padded[idx + 2].toInt() and 0xFF) shl 8) or
                (padded[idx + 3].toInt() and 0xFF)
        }
        for (i in 16 until 64) {
            val s0 = w[i - 15].rotateRight(7) xor w[i - 15].rotateRight(18) xor (w[i - 15] ushr 3)
            val s1 = w[i - 2].rotateRight(17) xor w[i - 2].rotateRight(19) xor (w[i - 2] ushr 10)
            w[i] = w[i - 16] + s0 + w[i - 7] + s1
        }

        var a = h0
        var b = h1
        var c = h2
        var d = h3
        var e = h4
        var f = h5
        var g = h6
        var h = h7

        for (i in 0 until 64) {
            val s1 = e.rotateRight(6) xor e.rotateRight(11) xor e.rotateRight(25)
            val ch = (e and f) xor (e.inv() and g)
            val temp1 = h + s1 + ch + k[i] + w[i]
            val s0 = a.rotateRight(2) xor a.rotateRight(13) xor a.rotateRight(22)
            val maj = (a and b) xor (a and c) xor (b and c)
            val temp2 = s0 + maj

            h = g
            g = f
            f = e
            e = d + temp1
            d = c
            c = b
            b = a
            a = temp1 + temp2
        }

        h0 += a
        h1 += b
        h2 += c
        h3 += d
        h4 += e
        h5 += f
        h6 += g
        h7 += h
        blockOffset += 64
    }

    val out = ByteArray(32)
    val hs = intArrayOf(h0, h1, h2, h3, h4, h5, h6, h7)
    for (i in 0 until 8) {
        writeU32BE(out, i * 4, hs[i].toUInt())
    }
    return out
}

private val SHA256_K = intArrayOf(
    0x428a2f98, 0x71374491, -0x4a3f0431, -0x164a245b, 0x3956c25b, 0x59f111f1, -0x6dc07d5c, -0x54e3a12b,
    -0x27f85568, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, -0x7f214e02, -0x6423f959, -0x3e640e8c,
    -0x1b64963f, -0x1041b87a, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    -0x67c1aeae, -0x57ce3993, -0x4ffcd838, -0x40a68039, -0x391ff40d, -0x2a586eb9, 0x06ca6351, 0x14292967,
    0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, -0x7e3d36d2, -0x6d8dd37b,
    -0x5d40175f, -0x57e599b5, -0x3db47490, -0x3893ae5d, -0x2e6d17e7, -0x2966f9dc, -0x0bf1ca7b, 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
    0x748f82ee, 0x78a5636f, -0x7b3787ec, -0x7338fdf8, -0x6f410006, -0x5baf9315, -0x41065c09, -0x398e870e,
)
