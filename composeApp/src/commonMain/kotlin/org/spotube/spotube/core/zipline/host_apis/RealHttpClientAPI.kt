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

import org.koin.core.component.inject
import org.spotube.spotube.core.network.HttpClientFactory
import org.spotube.plugin_interfaces.host_apis.HttpClientAPI
import org.spotube.plugin_interfaces.host_apis.HttpMethod
import org.spotube.plugin_interfaces.host_apis.HttpResponse
import org.spotube.spotube.core.di.injectLogger
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.takeFrom
import org.koin.core.component.KoinComponent
import org.spotube.spotube.core.network.github.GitHubClient
import org.spotube.spotube.core.network.github.GitHubRateLimitedException
import org.spotube.spotube.core.network.github.GitHubTtl

class RealHttpClientAPI : HttpClientAPI, KoinComponent {
    val logger by injectLogger<RealHttpClientAPI>()
    private val httpClientFactory: HttpClientFactory by inject()
    private val httpClient get() = httpClientFactory.default
    private val github: GitHubClient by inject()

    override suspend fun request(
        method: HttpMethod,
        url: String,
        requestHeaders: Map<String, String>?,
        body: String?
    ): HttpResponse {
        require(
            url.startsWith("http://", ignoreCase = true) ||
                url.startsWith("https://", ignoreCase = true)
        ) {
            "HttpClientAPI requires an absolute http(s) URL: $url"
        }
        logger.d { formatHttpRequestLog(method, url) }
        if (method == HttpMethod.Get && isSharedGitHubRequest(url, requestHeaders)) return gitHubGet(url)

        val res = httpClient.request {
            this.method = when (method) {
                HttpMethod.Get -> io.ktor.http.HttpMethod.Get
                HttpMethod.Post -> io.ktor.http.HttpMethod.Post
                HttpMethod.Put -> io.ktor.http.HttpMethod.Put
                HttpMethod.Delete -> io.ktor.http.HttpMethod.Delete
                HttpMethod.Patch -> io.ktor.http.HttpMethod.Patch
                HttpMethod.Head -> io.ktor.http.HttpMethod.Head
                HttpMethod.Options -> io.ktor.http.HttpMethod.Options
            }
            this.url {
                takeFrom(url)
            }
            requestHeaders?.forEach { (key, value) ->
                headers.append(key, value)
            }
            body?.let { setBody(it) }
        }

        return HttpResponse(
            statusCode = res.status.value,
            headers = res.headers.entries().associate { it.key to it.value.joinToString(",") },
            body = res.bodyAsText()
        )
    }

    /**
     * Unauthenticated GitHub API reads (in practice: plugins checking their own releases for updates) share the app's
     * [GitHubClient], so every plugin's check is cached for a day and counts against one tracked rate limit instead
     * of each plugin spending the IP's 60 requests an hour on its own. Authenticated requests have their own limit and
     * go out as they are.
     */
    private fun isSharedGitHubRequest(url: String, headers: Map<String, String>?): Boolean {
        if (!GitHubClient.isApiUrl(url)) return false
        val names = headers?.keys?.map { it.lowercase() }.orEmpty()
        if ("authorization" in names) return false
        val accept = headers?.entries?.firstOrNull { it.key.equals("accept", ignoreCase = true) }?.value
        return accept == null || "json" in accept || accept == "*/*"
    }

    private suspend fun gitHubGet(url: String): HttpResponse {
        val ttl = if ("/releases" in url) GitHubTtl.UPDATE_CHECK else GitHubTtl.PLUGIN_OTHER
        return try {
            val res = github.get(url, ttl, background = true)
            HttpResponse(
                statusCode = res.status,
                headers = buildMap {
                    put("Content-Type", "application/json; charset=utf-8")
                    res.etag?.let { put("ETag", it) }
                },
                body = res.body,
            )
        } catch (e: GitHubRateLimitedException) {
            logger.w { "Held back plugin GitHub request (rate limit, ${e.retryAfterSeconds}s): ${redactUrlForLog(url)}" }
            HttpResponse(
                statusCode = 429,
                headers = mapOf("Content-Type" to "application/json", "Retry-After" to e.retryAfterSeconds.toString()),
                body = """{"message":"API rate limit exceeded (held back by Spotube)"}""",
            )
        }
    }
}

private val SENSITIVE_QUERY_PARAM = Regex(
    "(?i)(^|[&?])([^=&]*(?:token|auth|key|secret|password|passwd|cookie|session|sig|signature|credential)[^=&]*)=([^&#]*)"
)

/** Formats a plugin HTTP request for logs without headers, body, or sensitive query values. */
internal fun formatHttpRequestLog(method: HttpMethod, url: String): String =
    "[${method.name.uppercase()}] ${redactUrlForLog(url)}"

internal fun redactUrlForLog(url: String): String {
    val queryStart = url.indexOf('?')
    if (queryStart < 0) return url
    val base = url.substring(0, queryStart)
    val rest = url.substring(queryStart)
    val redacted = SENSITIVE_QUERY_PARAM.replace(rest) { match ->
        "${match.groupValues[1]}${match.groupValues[2]}=<redacted>"
    }
    return base + redacted
}
