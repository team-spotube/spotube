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

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentLength
import io.ktor.utils.io.readAvailable

internal const val DOWNLOAD_RANGE_SIZE = 1024L * 1024

/**
 * Downloads [url] a range at a time, the way a player reads it: some stream hosts refuse a
 * request for the whole file. A server that ignores ranges sends everything in the first answer.
 *
 * @param check throws if the answer must not be saved.
 * @param write receives the bytes in order, with the total size (0 when unknown).
 */
internal suspend fun HttpClient.downloadInRanges(
    url: String,
    check: suspend (HttpResponse) -> Unit,
    write: (bytes: ByteArray, count: Int, total: Long) -> Unit,
) {
    val buffer = ByteArray(64 * 1024)
    var offset = 0L
    var total = 0L
    do {
        var whole = false
        val before = offset
        prepareGet(url) {
            header(HttpHeaders.Range, "bytes=$offset-${offset + DOWNLOAD_RANGE_SIZE - 1}")
        }.execute { response ->
            check(response)
            if (response.status == HttpStatusCode.PartialContent) {
                total = response.headers[HttpHeaders.ContentRange]?.substringAfterLast('/')?.toLongOrNull()
                    ?: error("A partial answer without the file's size")
            } else {
                check(offset == 0L) { "The server stopped honouring ranges" }
                whole = true
                total = response.contentLength() ?: 0L
            }
            val channel = response.bodyAsChannel()
            while (true) {
                val read = channel.readAvailable(buffer, 0, buffer.size)
                if (read < 0) break
                if (read == 0) continue
                write(buffer, read, total)
                offset += read
            }
        }
        check(whole || offset > before) { "The server sent an empty range" }
    } while (!whole && offset < total)
}
