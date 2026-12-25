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

/** What a [LogEntry] on the timeline is about when the app recorded it on purpose instead of logging it. */
enum class BreadcrumbType { Screen, Playback, Action, Network, Plugin, Lifecycle, Error }

/** One line of a session, already redacted. */
data class LogEntry(
    val timestampMs: Long,
    val severity: Severity,
    val tag: String,
    val message: String,
    /** Stack trace, if the entry had an exception. */
    val throwable: String? = null,
    /** Set for breadcrumbs, null for ordinary log lines. */
    val breadcrumb: BreadcrumbType? = null,
)

enum class SessionEnd {
    /** This session is the running one. */
    Running,
    /** The app was closed normally. */
    Clean,
    /** It stopped while in the background, which mobile systems do all the time. */
    Background,
    /** There is a report of a fatal crash. */
    Crashed,
    /** It stopped in the foreground without a crash report: a force-kill, a power loss or an unnoticed crash. */
    Unexpected,
}

/** One launch of the app. */
data class LogSession(
    val id: String,
    val startedAtMs: Long,
    val sizeBytes: Long,
    /** Header values in the order they were written; see [SessionInfoKeys]. */
    val info: Map<String, String>,
    val end: SessionEnd,
) {
    val isCurrent: Boolean get() = end == SessionEnd.Running
}

data class SessionLog(val session: LogSession, val entries: List<LogEntry>)
