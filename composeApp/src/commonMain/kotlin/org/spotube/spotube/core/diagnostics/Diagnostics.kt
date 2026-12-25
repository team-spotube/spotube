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

import co.touchlab.kermit.LogWriter
import co.touchlab.kermit.Logger
import co.touchlab.kermit.Severity
import okio.Path
import okio.Path.Companion.toPath
import org.spotube.spotube.core.paths.Paths
import org.spotube.spotube.getPlatform
import org.spotube.spotube.isDesktop
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * Local logs, breadcrumbs and crash reports. Nothing recorded here leaves the device on its own.
 *
 * [install] runs before Koin, so that startup problems are recorded too. Until then every call does nothing, and no call
 * here ever throws. The UI reads through [DiagnosticsRepository].
 */
@OptIn(ExperimentalAtomicApi::class)
object Diagnostics {
    private val installed = AtomicBoolean(false)

    @Volatile
    internal var recorder: DiagnosticsRecorder? = null
        private set

    /** Id of the running session, or null before [install]. */
    val currentSessionId: String? get() = recorder?.sessionId

    /**
     * Starts this launch's session and adds a Kermit log writer next to the existing ones. Only the first call has an
     * effect. Returns false if diagnostics could not start, which the app can ignore.
     *
     * Call it as early as [Paths] works, before the crash handlers and `initKoin()`.
     *
     * @param startsInForeground a session that ends in the foreground without a clean exit counts as closed unexpectedly.
     * Mobile processes also start for background work, so there [onForeground] has to say so.
     */
    fun install(
        directory: Path? = null,
        platform: PlatformSessionInfo? = null,
        startsInForeground: Boolean = getPlatform().isDesktop(),
    ): Boolean {
        if (!installed.compareAndSet(false, true)) return recorder != null
        return try {
            val session = platform ?: platformSessionInfo()
            val state = if (startsInForeground) DiagnosticsRecorder.STATE_FOREGROUND else DiagnosticsRecorder.STATE_BACKGROUND
            val created = DiagnosticsRecorder(
                directory = directory ?: defaultDirectory(),
                info = sessionHeader(session) + (SessionInfoKeys.STATE to state),
                redactor = LogRedactor(session.homeDirectories, session.userNames))
            recorder = created
            Logger.addLogWriter(DiagnosticsLogWriter(created))
            true
        } catch (_: Throwable) {
            false
        }
    }

    /** Adds or replaces header lines of the running session, such as the installed plugins. */
    fun updateInfo(info: Map<String, String>) = quietly { it.updateInfo(info) }

    /** The app became visible. */
    fun onForeground() = lifecycle(DiagnosticsRecorder.STATE_FOREGROUND)

    /** The app was hidden. Being killed from here on is normal on mobile. */
    fun onBackground() = lifecycle(DiagnosticsRecorder.STATE_BACKGROUND)

    private fun lifecycle(state: String) = quietly {
        it.updateInfo(mapOf(SessionInfoKeys.STATE to state))
        it.record(Severity.Info, "", state, breadcrumb = BreadcrumbType.Lifecycle)
    }

    /**
     * The user quit, or the system asked the app to stop. Writes on the calling thread, since the process is about to
     * end. A session with a fatal crash report still counts as crashed.
     */
    fun markCleanExit() = quietly {
        it.updateInfo(mapOf(SessionInfoKeys.EXIT to DiagnosticsRecorder.EXIT_CLEAN))
        it.flushBlocking()
    }

    /**
     * Writes a crash report and the rest of the log on the calling thread. Call it from the uncaught exception handler,
     * then hand over to the previous handler so the process still ends the usual way.
     *
     * @param fatal false when the app survives, e.g. an exception on a desktop background thread. Only fatal crashes are
     * offered to the user on the next launch.
     * @return null if nothing was written (not installed, already reported, or failed).
     */
    fun recordCrash(throwable: Throwable, threadName: String, fatal: Boolean = true): CrashReport? =
        try {
            recorder?.recordCrash(throwable, threadName, fatal)
        } catch (_: Throwable) {
            null
        }

    /**
     * The same for crashes that aren't Kotlin exceptions: native ones, NSExceptions and ANRs.
     *
     * @param sessionId the session it happened in, when the system only tells on the next launch.
     */
    fun recordCrash(
        kind: CrashKind,
        exceptionType: String,
        message: String,
        stackTrace: String,
        threadName: String = "",
        fatal: Boolean = true,
        sessionId: String? = null,
        timestampMs: Long? = null,
    ): CrashReport? = try {
        recorder?.let {
            if (timestampMs == null) {
                it.recordCrash(kind, exceptionType, message, stackTrace, threadName, fatal, sessionId ?: it.sessionId)
            } else {
                it.recordCrash(kind, exceptionType, message, stackTrace, threadName, fatal, sessionId ?: it.sessionId, timestampMs)
            }
        }
    } catch (_: Throwable) {
        null
    }

    /** Best effort, on the calling thread, for about half a second at most. */
    fun flushBlocking(): Boolean = recorder?.flushBlocking() ?: false

    internal inline fun quietly(block: (DiagnosticsRecorder) -> Unit) {
        try {
            recorder?.let(block)
        } catch (_: Throwable) {
            // Diagnostics must not break what it observes
        }
    }

    /** Kept out of backups: on Android by `res/xml/data_extraction_rules.xml` and `backup_rules.xml`, which name the folder. */
    internal fun defaultDirectory(): Path = "${Paths().getApplicationDataDirPath()}/diagnostics".toPath()
}

/** Feeds the app's Kermit log into the session file. Verbose lines are too chatty to keep. */
internal class DiagnosticsLogWriter(
    private val recorder: DiagnosticsRecorder,
    private val minSeverity: Severity = Severity.Debug,
) : LogWriter() {
    override fun isLoggable(tag: String, severity: Severity): Boolean = severity >= minSeverity

    override fun log(severity: Severity, message: String, tag: String, throwable: Throwable?) {
        try {
            recorder.record(severity, tag, message, throwable)
        } catch (_: Throwable) {
            // Logging must never fail the caller
        }
    }
}
