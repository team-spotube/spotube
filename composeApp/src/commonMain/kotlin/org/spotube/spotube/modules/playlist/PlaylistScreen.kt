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

package org.spotube.spotube.modules.playlist

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composeunstyled.Text
import compose.icons.FeatherIcons
import compose.icons.feathericons.Download
import compose.icons.feathericons.Share2
import io.github.vinceglb.filekit.dialogs.FileKitDialogSettings
import io.github.vinceglb.filekit.dialogs.compose.rememberFileSaverLauncher
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.spotube.millennium.composables.MillenniumButton
import org.spotube.millennium.composables.MillenniumButtonStyle
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.jam.JamRole
import org.spotube.spotube.core.jam.JamRoomService
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.core.ui.component.AdaptiveMenuItem
import org.spotube.spotube.core.ui.component.CollectionHeaderActions
import org.spotube.spotube.core.ui.component.CollectionHeaderState
import org.spotube.spotube.core.ui.component.CollectionView
import org.spotube.spotube.core.ui.component.TrackListActions
import org.spotube.spotube.core.ui.component.TrackListState
import org.spotube.spotube.core.ui.image.asArtworkModel
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.CollectionsSlots
import org.spotube.spotube.modules.diagnostics.report.IssueReportController
import org.spotube.spotube.modules.library.playlist.PlaylistFormData
import org.spotube.spotube.modules.library.playlist.PlaylistFormSheet
import org.spotube.spotube.modules.library.playlist.transfer.PlaylistExportDialog
import org.spotube.spotube.modules.library.playlist.transfer.PlaylistTransferFormat
import org.spotube.spotube.modules.saved_tracks.SAVED_TRACKS_COLLECTION_ID
import org.spotube.spotube.modules.shell.LocalAppSnackbarHostState
import org.spotube.spotube.modules.shell.show
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxAddSquare
import org.spotube.spotube.resources.iconsax.IconsaxNext
import spotube.composeapp.generated.resources.*

@Composable
fun PlaylistScreen(
    playlistId: String,
    viewModel: PlaylistViewModel,
    audioPlayer: AudioPlayerInterface,
    navigationCommands: NavigationCommands,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val playback by viewModel.playback.collectAsStateWithLifecycle()
    val playbackUiState by viewModel.playbackUiState.collectAsStateWithLifecycle()
    val jamRoomService: JamRoomService = koinInject()
    val jamRole by jamRoomService.role.collectAsStateWithLifecycle()
    val isJamGuest = jamRole == JamRole.Guest
    val playerState by audioPlayer.playerStateFlow.collectAsStateWithLifecycle()
    val savedPlaylistIds by viewModel.savedPlaylistIds.collectAsStateWithLifecycle()
    val currentUserId by viewModel.currentUserId.collectAsStateWithLifecycle()
    val isOwner by viewModel.isOwner.collectAsStateWithLifecycle()
    val trackOptionsContext by viewModel.trackOptionsContext.collectAsStateWithLifecycle()
    val editPlaylistFormState by viewModel.editPlaylistFormState.collectAsStateWithLifecycle()
    val showExportDialog by viewModel.showExportDialog.collectAsStateWithLifecycle()
    val isExporting by viewModel.isExporting.collectAsStateWithLifecycle()
    val snackbarHostState = LocalAppSnackbarHostState.current
    val issueReports: IssueReportController = koinInject()
    var showAddTracksDialog by remember { mutableStateOf(false) }
    val fileSaver =
        rememberFileSaverLauncher(
            dialogSettings = FileKitDialogSettings.createDefault(),
            onResult = viewModel::onExportFileSelected,
        )
    LaunchedEffect(viewModel) {
        viewModel.exportSaveRequests.collect { request ->
            fileSaver.launch(
                suggestedName = request.suggestedName,
                defaultExtension = request.extension,
            )
        }
    }
    LaunchedEffect(viewModel, snackbarHostState) {
        viewModel.toastMessages.collect { message ->
            snackbarHostState?.show(message, issueReports)
        }
    }

    val dataState = state as? PlaylistScreenState.Data
    val playlist = dataState?.playlist
    val owner = playlist?.owner
    val tracks = dataState?.tracks.orEmpty()

    val page = AppComponents.slot(CollectionsSlots.PageHeader)[AppState.Default]
    val footerContent: (@Composable () -> Unit)? =
        if (isOwner && dataState != null) {
            {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = page.contentSpacing),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    MillenniumButton(
                        onClick = { showAddTracksDialog = true },
                        style = MillenniumButtonStyle.Secondary,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(page.actionSpacing),
                        ) {
                            AppIcon(
                                imageVector = Iconsax.IconsaxAddSquare,
                                contentDescription = null,
                            )
                            Text(stringResource(Res.string.playlist_add_tracks_button))
                        }
                    }
                }
            }
        } else {
            null
        }

    val playNext = stringResource(Res.string.track_options_play_next)
    val share = stringResource(Res.string.track_options_share)
    val export = stringResource(Res.string.playlist_transfer_export_action)
    val menuItems =
        buildList {
            if (!isJamGuest) add(AdaptiveMenuItem(Iconsax.IconsaxNext, playNext, viewModel::playPlaylistNext))
            if (tracks.isNotEmpty()) add(AdaptiveMenuItem(FeatherIcons.Download, export, viewModel::showExportDialog))
            if (!playlist?.externalUri.isNullOrBlank()) add(AdaptiveMenuItem(FeatherIcons.Share2, share, viewModel::share))
        }

    CollectionView(
        header =
            CollectionHeaderState(
                title = playlist?.title ?: stringResource(Res.string.playlist_loading_title),
                description = playlist?.description.orEmpty(),
                typeLabel = stringResource(Res.string.collection_type_playlist),
                artworkModel = playlist?.thumbnails.asArtworkModel(),
                ownerName = owner?.displayName?.takeIf { it.isNotBlank() } ?: owner?.username.orEmpty(),
                ownerImageURL = owner?.thumbnails?.firstOrNull()?.url,
                songCount =
                    playlist?.trackCount?.takeIf { it > 0 }
                        ?: tracks.size.takeIf { dataState?.nextPagination == null },
                durationMs = dataState?.totalDurationMs,
                playback = playback,
                isShuffleLoading = playbackUiState.isShuffleLoading,
                isAddToQueueLoading = playbackUiState.isAddToQueueLoading,
                isSaved = (playlistId in savedPlaylistIds).takeIf { playlistId != SAVED_TRACKS_COLLECTION_ID },
                isSaveLoading = dataState?.isSaving == true,
                sharedElementKey = "playlist_art_$playlistId",
            ),
        actions =
            CollectionHeaderActions(
                onPlay = viewModel::playPlaylist,
                onShuffle = viewModel::shufflePlayPlaylist,
                onAddToQueue = viewModel::addPlaylistToQueue,
                onToggleSaved = viewModel::toggleSavedPlaylist,
                onEdit = if (isOwner) viewModel::showEditPlaylist else null,
                onAddToJam = { viewModel.addTracksToJam(tracks) },
            ),
        list =
            TrackListState(
                tracks = tracks,
                error = (state as? PlaylistScreenState.Error)?.message ?: dataState?.loadMoreError,
                hasMore = dataState?.nextPagination != null,
                isLoading = state is PlaylistScreenState.Loading,
                isLoadingNextPage = state is PlaylistScreenState.Data.LoadingMore,
                currentTrackId = trackOptionsContext.currentTrackId,
                isCurrentTrackPlaying = playerState == PlayerState.PLAYING || playerState == PlayerState.BUFFERING,
                isInJam = jamRole != null,
                isJamGuest = isJamGuest,
            ),
        listActions =
            TrackListActions(
                onTrackClick = viewModel::playPlaylistFromTrack,
                onTrackOptionsAction = viewModel::handleTrackOptionsAction,
                onArtistClick = { navigationCommands.navigateTo(Routes.Artist(it.id)) },
                onAlbumClick = { navigationCommands.navigateTo(Routes.Album(it.id)) },
                onLoadNextPage = viewModel::loadNextTracksPage,
                onBulkDownload = viewModel::downloadTracks,
                onBulkAddToQueue = viewModel::addTracksToQueue,
                onBulkPlayNext = viewModel::playTracksNext,
                onBulkAddToPlaylist = viewModel::addToPlaylist,
                onBulkAddToJam = viewModel::addTracksToJam,
                onTogglePlayback = viewModel::togglePlayback,
                onRetry = viewModel::loadNextTracksPage,
            ),
        onRetry = viewModel::refresh,
        trackOptionsState = { track ->
            trackOptionsContext.stateFor(track).copy(canRemoveFromPlaylist = isOwner)
        },
        menuItems = menuItems,
        footerContent = footerContent,
    )

    val loadedPlaylist = (dataState as? PlaylistScreenState.Data.Loaded)?.playlist
    PlaylistFormSheet(
        visible = editPlaylistFormState.isVisible,
        formState = editPlaylistFormState,
        onDismiss = viewModel::dismissEditPlaylist,
        onImagePicked = viewModel::onEditPlaylistImagePicked,
        isEditing = true,
        initialData =
            loadedPlaylist?.let {
                PlaylistFormData(
                    name = it.title,
                    description = it.description.orEmpty(),
                    isPublic = true,
                    isCollaborating = false,
                    imagePreviewUrl = it.thumbnails.firstOrNull()?.url,
                )
            },
        onSubmit = viewModel::updatePlaylist,
    )

    AddTracksToPlaylistDialog(
        visible = showAddTracksDialog,
        playlistId = playlistId,
        onDismiss = {
            showAddTracksDialog = false
            viewModel.refresh()
        },
    )

    PlaylistExportDialog(
        visible = showExportDialog,
        playlistTitle = playlist?.title ?: stringResource(Res.string.playlist_loading_title),
        formats = listOf(PlaylistTransferFormat.JSPF, PlaylistTransferFormat.CSV, PlaylistTransferFormat.M3U8),
        isExporting = isExporting,
        onDismiss = viewModel::dismissExportDialog,
        onFormatSelected = viewModel::requestExport,
    )
}
