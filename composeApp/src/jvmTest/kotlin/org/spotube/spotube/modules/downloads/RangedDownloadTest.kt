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

package org.spotube.spotube.modules.downloads

import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class RangedDownloadTest {
    private val file = ByteArray((DOWNLOAD_RANGE_SIZE * 2 + 500).toInt()) { (it % 251).toByte() }
    private val asked = mutableListOf<String?>()
    private var ranges = true
    private val server =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/a") { exchange ->
                val range = exchange.requestHeaders.getFirst("Range")
                asked += range
                if (ranges && range != null) {
                    val (from, to) = range.removePrefix("bytes=").split('-').map { it.toLong() }
                    val end = minOf(to, file.size - 1L)
                    exchange.responseHeaders.add("Content-Range", "bytes $from-$end/${file.size}")
                    exchange.sendResponseHeaders(206, end - from + 1)
                    exchange.responseBody.write(file, from.toInt(), (end - from + 1).toInt())
                } else {
                    exchange.sendResponseHeaders(200, file.size.toLong())
                    exchange.responseBody.write(file)
                }
                exchange.close()
            }
            start()
        }
    private val client = HttpClient()

    @AfterTest
    fun stop() {
        client.close()
        server.stop(0)
    }

    private fun download(): ByteArray {
        val out = ByteArrayOutputStream()
        runBlocking {
            client.downloadInRanges("http://127.0.0.1:${server.address.port}/a", check = {}) { bytes, count, total ->
                assertEquals(file.size.toLong(), total)
                out.write(bytes, 0, count)
            }
        }
        return out.toByteArray()
    }

    @Test
    fun putsTheRangesTogether() {
        assertContentEquals(file, download())
        assertEquals(3, asked.size)
    }

    @Test
    fun takesTheWholeFileFromAServerWithoutRanges() {
        ranges = false
        assertContentEquals(file, download())
        assertEquals(1, asked.size)
    }
}
