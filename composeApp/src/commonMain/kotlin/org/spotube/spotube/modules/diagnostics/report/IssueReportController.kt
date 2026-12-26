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
package org.spotube.spotube.modules.diagnostics.report

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What a report is about, by the ids of [org.spotube.spotube.core.diagnostics.DiagnosticsRepository]. */
sealed interface ReportTarget {
    data class Crash(val reportId: String) : ReportTarget
    data class Session(val sessionId: String) : ReportTarget
    /** The running session, for problems that didn't crash the app. */
    data object CurrentSession : ReportTarget
}

/** Opens the report sheet from anywhere. [DiagnosticsHost] shows it above the whole app. */
class IssueReportController {
    private val _target = MutableStateFlow<ReportTarget?>(null)
    val target: StateFlow<ReportTarget?> = _target.asStateFlow()

    fun open(target: ReportTarget) {
        _target.value = target
    }

    fun close() {
        _target.value = null
    }
}
