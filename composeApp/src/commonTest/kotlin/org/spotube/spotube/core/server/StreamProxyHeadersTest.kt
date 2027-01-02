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

package org.spotube.spotube.core.server

import io.ktor.http.HeadersBuilder
import io.ktor.http.HttpHeaders
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StreamProxyHeadersTest {
    // Lowercase names and values as googlevideo sends them
    private val upstream =
        HeadersBuilder()
            .apply {
                append("accept-ranges", "bytes")
                append("alt-svc", "h3=\":443\"")
                append("cache-control", "private, max-age=21298")
                append("connection", "keep-alive")
                append("content-length", "3523553")
                append("content-range", "bytes 0-3523552/3523553")
                append("content-type", "audio/webm")
                append("last-modified", "Tue, 18 Feb 2025 22:42:11 GMT")
            }.build()

    @Test
    fun `keeps the headers a player needs to seek`() {
        val forwarded = upstream.passthroughForPlayer()
        assertEquals("bytes 0-3523552/3523553", forwarded["Content-Range"])
        assertEquals("bytes", forwarded["Accept-Ranges"])
        assertEquals("Tue, 18 Feb 2025 22:42:11 GMT", forwarded["Last-Modified"])
    }

    @Test
    fun `drops headers that are duplicated or hop-by-hop`() {
        val forwarded = upstream.passthroughForPlayer()
        // Length and type are set on the OutgoingContent; forwarding them too emits them twice
        assertNull(forwarded["Content-Length"])
        assertNull(forwarded["Content-Type"])
        assertNull(forwarded["Connection"])
        assertNull(forwarded["Alt-Svc"])
        assertNull(forwarded["Cache-Control"])
    }

    @Test
    fun `plugin headers replace the player user agent and add allowed headers`() {
        val request =
            HeadersBuilder()
                .apply {
                    append(HttpHeaders.UserAgent, "Spotube/1.0")
                    append(HttpHeaders.Range, "bytes=0-1023")
                    applyPluginHeaders(
                        mapOf(
                            "referer" to " https://www.bilibili.com/ ",
                            "User-Agent" to "Mozilla/5.0",
                            "Origin" to "https://www.bilibili.com",
                            "Accept" to "audio/webm",
                            "Accept-Language" to "zh-CN",
                        ),
                    )
                }.build()

        assertEquals("Mozilla/5.0", request[HttpHeaders.UserAgent])
        assertEquals("https://www.bilibili.com/", request["Referer"])
        assertEquals("https://www.bilibili.com", request[HttpHeaders.Origin])
        assertEquals("audio/webm", request[HttpHeaders.Accept])
        assertEquals("zh-CN", request[HttpHeaders.AcceptLanguage])
        assertEquals("bytes=0-1023", request[HttpHeaders.Range], "the player owns Range")
    }

    @Test
    fun `plugin cannot override player headers or add credentials and transport headers`() {
        val request =
            HeadersBuilder()
                .apply {
                    append(HttpHeaders.Range, "bytes=0-1023")
                    append(HttpHeaders.IfRange, "etag-value")
                    applyPluginHeaders(
                        mapOf(
                            "Range" to "bytes=0-1",
                            "If-Range" to "other",
                            "Host" to "evil.example",
                            "Authorization" to "Bearer secret",
                            "Cookie" to "session=secret",
                            "Connection" to "close",
                            "Content-Length" to "0",
                            "Transfer-Encoding" to "chunked",
                            "X-Forwarded-For" to "203.0.113.1",
                        ),
                    )
                }.build()

        assertEquals("bytes=0-1023", request[HttpHeaders.Range])
        assertEquals("etag-value", request[HttpHeaders.IfRange])
        assertNull(request["Host"])
        assertNull(request["Authorization"])
        assertNull(request["Cookie"])
        assertNull(request["Connection"])
        assertNull(request["Content-Length"])
        assertNull(request["Transfer-Encoding"])
        assertNull(request["X-Forwarded-For"])
    }

    @Test
    fun `plugin headers with line breaks or blank values are ignored`() {
        val request =
            HeadersBuilder()
                .apply {
                    applyPluginHeaders(
                        mapOf(
                            "Referer" to "https://www.bilibili.com/\r\nX-Injected: 1",
                            "X-Evil\r\n" to "value",
                            "User-Agent" to "Mozilla/5.0\nInjected",
                            "Origin" to "   ",
                            "Accept-Language" to "中文",
                        ),
                    )
                }.build()

        assertNull(request["Referer"])
        assertNull(request["X-Injected"])
        assertNull(request["X-Evil"])
        assertNull(request[HttpHeaders.UserAgent])
        assertNull(request[HttpHeaders.Origin])
        assertNull(request[HttpHeaders.AcceptLanguage], "OkHttp refuses to send it")
    }
}
