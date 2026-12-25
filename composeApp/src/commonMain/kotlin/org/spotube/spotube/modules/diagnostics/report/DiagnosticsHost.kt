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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composeunstyled.Text
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel
import org.spotube.millennium.composables.MillenniumAlertDialog
import org.spotube.millennium.composables.MillenniumButton
import org.spotube.millennium.composables.MillenniumButtonStyle
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.crash_prompt_dismiss
import spotube.composeapp.generated.resources.crash_prompt_message
import spotube.composeapp.generated.resources.crash_prompt_not_responding_title
import spotube.composeapp.generated.resources.crash_prompt_report
import spotube.composeapp.generated.resources.crash_prompt_title
import spotube.composeapp.generated.resources.crash_prompt_view

/** The crash prompt at launch and the report sheet. Placed once, above everything else in the app. */
@Composable
fun DiagnosticsHost(promptViewModel: CrashPromptViewModel) {
    val state by promptViewModel.uiState.collectAsStateWithLifecycle()
    state.prompt?.let { prompt ->
        CrashPromptDialog(
            prompt = prompt,
            onView = promptViewModel::view,
            onReport = promptViewModel::report,
            onDismiss = promptViewModel::dismiss)
    }
    IssueReportSheet(koinViewModel())
}

@Composable
private fun CrashPromptDialog(
    prompt: CrashPrompt,
    onView: () -> Unit,
    onReport: () -> Unit,
    onDismiss: () -> Unit,
) {
    val title = stringResource(
        if (prompt.stoppedResponding) Res.string.crash_prompt_not_responding_title else Res.string.crash_prompt_title)
    MillenniumAlertDialog(
        visible = true,
        onDismissRequest = onDismiss,
        paneTitle = title,
        title = { Text(title) },
        description = { Text(stringResource(Res.string.crash_prompt_message)) },
        content = { MonospacePanel(prompt.title) }) {
        MillenniumButton(onClick = onDismiss, style = MillenniumButtonStyle.Quiet) {
            Text(stringResource(Res.string.crash_prompt_dismiss))
        }
        MillenniumButton(onClick = onView, style = MillenniumButtonStyle.Secondary) {
            Text(stringResource(Res.string.crash_prompt_view))
        }
        MillenniumButton(onClick = onReport) {
            Text(stringResource(Res.string.crash_prompt_report))
        }
    }
}
