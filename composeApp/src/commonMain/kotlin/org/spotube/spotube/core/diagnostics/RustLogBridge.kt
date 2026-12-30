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

package org.spotube.spotube.core.diagnostics

import co.touchlab.kermit.Severity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import uniffi.compose_app.RustLogLevel
import uniffi.compose_app.startRustLogs
import uniffi.compose_app.waitForRustLogs
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * Copies log records and panics of the Rust library into the diagnostics log. Not through Kermit: Rust already prints
 * them to stderr.
 */
@OptIn(ExperimentalAtomicApi::class)
object RustLogBridge {
    private val started = AtomicBoolean(false)

    /**
     * Call it once, right after [Diagnostics.install]. It returns at once: loading the library happens in the
     * background, then one thread sleeps in Rust until there is something to log. On iOS, [polling]
     * uses cancellable coroutine delays to avoid a Rust clock panic in the native timed wait.
     */
    fun start(
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        polling: Boolean = false,
    ) {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            try {
                startRustLogs()
                while (isActive) {
                    waitForRustLogs(if (polling) 0u else WAIT_MS).forEach { log ->
                        Diagnostics.quietly { it.record(log.level.toSeverity(), "Rust/${log.target}", log.message) }
                    }
                    if (polling) delay(POLL_MS)
                }
            } catch (e: Throwable) {
                // A library that can't be loaded is reported by whoever needs it to work
                Diagnostics.quietly { it.record(Severity.Warn, "Rust", "Native logs are unavailable", e) }
            }
        }
    }

    private fun RustLogLevel.toSeverity() =
        when (this) {
            RustLogLevel.ERROR -> Severity.Error
            RustLogLevel.WARN -> Severity.Warn
            RustLogLevel.INFO -> Severity.Info
            RustLogLevel.DEBUG -> Severity.Debug
        }

    private const val WAIT_MS = 300_000u
    private const val POLL_MS = 250L
}
