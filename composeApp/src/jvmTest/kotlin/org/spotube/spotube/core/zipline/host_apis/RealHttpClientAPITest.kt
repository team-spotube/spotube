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
import kotlin.test.assertFailsWith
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
}
