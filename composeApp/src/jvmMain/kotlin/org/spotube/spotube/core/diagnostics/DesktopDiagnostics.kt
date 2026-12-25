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
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger
import java.util.logging.SimpleFormatter

/** Crash and exit handling around [Diagnostics] on desktop. */
object DesktopDiagnostics {
    /** `java.util.logging` only keeps weak references to loggers, and the handler goes with them. */
    private val nucleusLogger: Logger = Logger.getLogger("dev.nucleusframework")

    @Volatile
    private var isUiRunning = false

    /** Call on the main thread, after [Diagnostics.install]. */
    fun installHandlers() {
        val mainThread = Thread.currentThread()
        // Other threads die alone. So does a coroutine on the main thread once the window is up: Nucleus reports what is fatal then.
        recordUncaughtExceptions { it === mainThread && !isUiRunning }
        runCatching { nucleusLogger.addHandler(NucleusLogHandler()) }
        // Every way to quit ends in System.exit: the window's close buttons, the tray, Cmd+Q, logging out and SIGTERM. A
        // force-kill or a native crash doesn't get here, and a crash report outweighs the mark this leaves.
        runCatching { Runtime.getRuntime().addShutdownHook(Thread(Diagnostics::markCleanExit, "spotube-diagnostics-exit")) }
    }

    fun onUiStarted() {
        isUiRunning = true
    }
}

/**
 * Nucleus catches exceptions from the UI thread itself: it logs them here, shows its error dialog and exits. They never
 * reach the uncaught exception handler.
 */
internal class NucleusLogHandler : Handler() {
    private val formatter = SimpleFormatter()

    init {
        level = Level.WARNING
    }

    override fun publish(record: LogRecord?) {
        if (record == null || !isLoggable(record)) return
        try {
            val message = formatter.formatMessage(record).orEmpty()
            val throwable = record.thrown
            if (throwable != null && record.level.intValue() >= Level.SEVERE.intValue() && record.loggerName == TAO_LOGGER) {
                Diagnostics.recordCrash(throwable, Thread.currentThread().name, fatal = FATAL.any { message.startsWith(it) })
            }
            val severity = if (record.level.intValue() >= Level.SEVERE.intValue()) Severity.Error else Severity.Warn
            Diagnostics.quietly { it.record(severity, "Nucleus", message, throwable) }
        } catch (_: Throwable) {
            // Logging must never fail the caller
        }
    }

    override fun flush() = Unit

    override fun close() = Unit

    private companion object {
        const val TAO_LOGGER = "dev.nucleusframework.window.tao.TaoApplication"

        /** The errors Nucleus closes the app for. It carries on after all others, or was already closing. */
        val FATAL = listOf("Unhandled exception on the Tao main thread — closing", "taoApplication failed")
    }
}
