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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composeunstyled.Text
import io.github.vinceglb.filekit.dialogs.FileKitDialogSettings
import io.github.vinceglb.filekit.dialogs.compose.rememberFileSaverLauncher
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.composables.MillenniumButton
import org.spotube.millennium.composables.MillenniumButtonStyle
import org.spotube.millennium.composables.MillenniumTextField
import org.spotube.millennium.theme.MillenniumTheme
import org.spotube.millennium.theme.millenniumSurface
import org.spotube.spotube.core.ui.component.AdaptiveDialogBottomSheet
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.core.ui.theming.appPanelBrush
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.common_back
import spotube.composeapp.generated.resources.issue_report_browser_failed
import spotube.composeapp.generated.resources.issue_report_browser_opened
import spotube.composeapp.generated.resources.issue_report_copy_link
import spotube.composeapp.generated.resources.issue_report_create_anyway
import spotube.composeapp.generated.resources.issue_report_existing_closed
import spotube.composeapp.generated.resources.issue_report_existing_message
import spotube.composeapp.generated.resources.issue_report_existing_open
import spotube.composeapp.generated.resources.issue_report_existing_open_action
import spotube.composeapp.generated.resources.issue_report_expected_label
import spotube.composeapp.generated.resources.issue_report_expected_placeholder
import spotube.composeapp.generated.resources.issue_report_field_additional
import spotube.composeapp.generated.resources.issue_report_field_install_source
import spotube.composeapp.generated.resources.issue_report_field_logs
import spotube.composeapp.generated.resources.issue_report_field_os
import spotube.composeapp.generated.resources.issue_report_field_version
import spotube.composeapp.generated.resources.issue_report_file_failed
import spotube.composeapp.generated.resources.issue_report_file_message
import spotube.composeapp.generated.resources.issue_report_file_saved
import spotube.composeapp.generated.resources.issue_report_file_title
import spotube.composeapp.generated.resources.issue_report_github_message
import spotube.composeapp.generated.resources.issue_report_github_title
import spotube.composeapp.generated.resources.issue_report_intro
import spotube.composeapp.generated.resources.issue_report_intro_crash
import spotube.composeapp.generated.resources.issue_report_open_github
import spotube.composeapp.generated.resources.issue_report_preview_message
import spotube.composeapp.generated.resources.issue_report_preview_shortened
import spotube.composeapp.generated.resources.issue_report_preview_title
import spotube.composeapp.generated.resources.issue_report_review
import spotube.composeapp.generated.resources.issue_report_save_file
import spotube.composeapp.generated.resources.issue_report_share_file
import spotube.composeapp.generated.resources.issue_report_steps_label
import spotube.composeapp.generated.resources.issue_report_steps_placeholder
import spotube.composeapp.generated.resources.issue_report_title
import spotube.composeapp.generated.resources.issue_report_title_label
import spotube.composeapp.generated.resources.issue_report_title_placeholder
import spotube.composeapp.generated.resources.issue_report_what_label
import spotube.composeapp.generated.resources.issue_report_what_missing
import spotube.composeapp.generated.resources.issue_report_what_placeholder

@Composable
internal fun IssueReportSheet(viewModel: IssueReportViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    if (!state.visible) return

    val fileSaver = rememberFileSaverLauncher(
        dialogSettings = FileKitDialogSettings.createDefault(),
        onResult = viewModel::onSaveLocationPicked)
    LaunchedEffect(viewModel) {
        viewModel.saveRequests.collect { fileSaver.launch(suggestedName = it, defaultExtension = "zip") }
    }

    val clipboard = LocalClipboardManager.current
    LaunchedEffect(viewModel, clipboard) {
        viewModel.copyRequests.collect { clipboard.setText(AnnotatedString(it)) }
    }

    val title = stringResource(Res.string.issue_report_title)
    AdaptiveDialogBottomSheet(
        onDismiss = viewModel::close,
        dialogTitle = title,
        title = { Text(title, style = AppTheme.typography.headlineSmall) },
        actions = { Actions(state, viewModel) }) {
        when (state.step) {
            ReportStep.Describe -> DescribeStep(state)
            ReportStep.Review -> ReviewStep(state, viewModel)
        }
    }
}

@Composable
private fun Actions(state: IssueReportUiState, viewModel: IssueReportViewModel) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
        when (state.step) {
            ReportStep.Describe -> MillenniumButton(onClick = viewModel::review, loading = state.loading) {
                Text(stringResource(Res.string.issue_report_review))
            }
            ReportStep.Review -> {
                MillenniumButton(onClick = viewModel::edit, style = MillenniumButtonStyle.Secondary) {
                    Text(stringResource(Res.string.common_back))
                }
                MillenniumButton(onClick = viewModel::openOnGitHub, loading = state.opening) {
                    Text(stringResource(
                        if (state.existingIssue == null) Res.string.issue_report_open_github
                        else Res.string.issue_report_create_anyway))
                }
            }
        }
    }
}

@Composable
private fun DescribeStep(state: IssueReportUiState) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SecondaryText(stringResource(if (state.isCrash) Res.string.issue_report_intro_crash else Res.string.issue_report_intro))
        TextArea(
            state = state.fields.whatHappened,
            label = stringResource(Res.string.issue_report_what_label),
            placeholder = stringResource(Res.string.issue_report_what_placeholder),
            error = if (state.descriptionMissing) stringResource(Res.string.issue_report_what_missing) else null)
        TextArea(
            state = state.fields.expected,
            label = stringResource(Res.string.issue_report_expected_label),
            placeholder = stringResource(Res.string.issue_report_expected_placeholder))
        TextArea(
            state = state.fields.steps,
            label = stringResource(Res.string.issue_report_steps_label),
            placeholder = stringResource(Res.string.issue_report_steps_placeholder))
        MillenniumTextField(
            state = state.fields.title,
            label = stringResource(Res.string.issue_report_title_label),
            modifier = Modifier.fillMaxWidth(),
            placeholder = stringResource(Res.string.issue_report_title_placeholder))
    }
}

@Composable
private fun ReviewStep(state: IssueReportUiState, viewModel: IssueReportViewModel) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        // Answers to the buttons below, which stay in place while this scrolls
        state.existingIssue?.let { issue ->
            ScrolledIntoView(issue) { ExistingIssueCard(issue, viewModel::openExistingIssue) }
        }

        Section(stringResource(Res.string.issue_report_file_title), stringResource(Res.string.issue_report_file_message)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MillenniumButton(
                    onClick = viewModel::saveFile,
                    loading = state.exporting,
                    style = MillenniumButtonStyle.Secondary) {
                    Text(stringResource(Res.string.issue_report_save_file))
                }
                if (state.canShare) MillenniumButton(
                    onClick = viewModel::shareFile,
                    enabled = !state.exporting,
                    style = MillenniumButtonStyle.Quiet) {
                    Text(stringResource(Res.string.issue_report_share_file))
                }
            }
        }
        Section(stringResource(Res.string.issue_report_github_title), stringResource(Res.string.issue_report_github_message)) {}
        state.notice?.let { notice -> ScrolledIntoView(notice) { Notice(notice, viewModel::copyLink) } }

        state.preview?.let { preview ->
            Section(stringResource(Res.string.issue_report_preview_title), stringResource(Res.string.issue_report_preview_message)) {
                if (preview.shortened) SecondaryText(stringResource(Res.string.issue_report_preview_shortened))
                PreviewField(stringResource(Res.string.issue_report_title_label), preview.title)
                preview.fields.forEach { (field, text) -> PreviewField(stringResource(field.label), text) }
            }
        }
    }
}

private val IssueField.label: StringResource
    get() = when (this) {
        IssueField.CurrentBehavior -> Res.string.issue_report_what_label
        IssueField.ExpectedBehavior -> Res.string.issue_report_expected_label
        IssueField.Steps -> Res.string.issue_report_steps_label
        IssueField.Logs -> Res.string.issue_report_field_logs
        IssueField.OperatingSystem -> Res.string.issue_report_field_os
        IssueField.Version -> Res.string.issue_report_field_version
        IssueField.InstallSource -> Res.string.issue_report_field_install_source
        IssueField.AdditionalInfo -> Res.string.issue_report_field_additional
    }

@Composable
private fun ExistingIssueCard(issue: ExistingIssue, onOpen: () -> Unit) {
    Panel {
        Text(
            stringResource(
                if (issue.isOpen) Res.string.issue_report_existing_open else Res.string.issue_report_existing_closed,
                issue.number),
            style = AppTheme.typography.titleSmall)
        Text(issue.title, style = AppTheme.typography.bodyMedium)
        SecondaryText(stringResource(Res.string.issue_report_existing_message))
        MillenniumButton(onClick = onOpen) { Text(stringResource(Res.string.issue_report_existing_open_action)) }
    }
}

/** Scrolls to [content] when it appears for a new [key]. */
@Composable
internal fun ScrolledIntoView(key: Any, content: @Composable () -> Unit) {
    val requester = remember { BringIntoViewRequester() }
    Box(Modifier.fillMaxWidth().bringIntoViewRequester(requester)) { content() }
    LaunchedEffect(key) {
        // It has no position before its first layout
        withFrameNanos {}
        requester.bringIntoView()
    }
}

@Composable
private fun Notice(notice: ReportNotice, onCopyLink: () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    val failed = notice == ReportNotice.FileFailed || notice == ReportNotice.BrowserFailed
    Text(
        stringResource(
            when (notice) {
                ReportNotice.FileSaved -> Res.string.issue_report_file_saved
                ReportNotice.FileFailed -> Res.string.issue_report_file_failed
                ReportNotice.BrowserOpened -> Res.string.issue_report_browser_opened
                ReportNotice.BrowserFailed -> Res.string.issue_report_browser_failed
            }),
        style = AppTheme.typography.bodyMedium,
        color = if (failed) AppTheme.colors.error else AppTheme.colors.primary)
    if (notice == ReportNotice.BrowserFailed) {
        MillenniumButton(onClick = onCopyLink, style = MillenniumButtonStyle.Secondary) {
            Text(stringResource(Res.string.issue_report_copy_link))
        }
    }
}

@Composable
private fun Section(title: String, message: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = AppTheme.typography.titleSmall)
        SecondaryText(message)
        content()
    }
}

@Composable
private fun PreviewField(label: String, text: String) {
    Text(label, style = AppTheme.typography.labelMedium, color = AppTheme.colors.onSurfaceVariant)
    MonospacePanel(text)
}

@Composable
private fun SecondaryText(text: String) {
    Text(text, style = AppTheme.typography.bodyMedium, color = AppTheme.colors.onSurfaceVariant)
}

@Composable
private fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().millenniumSurface(
            background = appPanelBrush(),
            shape = AppTheme.shapes.medium,
            borderColor = MillenniumTheme.colors.border,
            borderWidth = 1.dp).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content)
}

/** Long text scrolls inside the panel, as the sheet itself scrolls too. */
@Composable
internal fun MonospacePanel(text: String) {
    Panel {
        Box(Modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
            SelectionContainer {
                Text(text, style = AppTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
            }
        }
    }
}

/** MillenniumTextField only has a single line. */
@Composable
private fun TextArea(state: TextFieldState, label: String, placeholder: String, error: String? = null) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = AppTheme.typography.bodyMedium)
        BasicTextField(
            state = state,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
            lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 3, maxHeightInLines = 8),
            textStyle = AppTheme.typography.bodyMedium.copy(color = AppTheme.colors.onSurface),
            cursorBrush = SolidColor(AppTheme.colors.primary),
            decorator = { field ->
                Panel {
                    Box(Modifier.fillMaxWidth()) {
                        if (state.text.isEmpty()) SecondaryText(placeholder)
                        field()
                    }
                }
            })
        if (error != null) Text(error, style = AppTheme.typography.bodySmall, color = AppTheme.colors.error)
    }
}
