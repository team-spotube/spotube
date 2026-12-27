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

package org.spotube.spotube.modules.shell

import org.spotube.millennium.composables.MillenniumSnackbarHostState
import org.spotube.millennium.composables.MillenniumSnackbarResult
import org.spotube.spotube.core.diagnostics.Breadcrumbs
import org.spotube.spotube.core.i18n.getString
import org.spotube.spotube.core.messages.AppMessage
import org.spotube.spotube.modules.diagnostics.report.IssueReportController
import org.spotube.spotube.modules.diagnostics.report.ReportTarget
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.crash_prompt_report

/** @property isError something failed that isn't the user's doing: it goes on the diagnostics timeline and can be reported. */
data class SnackbarMessage(
    val text: String,
    val isError: Boolean = false,
)

/** Shows [message] and, for an error, offers to report it. */
suspend fun MillenniumSnackbarHostState.show(
    message: SnackbarMessage,
    issueReports: IssueReportController,
) {
    if (!message.isError) {
        showSnackbar(message.text)
        return
    }
    Breadcrumbs.error(message.text)
    if (showSnackbar(message.text, actionLabel = getString(Res.string.crash_prompt_report)) == MillenniumSnackbarResult.ActionPerformed) {
        issueReports.open(ReportTarget.CurrentSession)
    }
}

/** Shows [message]; its own action (e.g. Undo) takes the place of the Report button. */
suspend fun MillenniumSnackbarHostState.show(
    message: AppMessage,
    issueReports: IssueReportController,
) {
    val onAction = message.onAction
    if (onAction == null) {
        show(SnackbarMessage(message.text, message.isError), issueReports)
        return
    }
    if (showSnackbar(message.text, actionLabel = message.actionLabel) == MillenniumSnackbarResult.ActionPerformed) onAction()
}
