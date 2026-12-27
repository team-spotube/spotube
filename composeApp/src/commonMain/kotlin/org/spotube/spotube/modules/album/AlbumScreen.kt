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

package org.spotube.spotube.modules.album

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import compose.icons.FeatherIcons
import compose.icons.feathericons.Share2
import kotlinx.coroutines.flow.map
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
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
import org.spotube.spotube.core.ui.component.albumTypeLabel
import org.spotube.spotube.core.ui.component.releaseYear
import org.spotube.spotube.core.ui.image.asArtworkModel
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxNext
import spotube.composeapp.generated.resources.*

@Composable
fun AlbumScreen(
    albumId: String,
    viewModel: AlbumViewModel,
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
    val savedAlbumIds by viewModel.savedAlbumIds.collectAsStateWithLifecycle()
    val trackOptionsContext by viewModel.trackOptionsContext.collectAsStateWithLifecycle()

    val data = state as? AlbumScreenState.Data
    val album = data?.album
    val tracks = data?.tracks.orEmpty()

    val playNext = stringResource(Res.string.track_options_play_next)
    val share = stringResource(Res.string.track_options_share)
    val menuItems =
        buildList {
            if (!isJamGuest) add(AdaptiveMenuItem(Iconsax.IconsaxNext, playNext, viewModel::playAlbumNext))
            if (!album?.externalUri.isNullOrBlank()) add(AdaptiveMenuItem(FeatherIcons.Share2, share, viewModel::share))
        }

    CollectionView(
        header =
            CollectionHeaderState(
                title = album?.title ?: stringResource(Res.string.album_loading_title),
                description = album?.description.orEmpty(),
                typeLabel = album?.let { albumTypeLabel(it.albumType) },
                artworkModel = album?.thumbnails.asArtworkModel(),
                artists = album?.artists.orEmpty(),
                year = releaseYear(album?.releaseDate),
                songCount = album?.trackCount,
                durationMs = data?.totalDurationMs,
                playback = playback,
                isShuffleLoading = playbackUiState.isShuffleLoading,
                isAddToQueueLoading = playbackUiState.isAddToQueueLoading,
                isSaved = albumId in savedAlbumIds,
                isSaveLoading = data?.isSaving == true,
                sharedElementKey = "album_art_$albumId",
            ),
        actions =
            CollectionHeaderActions(
                onPlay = viewModel::playAlbum,
                onShuffle = viewModel::shufflePlayAlbum,
                onAddToQueue = viewModel::addAlbumToQueue,
                onToggleSaved = viewModel::toggleSavedAlbum,
                onArtistClick = { navigationCommands.navigateTo(Routes.Artist(it.id)) },
                onAddToJam = { viewModel.addTracksToJam(tracks) },
            ),
        list =
            TrackListState(
                tracks = tracks,
                error = (state as? AlbumScreenState.Error)?.message ?: data?.loadMoreError,
                hasMore = data?.nextPagination != null,
                isLoading = state is AlbumScreenState.Loading,
                isLoadingNextPage = state is AlbumScreenState.Data.LoadingMore,
                currentTrackId = trackOptionsContext.currentTrackId,
                isCurrentTrackPlaying = playerState == PlayerState.PLAYING || playerState == PlayerState.BUFFERING,
                isInJam = jamRole != null,
                isJamGuest = isJamGuest,
            ),
        listActions =
            TrackListActions(
                onTrackClick = viewModel::playAlbumFromTrack,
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
        albumPage = true,
        menuItems = menuItems,
    )
}
