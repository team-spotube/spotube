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

package org.spotube.spotube.core.zipline.host_apis

import kotlinx.coroutines.runBlocking
import org.spotube.plugin_interfaces.host_apis.HttpMethod
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RealHttpClientAPITest {

    @Test
    fun rejectsRelativeAndNonHttpUrls(): Unit = runBlocking {
        val api = RealHttpClientAPI()
        for (badUrl in listOf("", "/v1/tracks", "api.example.com/v1", "ws://example.com/ws", "file:///etc/passwd")) {
            val error = assertFailsWith<IllegalArgumentException> {
                api.request(HttpMethod.Get, badUrl, null, null)
            }
            assertTrue(error.message?.contains(badUrl) == true)
        }
    }

    @Test
    fun formatHttpRequestLogOmitsHeadersAndBodyAndRedactsSensitiveQueryParams() {
        val formatted = formatHttpRequestLog(
            HttpMethod.Post,
            "https://api.example.com/v1/query?page=2&access_token=secret123&api_key=k456&sort=asc",
        )
        assertEquals(
            "[POST] https://api.example.com/v1/query?page=2&access_token=<redacted>&api_key=<redacted>&sort=asc",
            formatted,
        )
        assertFalse("secret123" in formatted)
        assertFalse("k456" in formatted)
    }

    @Test
    fun redactUrlForLogLeavesUrlsWithoutQueryUntouched() {
        val url = "https://api-partner.spotify.com/pathfinder/v2/query"
        assertEquals(url, redactUrlForLog(url))
    }
}
