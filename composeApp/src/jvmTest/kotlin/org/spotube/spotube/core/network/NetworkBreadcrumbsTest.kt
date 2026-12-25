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

package org.spotube.spotube.core.network

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Watching requests must not change them, also for clients derived from the shared one. */
class NetworkBreadcrumbsTest {
    @Test
    fun responsesAndErrorsPassThrough() = runBlocking<Unit> {
        val shared = HttpClient(MockEngine { request ->
            when (request.url.encodedPath) {
                "/ok" -> respond("body")
                "/missing" -> respondError(HttpStatusCode.NotFound, "gone")
                else -> throw IOException("offline")
            }
        }) { install(NetworkBreadcrumbs) }
        for (client in listOf(shared, shared.config { })) {
            assertEquals("body", client.get("https://example.com/ok").bodyAsText())
            val missing = client.get("https://example.com/missing")
            assertEquals(HttpStatusCode.NotFound, missing.status)
            assertEquals("gone", missing.bodyAsText())
            assertFailsWith<IOException> { client.get("https://example.com/broken") }
        }
    }
}
