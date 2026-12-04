/* Copyright (C) 2026 Kingkor Roy Tirtho and Spotube Contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.spotube.spotube.modules.library.playlist

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composeunstyled.Text
import io.github.vinceglb.filekit.dialogs.compose.rememberDirectoryPickerLauncher
import io.github.vinceglb.filekit.dialogs.compose.rememberFilePickerLauncher
import io.github.vinceglb.filekit.dialogs.FileKitMode
import io.github.vinceglb.filekit.dialogs.FileKitType
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import org.spotube.millennium.composables.MillenniumButton
import org.spotube.millennium.composables.MillenniumButtonStyle
import org.spotube.spotube.core.ui.component.cards.PlayableCard
import org.spotube.spotube.core.ui.component.ErrorDisplay
import org.spotube.spotube.core.ui.component.LikedTracksCard
import org.spotube.spotube.core.ui.component.LocalPlaylistCard
import org.spotube.spotube.core.ui.component.PlaylistCard
import org.spotube.spotube.modules.library.LibraryMediaCollection
import org.spotube.spotube.modules.library.LibraryOnlineHint
import org.spotube.spotube.modules.library.LibrarySourceFilter
import org.spotube.spotube.modules.library.LibraryState
import org.spotube.spotube.modules.library.LibraryViewMode
import org.spotube.spotube.modules.library.playlist.transfer.PlaylistBulkExportDialog
import org.spotube.spotube.modules.library.playlist.transfer.PlaylistBulkImportDialog
import org.spotube.spotube.modules.library.playlist.transfer.PlaylistImportDialog
import org.spotube.spotube.modules.shell.LocalAppSnackbarHostState
import spotube.composeapp.generated.resources.*

@Composable
fun LibraryPlaylistsScreen(
    modifier: Modifier = Modifier,
    showCreatePlaylist: Boolean = false,
    viewMode: LibraryViewMode = LibraryViewMode.Grid,
    viewModel: LibraryPlaylistsViewModel = koinViewModel(),
    libraryState: LibraryState = koinInject()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val playlistFormState by viewModel.playlistFormState.collectAsStateWithLifecycle()
    val importDialogState by viewModel.importDialogState.collectAsStateWithLifecycle()
    val bulkImportDialogState by viewModel.bulkImportDialogState.collectAsStateWithLifecycle()
    val bulkExportDialogState by viewModel.bulkExportDialogState.collectAsStateWithLifecycle()
    val snackbarHostState = LocalAppSnackbarHostState.current
    val importPicker = rememberFilePickerLauncher(
        type = FileKitType.File(extensions = listOf("m3u8", "m3u", "jspf", "json", "csv")),
        mode = FileKitMode.Multiple()
    ) { files ->
        files?.let(viewModel::onImportFilesPicked)
    }
    val exportDirectoryPicker = rememberDirectoryPickerLauncher { directory ->
        directory?.let(viewModel::exportSelectedPlaylistsToDirectory)
    }
    LaunchedEffect(libraryState) {
        libraryState.importPlaylistRequests.collect { importPicker.launch() }
    }
    LaunchedEffect(libraryState) {
        libraryState.bulkExportPlaylistRequests.collect { viewModel.openBulkExport() }
    }
    LaunchedEffect(viewModel, snackbarHostState) {
        viewModel.toastMessages.collect { message ->
            snackbarHostState?.showSnackbar(message)
        }
    }
    val data = state as? LibraryPlaylistsState.Data
    Column(modifier) {
        Column(Modifier.weight(1f)) {
            val onlineError = data?.onlineError
            if (onlineError != null && data.items.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    ErrorDisplay(errorMessage = onlineError, onRetry = viewModel::refresh)
                }
            } else {
                if (data?.onlineAvailable == false && data.sourceFilter != LibrarySourceFilter.Local) {
                    LibraryOnlineHint(
                        stringResource(Res.string.library_online_hint_playlists),
                        Modifier.padding(bottom = 12.dp)
                    )
                }
                if (onlineError != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LibraryOnlineHint(
                            stringResource(Res.string.library_online_playlists_error),
                            Modifier.weight(1f)
                        )
                        MillenniumButton(
                            onClick = viewModel::refresh,
                            style = MillenniumButtonStyle.Secondary
                        ) {
                            Text(stringResource(Res.string.common_retry))
                        }
                    }
                }
                if (data != null && data.items.isEmpty() && !data.loading) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            if (data.query.isNotBlank()) stringResource(
                                Res.string.library_playlists_no_results,
                                data.query
                            )
                            else stringResource(
                                if (data.sourceFilter == LibrarySourceFilter.Local)
                                    Res.string.library_playlists_empty_local
                                else Res.string.library_playlists_empty
                            )
                        )
                    }
                } else {
                    val likedTracks: (@Composable (Boolean) -> Unit)? =
                        if (data?.showLikedTracks == true) {
                            { list -> LikedTracksCard(Modifier.fillMaxWidth(), listMode = list) }
                        } else null

                    LibraryMediaCollection<LibraryPlaylistEntry>(
                        items = data?.items.orEmpty(), itemKey = { it.id }, viewMode = viewMode,
                        loading = data == null || data.loading,
                        loadingMore = data?.loadingMore == true,
                        onViewportChanged = viewModel::onItemsVisible,
                        header = likedTracks,
                        itemContent = { item, list ->
                            when (item) {
                                is LibraryPlaylistEntry.Online -> PlaylistCard(
                                    item.playlist,
                                    Modifier.fillMaxWidth(),
                                    listMode = list
                                )

                                is LibraryPlaylistEntry.Local -> LocalPlaylistCard(
                                    item.playlist,
                                    Modifier.fillMaxWidth(),
                                    listMode = list
                                )
                            }
                        },
                        skeleton = { list ->
                            PlayableCard(
                                stringResource(Res.string.media_preview_title),
                                stringResource(Res.string.media_preview_subtitle),
                                modifier = Modifier.fillMaxWidth(),
                                listMode = list
                            )
                        }
                    )
                }
            }
        }
        PlaylistFormSheet(
            visible = showCreatePlaylist,
            formState = playlistFormState,
            onDismiss = viewModel::dismissCreatePlaylist,
            onSubmit = viewModel::createPlaylist,
            onImagePicked = viewModel::onPlaylistFormImagePicked,
            showSourceChoice = true,
            defaultSource = if (data?.onlineAvailable == false) PlaylistFormSource.Local
            else PlaylistFormSource.Online
        )
        PlaylistImportDialog(
            state = importDialogState,
            onlineAvailable = data?.onlineAvailable == true,
            onNameChange = viewModel::updateImportName,
            onDestinationChange = viewModel::updateImportDestination,
            onDismiss = viewModel::dismissImport,
            onConfirm = viewModel::confirmImport
        )
        PlaylistBulkImportDialog(
            state = bulkImportDialogState,
            onlineAvailable = data?.onlineAvailable == true,
            onDestinationChange = viewModel::updateBulkImportDestination,
            onDismiss = viewModel::dismissBulkImport,
            onConfirm = viewModel::confirmBulkImport
        )
        PlaylistBulkExportDialog(
            state = bulkExportDialogState,
            onTogglePlaylist = viewModel::toggleBulkExportPlaylist,
            onToggleAll = viewModel::toggleBulkExportAll,
            onFormatChange = viewModel::updateBulkExportFormat,
            onDismiss = viewModel::dismissBulkExport,
            onConfirmChooseFolder = { exportDirectoryPicker.launch() }
        )
    }
}
