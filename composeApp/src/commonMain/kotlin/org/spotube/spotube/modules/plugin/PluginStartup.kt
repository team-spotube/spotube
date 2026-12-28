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

package org.spotube.spotube.modules.plugin

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.spotube.spotube.core.zipline.PluginService
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.seconds

private val START_TIMEOUT = 30.seconds
private val RETRY_DELAYS = listOf(2.seconds, 10.seconds, 30.seconds)

/**
 * Starts a plugin service, trying a fresh one after a failed or hung start; without this the plugin
 * stayed dead until the user selected another one. Null when every attempt failed.
 */
internal suspend fun startWithRetry(
    create: () -> PluginService,
    onFailure: (attempt: Int, error: Exception) -> Unit,
): PluginService? {
    for (attempt in 0..RETRY_DELAYS.size) {
        val service = create()
        try {
            checkNotNull(withTimeoutOrNull(START_TIMEOUT) { service.start() }) { "Plugin start timed out" }
            return service
        } catch (e: CancellationException) {
            withContext(NonCancellable) { runCatching { service.stop() } }
            throw e
        } catch (e: Exception) {
            withContext(NonCancellable) { runCatching { service.stop() } }
            onFailure(attempt + 1, e)
        }
        RETRY_DELAYS.getOrNull(attempt)?.let { delay(it) }
    }
    return null
}
