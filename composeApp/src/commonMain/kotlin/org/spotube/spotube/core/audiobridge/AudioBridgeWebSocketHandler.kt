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

import io.ktor.server.websocket.WebSocketServerSession

/**
 * Ktor WebSocket endpoint adapter for `/audio-bridge`.
 *
 * Security boundaries enforced here + in `LocalServer`:
 * - Non-empty HTTP `Origin` header is rejected pre-upgrade with HTTP `403 Forbidden` by `LocalServer`
 * - `X-Request-Id` and `X-Pairing-Token` headers are deliberately ignored
 * - Text frames exceeding 4 KB and binary frames are rejected by [KtorWebSocketControlTransport]
 */
class AudioBridgeWebSocketHandler(
    private val sessionManager: AudioBridgeSessionManager,
) {
    suspend fun handleConnection(session: WebSocketServerSession) {
        val rawPeer = session.call.request.local.remoteAddress.ifBlank { session.call.request.local.remoteHost }
        val peerIp = normalizePeerIp(rawPeer)
        val deviceId = session.call.request.headers["X-Device-Id"]
        val deviceName = session.call.request.headers["X-Device-Name"]
        val transport = KtorWebSocketControlTransport(session)
        sessionManager.handleHostConnection(
            transport = transport,
            peerIp = peerIp,
            headerDeviceId = deviceId,
            headerDeviceName = deviceName,
        )
    }
}
