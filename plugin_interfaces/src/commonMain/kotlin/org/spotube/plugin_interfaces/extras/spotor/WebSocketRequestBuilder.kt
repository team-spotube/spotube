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

package org.spotube.plugin_interfaces.extras.spotor

import org.spotube.plugin_interfaces.host_apis.WebSocketConfig

class WebSocketRequestBuilder {
    var url: String = ""
    val headers: HeadersBuilder = HeadersBuilder()
    val parameters: ParametersBuilder = ParametersBuilder()
    var pingIntervalMillis: Long? = null
    var maxFrameSize: Long? = null

    fun url(value: String) {
        this.url = value
    }

    fun url(block: URLBuilder.() -> Unit) {
        val builder = URLBuilder().apply { protocol = "wss" }
        builder.block()
        this.url = builder.build()
    }

    fun parameter(key: String, value: String) {
        parameters.append(key, value)
    }

    fun headers(block: HeadersBuilder.() -> Unit) {
        headers.block()
    }

    internal fun buildConfig(): WebSocketConfig? {
        if (pingIntervalMillis == null && maxFrameSize == null) return null
        return WebSocketConfig(
            pingIntervalMillis = pingIntervalMillis,
            maxFrameSize = maxFrameSize
        )
    }
}
