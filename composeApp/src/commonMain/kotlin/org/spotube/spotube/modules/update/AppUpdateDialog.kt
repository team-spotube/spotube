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

package org.spotube.spotube.modules.update

import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import com.composeunstyled.Text
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.composables.LocalMillenniumDialog
import org.spotube.millennium.composables.MillenniumButton
import org.spotube.millennium.composables.MillenniumButtonStyle
import org.spotube.spotube.core.ui.component.AppMarkdown
import org.spotube.spotube.core.ui.component.UnfoldAlertDialog
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.app_update_dialog_downloading
import spotube.composeapp.generated.resources.app_update_dialog_failed
import spotube.composeapp.generated.resources.app_update_dialog_needs_permission
import spotube.composeapp.generated.resources.app_update_dialog_no_notes
import spotube.composeapp.generated.resources.app_update_dialog_title
import spotube.composeapp.generated.resources.app_update_action_later
import spotube.composeapp.generated.resources.update_action_update

/**
 * Prompts the user that a newer Spotube version is available. [onUpdate] downloads and installs it (or opens the
 * download page on platforms that can't install); [installState] tells how that is going. "Later" only closes it:
 * the update is offered again on the next start and whenever the app returns to the foreground.
 */
@Composable
fun AppUpdateDialog(
    update: AvailableAppUpdate,
    installState: AppUpdateInstallState,
    onDismiss: () -> Unit,
    onUpdate: () -> Unit) {
    UnfoldAlertDialog(
        visible = true,
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.app_update_dialog_title, update.tag)) },
        content = {
            if (update.releaseNotesMarkdown.isNotBlank()) {
                SelectionContainer {
                    AppMarkdown(content = update.releaseNotesMarkdown)
                }
            } else {
                Text(stringResource(Res.string.app_update_dialog_no_notes))
            }
            when (installState) {
                AppUpdateInstallState.Idle -> Unit
                is AppUpdateInstallState.Downloading ->
                    Text(stringResource(Res.string.app_update_dialog_downloading, installState.percent))
                AppUpdateInstallState.NeedsInstallPermission ->
                    Text(stringResource(Res.string.app_update_dialog_needs_permission))
                AppUpdateInstallState.Failed ->
                    Text(stringResource(Res.string.app_update_dialog_failed))
            }
        }) {
        // Closing through the dialog's own scope plays the fold-away before onDismiss runs.
        val close = LocalMillenniumDialog.current?.dismiss ?: onDismiss
        MillenniumButton(
            onClick = close,
            style = MillenniumButtonStyle.Secondary) {
            Text(stringResource(Res.string.app_update_action_later))
        }
        MillenniumButton(
            onClick = onUpdate,
            enabled = installState !is AppUpdateInstallState.Downloading) {
            Text(stringResource(Res.string.update_action_update))
        }
    }
}
