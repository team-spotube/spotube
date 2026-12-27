/* Copyright (C) 2026 Kingkor Roy Tirtho and Spotube Contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.spotube.spotube.modules.library.playlist

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.vinceglb.filekit.dialogs.FileKitMode
import io.github.vinceglb.filekit.dialogs.FileKitType
import io.github.vinceglb.filekit.dialogs.compose.rememberDirectoryPickerLauncher
import io.github.vinceglb.filekit.dialogs.compose.rememberFilePickerLauncher
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import org.spotube.spotube.core.ui.component.LikedTracksCard
import org.spotube.spotube.core.ui.component.LocalPlaylistCard
import org.spotube.spotube.core.ui.component.PlaylistCard
import org.spotube.spotube.core.ui.component.cards.PlayableCard
import org.spotube.spotube.modules.diagnostics.report.IssueReportController
import org.spotube.spotube.modules.library.LibraryState
import org.spotube.spotube.modules.library.LibraryTab
import org.spotube.spotube.modules.library.LibraryTabEvents
import org.spotube.spotube.modules.library.LibraryTabView
import org.spotube.spotube.modules.library.LibraryViewMode
import org.spotube.spotube.modules.library.playlist.transfer.PlaylistBulkExportDialog
import org.spotube.spotube.modules.library.playlist.transfer.PlaylistBulkImportDialog
import org.spotube.spotube.modules.library.playlist.transfer.PlaylistImportDialog
import org.spotube.spotube.modules.shell.LocalAppSnackbarHostState
import org.spotube.spotube.modules.shell.show
import spotube.composeapp.generated.resources.*

@Composable
fun LibraryPlaylistsScreen(
    modifier: Modifier = Modifier,
    showCreatePlaylist: Boolean = false,
    viewMode: LibraryViewMode = LibraryViewMode.Grid,
    viewModel: LibraryPlaylistsViewModel = koinViewModel(),
    libraryState: LibraryState = koinInject(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val playlistFormState by viewModel.playlistFormState.collectAsStateWithLifecycle()
    val importDialogState by viewModel.importDialogState.collectAsStateWithLifecycle()
    val bulkImportDialogState by viewModel.bulkImportDialogState.collectAsStateWithLifecycle()
    val bulkExportDialogState by viewModel.bulkExportDialogState.collectAsStateWithLifecycle()
    val snackbarHostState = LocalAppSnackbarHostState.current
    val issueReports: IssueReportController = koinInject()
    val importPicker =
        rememberFilePickerLauncher(
            type = FileKitType.File(extensions = listOf("m3u8", "m3u", "jspf", "json", "csv")),
            mode = FileKitMode.Multiple(),
        ) { files ->
            files?.let(viewModel::onImportFilesPicked)
        }
    val exportDirectoryPicker =
        rememberDirectoryPickerLauncher { directory ->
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
            snackbarHostState?.show(message, issueReports)
        }
    }
    val events =
        remember(viewModel) {
            LibraryTabEvents(
                onItemsVisible = viewModel::onItemsVisible,
                onLoadMore = viewModel::loadMore,
                onRetry = viewModel::refresh,
                onOpenPlugins = viewModel::openPlugins,
                onClearFilter = viewModel::clearFilter,
                onCreate = viewModel::showCreatePlaylist,
            )
        }
    Column(modifier) {
        LibraryTabView(
            tab = LibraryTab.Playlists,
            state = state,
            viewMode = viewMode,
            events = events,
            likedTracks = { isRow -> LikedTracksCard(Modifier.fillMaxWidth(), listMode = isRow) },
            card = { entry, isRow ->
                when (entry) {
                    is LibraryPlaylistEntry.Online -> PlaylistCard(entry.playlist, Modifier.fillMaxWidth(), listMode = isRow)
                    is LibraryPlaylistEntry.Local -> LocalPlaylistCard(entry.playlist, Modifier.fillMaxWidth(), listMode = isRow)
                }
            },
            skeleton = { isRow ->
                PlayableCard(
                    stringResource(Res.string.media_preview_title),
                    stringResource(Res.string.media_preview_subtitle),
                    modifier = Modifier.fillMaxWidth(),
                    listMode = isRow,
                )
            },
            modifier = Modifier.weight(1f),
        )
        PlaylistFormSheet(
            visible = showCreatePlaylist,
            formState = playlistFormState,
            onDismiss = viewModel::dismissCreatePlaylist,
            onSubmit = viewModel::createPlaylist,
            onImagePicked = viewModel::onPlaylistFormImagePicked,
            showSourceChoice = true,
            defaultSource = if (state.isOnline) PlaylistFormSource.Online else PlaylistFormSource.Local,
        )
        PlaylistImportDialog(
            state = importDialogState,
            onlineAvailable = state.isOnline,
            onNameChange = viewModel::updateImportName,
            onDestinationChange = viewModel::updateImportDestination,
            onDismiss = viewModel::dismissImport,
            onConfirm = viewModel::confirmImport,
        )
        PlaylistBulkImportDialog(
            state = bulkImportDialogState,
            onlineAvailable = state.isOnline,
            onDestinationChange = viewModel::updateBulkImportDestination,
            onDismiss = viewModel::dismissBulkImport,
            onConfirm = viewModel::confirmBulkImport,
        )
        PlaylistBulkExportDialog(
            state = bulkExportDialogState,
            onTogglePlaylist = viewModel::toggleBulkExportPlaylist,
            onToggleAll = viewModel::toggleBulkExportAll,
            onFormatChange = viewModel::updateBulkExportFormat,
            onDismiss = viewModel::dismissBulkExport,
            onConfirmChooseFolder = { exportDirectoryPicker.launch() },
        )
    }
}
