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

import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import kotlinx.coroutines.CancellationException
import org.spotube.spotube.core.diagnostics.Breadcrumbs
import org.spotube.spotube.core.diagnostics.BurstLimiter
import kotlin.time.Duration.Companion.minutes

private val limiter = BurstLimiter(max = 20, window = 1.minutes)

/** Notes failed requests for problem reports: the host and what went wrong, never the path, query or headers. */
internal val NetworkBreadcrumbs = createClientPlugin("NetworkBreadcrumbs") {
    on(Send) { request ->
        val host = request.url.host
        val call = try {
            proceed(request)
        } catch (e: Throwable) {
            // A timeout cancels the request with the timeout as its cause; anything else cancelled is no failure
            val failure = generateSequence(e) { it.cause }.take(8).firstOrNull { it !is CancellationException }
            if (failure != null) noteFailure(host, "error" to failure::class.simpleName)
            throw e
        }
        if (call.response.status.value >= 400) noteFailure(host, "status" to call.response.status.value)
        call
    }
}

private fun noteFailure(host: String, reason: Pair<String, Any?>) {
    // The app's own stream proxy passes on failures that were noted already
    if (host == "127.0.0.1" || host == "localhost") return
    val skipped = limiter.admit() ?: return
    if (skipped > 0) {
        Breadcrumbs.network("Request failed", "host" to host, reason, "skipped" to skipped)
    } else {
        Breadcrumbs.network("Request failed", "host" to host, reason)
    }
}
