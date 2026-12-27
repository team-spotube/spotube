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

package org.spotube.spotube.modules.saved_tracks

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.jam.JamRole
import org.spotube.spotube.core.jam.JamRoomService
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.core.ui.component.CollectionHeaderActions
import org.spotube.spotube.core.ui.component.CollectionHeaderState
import org.spotube.spotube.core.ui.component.CollectionView
import org.spotube.spotube.core.ui.component.TrackListActions
import org.spotube.spotube.core.ui.component.TrackListState
import spotube.composeapp.generated.resources.*

@Composable
fun SavedTracksScreen(
    viewModel: SavedTracksViewModel,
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
    val trackOptionsContext by viewModel.trackOptionsContext.collectAsStateWithLifecycle()

    val data = state as? SavedTracksScreenState.Data
    val tracks = data?.tracks.orEmpty()

    CollectionView(
        header =
            CollectionHeaderState(
                title = stringResource(Res.string.saved_tracks_title),
                typeLabel = stringResource(Res.string.collection_type_playlist),
                artworkResource = Res.drawable.liked_tracks,
                ownerName = stringResource(Res.string.saved_tracks_owner_you),
                songCount = data?.totalCount,
                durationMs = data?.totalDurationMs,
                playback = playback,
                isShuffleLoading = playbackUiState.isShuffleLoading,
                isAddToQueueLoading = playbackUiState.isAddToQueueLoading,
                sharedElementKey = "saved_tracks_art",
            ),
        actions =
            CollectionHeaderActions(
                onPlay = viewModel::playSavedTracks,
                onShuffle = viewModel::shufflePlaySavedTracks,
                onAddToQueue = viewModel::addSavedTracksToQueue,
                onAddToJam = { viewModel.addTracksToJam(tracks) },
            ),
        list =
            TrackListState(
                tracks = tracks,
                error = (state as? SavedTracksScreenState.Error)?.message ?: data?.loadMoreError,
                hasMore = data?.nextPagination != null,
                isLoading = state is SavedTracksScreenState.Loading,
                isLoadingNextPage = state is SavedTracksScreenState.Data.LoadingMore,
                currentTrackId = trackOptionsContext.currentTrackId,
                isCurrentTrackPlaying = playerState == PlayerState.PLAYING || playerState == PlayerState.BUFFERING,
                isInJam = jamRole != null,
                isJamGuest = isJamGuest,
            ),
        listActions =
            TrackListActions(
                onTrackClick = viewModel::playSavedTracksFromTrack,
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
        trackOptionsState = trackOptionsContext::stateFor,
    )
}
