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

package org.spotube.spotube.core.zipline

import app.cash.zipline.Call
import app.cash.zipline.EventListener
import app.cash.zipline.Zipline
import co.touchlab.kermit.Severity
import org.spotube.spotube.core.diagnostics.BurstLimiter
import org.spotube.spotube.core.diagnostics.Diagnostics
import kotlin.time.Duration.Companion.seconds

/**
 * Copies what a plugin prints to its JS `console` into the diagnostics log. Zipline has no hook for it, but every
 * console call arrives as a call of its internal host service, which an [EventListener] sees. Zipline prints them too,
 * so they don't go through Kermit.
 *
 * Plugins are untrusted: messages are cut short and limited, with room kept for warnings and errors.
 */
internal class PluginConsole(
    pluginName: String,
    private val record: (Severity, tag: String, message: String, Throwable?) -> Unit = { severity, tag, message, throwable ->
        Diagnostics.quietly { it.record(severity, tag, message, throwable) }
    },
) : EventListener() {
    private val tag = "Plugin/" + pluginName.filterNot { it.isISOControl() }.take(MAX_NAME_LENGTH)
    private val chatter = BurstLimiter(max = 40, window = 10.seconds)
    private val problems = BurstLimiter(max = 20, window = 10.seconds)

    override fun callStart(zipline: Zipline, call: Call): Any? {
        // Runs inside every call between the app and the plugin, so it must be cheap and never throw
        if (call.serviceName == HOST_SERVICE && call.function.signature.startsWith("fun log(")) {
            try {
                val (level, message, throwable) = call.args
                onMessage(level as String, message as String, throwable as Throwable?)
            } catch (_: Throwable) {
                // Zipline changed its internals; its own output still works
            }
        }
        return null
    }

    fun onMessage(level: String, message: String, throwable: Throwable? = null) {
        // The plugin API's Logger prints every level with console.log, as "WARN [tag] message"
        val prefix = PREFIXES.entries.firstOrNull { message.startsWith(it.key) }
        val severity = prefix?.value ?: when (level) {
            "error" -> Severity.Error
            "warn" -> Severity.Warn
            "info" -> Severity.Info
            else -> Severity.Debug
        }
        val dropped = (if (severity >= Severity.Warn) problems else chatter).admit() ?: return
        val text = message.removePrefix(prefix?.key?.dropLast(1).orEmpty())
        val clipped = if (text.length > MAX_MESSAGE_LENGTH) text.take(MAX_MESSAGE_LENGTH) + "..." else text
        record(severity, tag, if (dropped > 0) "$clipped ($dropped earlier messages were skipped)" else clipped, throwable)
    }

    private companion object {
        const val HOST_SERVICE = "zipline/host"
        const val MAX_NAME_LENGTH = 40
        const val MAX_MESSAGE_LENGTH = 2_000
        val PREFIXES = mapOf(
            "DEBUG [" to Severity.Debug,
            "INFO [" to Severity.Info,
            "WARN [" to Severity.Warn,
            "ERROR [" to Severity.Error)
    }
}
