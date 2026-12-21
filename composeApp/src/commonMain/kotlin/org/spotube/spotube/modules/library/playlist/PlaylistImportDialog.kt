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

package org.spotube.spotube.modules.library.playlist

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.composeunstyled.Text
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.composables.MillenniumButton
import org.spotube.millennium.composables.MillenniumButtonStyle
import org.spotube.millennium.composables.MillenniumCircularProgress
import org.spotube.millennium.composables.MillenniumTextField
import org.spotube.spotube.core.ui.component.AdaptiveDialogBottomSheet
import org.spotube.spotube.core.ui.theming.AppTheme
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.common_cancel
import spotube.composeapp.generated.resources.common_close
import spotube.composeapp.generated.resources.playlist_import_code_label
import spotube.composeapp.generated.resources.playlist_import_code_placeholder
import spotube.composeapp.generated.resources.playlist_import_create_button
import spotube.composeapp.generated.resources.playlist_import_description
import spotube.composeapp.generated.resources.playlist_import_extract_button
import spotube.composeapp.generated.resources.playlist_import_limit_note
import spotube.composeapp.generated.resources.playlist_import_preview_author
import spotube.composeapp.generated.resources.playlist_import_preview_tracks
import spotube.composeapp.generated.resources.playlist_import_resolving
import spotube.composeapp.generated.resources.playlist_import_result
import spotube.composeapp.generated.resources.playlist_import_title

/** Paste a link, review what it contains, then create an online playlist from it. */
@Composable
fun PlaylistImportDialog(
    visible: Boolean,
    state: PlaylistImportUiState,
    onDismiss: () -> Unit,
    onExtract: (String) -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier) {
    if (!visible) return

    val codeState: TextFieldState = rememberTextFieldState()
    // Each time the sheet opens, start from an empty box; a failed decode keeps the text for editing.
    LaunchedEffect(visible) {
        if (visible) codeState.setTextAndPlaceCursorAtEnd("")
    }

    AdaptiveDialogBottomSheet(
        onDismiss = onDismiss,
        modifier = modifier,
        dialogTitle = stringResource(Res.string.playlist_import_title),
        title = { Text(stringResource(Res.string.playlist_import_title), style = AppTheme.typography.headlineSmall) },
        actions = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                MillenniumButton(onClick = onDismiss, style = MillenniumButtonStyle.Secondary) {
                    Text(stringResource(
                        if (state is PlaylistImportUiState.Done) Res.string.common_close
                        else Res.string.common_cancel))
                }
                when (state) {
                    is PlaylistImportUiState.Input -> MillenniumButton(
                        onClick = { onExtract(codeState.text.toString()) }) {
                        Text(stringResource(Res.string.playlist_import_extract_button))
                    }

                    is PlaylistImportUiState.Preview -> MillenniumButton(onClick = onConfirm) {
                        Text(stringResource(Res.string.playlist_import_create_button))
                    }

                    else -> Unit
                }
            }
        }) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when (state) {
                is PlaylistImportUiState.Input -> {
                    Text(
                        stringResource(Res.string.playlist_import_description),
                        style = AppTheme.typography.bodySmall,
                        color = AppTheme.colors.onSurfaceVariant)
                    MillenniumTextField(
                        state = codeState,
                        label = stringResource(Res.string.playlist_import_code_label),
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = stringResource(Res.string.playlist_import_code_placeholder))
                    state.error?.let { error ->
                        Text(error, style = AppTheme.typography.bodySmall, color = AppTheme.colors.error)
                    }
                }

                is PlaylistImportUiState.Preview -> {
                    Text(state.playlist.name, style = AppTheme.typography.titleMedium)
                    state.playlist.author?.let { author ->
                        Text(
                            stringResource(Res.string.playlist_import_preview_author, author),
                            style = AppTheme.typography.bodySmall,
                            color = AppTheme.colors.onSurfaceVariant)
                    }
                    val trackCount = state.playlist.tracks.size
                    Text(
                        pluralStringResource(
                            Res.plurals.playlist_import_preview_tracks,
                            trackCount,
                            trackCount),
                        style = AppTheme.typography.bodyMedium)
                    if (trackCount > MAX_PLAYLIST_IMPORT_TRACKS) {
                        Text(
                            stringResource(
                                Res.string.playlist_import_limit_note,
                                MAX_PLAYLIST_IMPORT_TRACKS,
                                trackCount),
                            style = AppTheme.typography.bodySmall,
                            color = AppTheme.colors.onSurfaceVariant)
                    }
                    state.playlist.description?.let { description ->
                        Text(description, style = AppTheme.typography.bodySmall)
                    }
                    state.playlist.tracks.take(5).forEach { track ->
                        Text(
                            track.title,
                            style = AppTheme.typography.bodySmall,
                            color = AppTheme.colors.onSurfaceVariant)
                    }
                    state.error?.let { error ->
                        Text(error, style = AppTheme.typography.bodySmall, color = AppTheme.colors.error)
                    }
                }

                is PlaylistImportUiState.Importing -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    MillenniumCircularProgress(size = 20.dp)
                    Text(
                        stringResource(
                            Res.string.playlist_import_resolving,
                            state.current,
                            state.total),
                        style = AppTheme.typography.bodyMedium)
                }

                is PlaylistImportUiState.Done -> Text(
                    stringResource(Res.string.playlist_import_result, state.found, state.total),
                    style = AppTheme.typography.bodyMedium)
            }
        }
    }
}
