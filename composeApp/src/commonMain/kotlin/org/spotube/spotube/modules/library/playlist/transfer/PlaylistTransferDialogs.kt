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

package org.spotube.spotube.modules.library.playlist.transfer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.composeunstyled.Text
import compose.icons.FeatherIcons
import compose.icons.feathericons.Download
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.composables.MillenniumButton
import org.spotube.millennium.composables.MillenniumButtonStyle
import org.spotube.millennium.composables.MillenniumCheckbox
import org.spotube.millennium.composables.MillenniumListTile
import org.spotube.millennium.composables.MillenniumSegmentedButton
import org.spotube.millennium.composables.MillenniumSegmentedButtonDefaults
import org.spotube.millennium.composables.MillenniumSegmentedButtonRow
import org.spotube.millennium.composables.MillenniumSpokeSpinner
import org.spotube.millennium.composables.MillenniumTextField
import org.spotube.spotube.core.ui.component.AdaptiveDialogBottomSheet
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.modules.library.playlist.LibraryPlaylistEntry
import org.spotube.spotube.modules.library.playlist.PlaylistFormSource
import spotube.composeapp.generated.resources.*

@Composable
fun PlaylistExportDialog(
    visible: Boolean,
    playlistTitle: String,
    formats: List<PlaylistTransferFormat> = PlaylistTransferFormat.entries,
    isExporting: Boolean = false,
    onDismiss: () -> Unit,
    onFormatSelected: (PlaylistTransferFormat) -> Unit
) {
    if (!visible) return
    val dialogTitle = stringResource(Res.string.playlist_transfer_export_title)
    AdaptiveDialogBottomSheet(
        onDismiss = { if (!isExporting) onDismiss() },
        title = { Text(dialogTitle, style = AppTheme.typography.titleMedium) },
        dialogTitle = dialogTitle
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(Res.string.playlist_transfer_export_description, playlistTitle),
                style = AppTheme.typography.bodyMedium,
                color = AppTheme.colors.onSurfaceVariant
            )
            formats.forEach { format ->
                MillenniumListTile(
                    enabled = !isExporting,
                    onClick = { onFormatSelected(format) },
                    leading = {
                        AppIcon(
                            imageVector = FeatherIcons.Download,
                            contentDescription = null,
                            tint = AppTheme.colors.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    },
                    title = { Text(stringResource(format.labelRes)) },
                    subtitle = {
                        Text(
                            stringResource(format.descriptionRes),
                            style = AppTheme.typography.bodySmall,
                            color = AppTheme.colors.onSurfaceVariant
                        )
                    }
                )
            }
            if (isExporting) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MillenniumSpokeSpinner(size = 20.dp)
                }
            }
        }
    }
}

data class PlaylistImportDialogState(
    val format: PlaylistTransferFormat,
    val playlist: TransferPlaylist,
    val sourceDir: String? = null,
    val editedName: String = playlist.title,
    val destination: PlaylistFormSource = PlaylistFormSource.Local,
    val isImporting: Boolean = false
)

@Composable
fun PlaylistImportDialog(
    state: PlaylistImportDialogState?,
    onlineAvailable: Boolean,
    onNameChange: (String) -> Unit,
    onDestinationChange: (PlaylistFormSource) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    if (state == null) return
    val dialogTitle = stringResource(Res.string.playlist_transfer_import_title)
    val nameFieldState = rememberTextFieldState(state.editedName)
    LaunchedEffect(nameFieldState) {
        snapshotFlow { nameFieldState.text.toString() }.collect { onNameChange(it) }
    }

    AdaptiveDialogBottomSheet(
        onDismiss = { if (!state.isImporting) onDismiss() },
        title = { Text(dialogTitle, style = AppTheme.typography.titleMedium) },
        dialogTitle = dialogTitle,
        actions = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MillenniumButton(
                    onClick = onDismiss,
                    enabled = !state.isImporting,
                    style = MillenniumButtonStyle.Secondary
                ) {
                    Text(stringResource(Res.string.common_cancel))
                }
                MillenniumButton(
                    onClick = onConfirm,
                    enabled = !state.isImporting && state.editedName.isNotBlank() && state.playlist.tracks.isNotEmpty(),
                    loading = state.isImporting,
                    style = MillenniumButtonStyle.Primary
                ) {
                    Text(
                        stringResource(
                            if (state.isImporting) Res.string.playlist_transfer_import_importing
                            else Res.string.playlist_transfer_import_confirm
                        )
                    )
                }
            }
        }
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(
                    Res.string.playlist_transfer_import_summary,
                    state.playlist.tracks.size,
                    state.format.extension.uppercase()
                ),
                style = AppTheme.typography.bodyMedium,
                color = AppTheme.colors.onSurfaceVariant
            )

            MillenniumTextField(
                state = nameFieldState,
                label = stringResource(Res.string.library_playlist_form_name_label),
                placeholder = stringResource(Res.string.library_playlist_form_name_placeholder),
                enabled = !state.isImporting,
                modifier = Modifier.fillMaxWidth()
            )

            if (onlineAvailable) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(Res.string.library_playlist_form_source_label),
                        style = AppTheme.typography.labelLarge
                    )
                    MillenniumSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        PlaylistFormSource.entries.forEachIndexed { index, option ->
                            MillenniumSegmentedButton(
                                selected = state.destination == option,
                                onClick = { onDestinationChange(option) },
                                enabled = !state.isImporting,
                                shape = MillenniumSegmentedButtonDefaults.itemShape(
                                    index,
                                    PlaylistFormSource.entries.size
                                )
                            ) {
                                Text(
                                    stringResource(
                                        when (option) {
                                            PlaylistFormSource.Online -> Res.string.library_playlist_form_source_online
                                            PlaylistFormSource.Local -> Res.string.library_playlist_form_source_local
                                        }
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

data class PlaylistBulkExportDialogState(
    val entries: List<LibraryPlaylistEntry>,
    val selectedIds: Set<String> = entries.map { it.id }.toSet(),
    val format: PlaylistTransferFormat = PlaylistTransferFormat.JSPF,
    val isExporting: Boolean = false,
    val progressCompleted: Int = 0,
    val progressTotal: Int = 0
)

@Composable
fun PlaylistBulkExportDialog(
    state: PlaylistBulkExportDialogState?,
    onTogglePlaylist: (String) -> Unit,
    onToggleAll: () -> Unit,
    onFormatChange: (PlaylistTransferFormat) -> Unit,
    onDismiss: () -> Unit,
    onConfirmChooseFolder: () -> Unit
) {
    if (state == null) return
    val dialogTitle = stringResource(Res.string.playlist_transfer_bulk_export_title)
    val allSelected = state.entries.isNotEmpty() && state.selectedIds.size == state.entries.size

    AdaptiveDialogBottomSheet(
        onDismiss = { if (!state.isExporting) onDismiss() },
        title = { Text(dialogTitle, style = AppTheme.typography.titleMedium) },
        dialogTitle = dialogTitle,
        actions = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MillenniumButton(
                    onClick = onDismiss,
                    enabled = !state.isExporting,
                    style = MillenniumButtonStyle.Secondary
                ) {
                    Text(stringResource(Res.string.common_cancel))
                }
                MillenniumButton(
                    onClick = onConfirmChooseFolder,
                    enabled = !state.isExporting && state.selectedIds.isNotEmpty(),
                    loading = state.isExporting,
                    style = MillenniumButtonStyle.Primary
                ) {
                    Text(
                        if (state.isExporting) {
                            stringResource(
                                Res.string.playlist_transfer_bulk_export_exporting,
                                state.progressCompleted,
                                state.progressTotal.coerceAtLeast(1)
                            )
                        } else {
                            stringResource(
                                Res.string.playlist_transfer_bulk_export_choose_folder,
                                state.selectedIds.size
                            )
                        }
                    )
                }
            }
        }
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(Res.string.playlist_transfer_bulk_export_format_label),
                    style = AppTheme.typography.labelLarge
                )
                MillenniumSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    PlaylistTransferFormat.entries.forEachIndexed { index, fmt ->
                        MillenniumSegmentedButton(
                            selected = state.format == fmt,
                            onClick = { onFormatChange(fmt) },
                            enabled = !state.isExporting,
                            shape = MillenniumSegmentedButtonDefaults.itemShape(
                                index,
                                PlaylistTransferFormat.entries.size
                            )
                        ) {
                            Text(fmt.extension.uppercase())
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                MillenniumButton(
                    onClick = onToggleAll,
                    enabled = !state.isExporting && state.entries.isNotEmpty(),
                    style = MillenniumButtonStyle.Secondary
                ) {
                    Text(
                        stringResource(
                            if (allSelected) Res.string.playlist_transfer_bulk_export_deselect_all
                            else Res.string.playlist_transfer_bulk_export_select_all
                        )
                    )
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                items(state.entries, key = { it.id }) { entry ->
                    val checked = entry.id in state.selectedIds
                    MillenniumListTile(
                        enabled = !state.isExporting,
                        onClick = { onTogglePlaylist(entry.id) },
                        leading = {
                            MillenniumCheckbox(
                                checked = checked,
                                onCheckedChange = { onTogglePlaylist(entry.id) },
                                enabled = !state.isExporting,
                                label = ""
                            )
                        },
                        title = {
                            Text(entry.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        },
                        subtitle = {
                            Text(
                                stringResource(
                                    when (entry) {
                                        is LibraryPlaylistEntry.Local -> Res.string.library_playlist_form_source_local
                                        is LibraryPlaylistEntry.Online -> Res.string.library_playlist_form_source_online
                                    }
                                ),
                                style = AppTheme.typography.bodySmall,
                                color = AppTheme.colors.onSurfaceVariant
                            )
                        }
                    )
                }
            }
        }
    }
}

data class PlaylistBulkImportDialogState(
    val items: List<ParsedImportItem>,
    val destination: PlaylistFormSource = PlaylistFormSource.Local,
    val isImporting: Boolean = false,
    val progressCompleted: Int = 0,
    val progressTotal: Int = items.size
)

@Composable
fun PlaylistBulkImportDialog(
    state: PlaylistBulkImportDialogState?,
    onlineAvailable: Boolean,
    onDestinationChange: (PlaylistFormSource) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    if (state == null) return
    val dialogTitle = stringResource(Res.string.playlist_transfer_bulk_import_title)
    val totalTracks = state.items.sumOf { it.playlist.tracks.size }

    AdaptiveDialogBottomSheet(
        onDismiss = { if (!state.isImporting) onDismiss() },
        title = { Text(dialogTitle, style = AppTheme.typography.titleMedium) },
        dialogTitle = dialogTitle,
        actions = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MillenniumButton(
                    onClick = onDismiss,
                    enabled = !state.isImporting,
                    style = MillenniumButtonStyle.Secondary
                ) {
                    Text(stringResource(Res.string.common_cancel))
                }
                MillenniumButton(
                    onClick = onConfirm,
                    enabled = !state.isImporting && state.items.isNotEmpty(),
                    loading = state.isImporting,
                    style = MillenniumButtonStyle.Primary
                ) {
                    Text(
                        if (state.isImporting) {
                            stringResource(
                                Res.string.playlist_transfer_bulk_import_importing,
                                state.progressCompleted,
                                state.progressTotal.coerceAtLeast(1)
                            )
                        } else {
                            stringResource(Res.string.playlist_transfer_import_confirm)
                        }
                    )
                }
            }
        }
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(
                    Res.string.playlist_transfer_bulk_import_summary,
                    state.items.size,
                    totalTracks
                ),
                style = AppTheme.typography.bodyMedium,
                color = AppTheme.colors.onSurfaceVariant
            )

            if (onlineAvailable) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(Res.string.library_playlist_form_source_label),
                        style = AppTheme.typography.labelLarge
                    )
                    MillenniumSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        PlaylistFormSource.entries.forEachIndexed { index, option ->
                            MillenniumSegmentedButton(
                                selected = state.destination == option,
                                onClick = { onDestinationChange(option) },
                                enabled = !state.isImporting,
                                shape = MillenniumSegmentedButtonDefaults.itemShape(
                                    index,
                                    PlaylistFormSource.entries.size
                                )
                            ) {
                                Text(
                                    stringResource(
                                        when (option) {
                                            PlaylistFormSource.Online -> Res.string.library_playlist_form_source_online
                                            PlaylistFormSource.Local -> Res.string.library_playlist_form_source_local
                                        }
                                    )
                                )
                            }
                        }
                    }
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                items(state.items) { item ->
                    MillenniumListTile(
                        title = {
                            Text(item.playlist.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        },
                        subtitle = {
                            Text(
                                stringResource(
                                    Res.string.playlist_transfer_import_summary,
                                    item.playlist.tracks.size,
                                    item.format.extension.uppercase()
                                ),
                                style = AppTheme.typography.bodySmall,
                                color = AppTheme.colors.onSurfaceVariant
                            )
                        }
                    )
                }
            }
        }
    }
}
