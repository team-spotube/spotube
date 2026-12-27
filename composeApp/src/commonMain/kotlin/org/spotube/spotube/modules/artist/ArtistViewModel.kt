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

package org.spotube.spotube.modules.artist

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.spotube.plugin_interfaces.plugin_apis.metadata.album.MetadataAlbum
import org.spotube.plugin_interfaces.plugin_apis.metadata.artist.MetadataArtist
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationStrategy
import org.spotube.plugin_interfaces.plugin_apis.metadata.playlist.MetadataPlaylist
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.QueueCollectionEntry
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.di.injectLogger
import org.spotube.spotube.core.i18n.getString
import org.spotube.spotube.core.playback.CollectionPlaybackState
import org.spotube.spotube.core.playback.PlayerController
import org.spotube.spotube.core.playback.PlayerEvent
import org.spotube.spotube.core.playback.TrackActionHandler
import org.spotube.spotube.core.remote.CollectionPlaybackUiState
import org.spotube.spotube.core.remote.RemoteCollectionType
import org.spotube.spotube.core.remote.RemotePlaybackController
import org.spotube.spotube.core.share.ShareService
import org.spotube.spotube.core.ui.component.TrackOptionsAction
import org.spotube.spotube.core.ui.component.TrackOptionsContext
import org.spotube.spotube.modules.blacklist.BlacklistRepository
import org.spotube.spotube.modules.downloads.DownloadManager
import org.spotube.spotube.modules.library.LibraryRepository
import org.spotube.spotube.modules.saved_tracks.SavedTracksRepository
import spotube.composeapp.generated.resources.*

sealed interface ArtistScreenState {
    data object Loading : ArtistScreenState

    data class Loaded(
        val artist: MetadataArtist.Detailed,
        val isArtistSaved: Boolean,
        val topTracks: List<MetadataTrack>,
        val albums: List<MetadataAlbum.Detailed>,
        val albumsNextPagination: PaginationStrategy?,
        val relatedArtists: List<MetadataArtist.Basic>,
        val relatedArtistsNextPagination: PaginationStrategy?,
        val featuredPlaylists: List<MetadataPlaylist>,
        val featuredPlaylistsNextPagination: PaginationStrategy?,
        val isSaving: Boolean = false,
    ) : ArtistScreenState

    data class Error(
        val message: String,
    ) : ArtistScreenState
}

@OptIn(ExperimentalStdlibApi::class)
class ArtistViewModel(
    private val artistId: String,
    private val repository: ArtistRepository,
    private val libraryRepository: LibraryRepository,
    private val savedTracksRepository: SavedTracksRepository,
    private val audioPlayerQueue: AudioPlayerQueue,
    private val audioPlayer: AudioPlayerInterface,
    private val blacklistRepository: BlacklistRepository,
    private val shareService: ShareService,
    private val downloadManager: DownloadManager,
    private val remotePlaybackController: RemotePlaybackController,
    private val trackActions: TrackActionHandler,
    private val playerController: PlayerController,
) : ViewModel(),
    KoinComponent {
    private val logger by injectLogger<ArtistViewModel>()

    private val _state = MutableStateFlow<ArtistScreenState>(ArtistScreenState.Loading)
    val state: StateFlow<ArtistScreenState> = _state.asStateFlow()

    /** Loading flags for the top-tracks play / add-to-queue buttons. */
    val playbackUiState: StateFlow<CollectionPlaybackUiState> =
        remotePlaybackController
            .collectionPlaybackUiState(RemoteCollectionType.ArtistTopTracks, artistId)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), CollectionPlaybackUiState())

    val savedArtistIds
        get() = libraryRepository.savedArtistIdsFlow

    val blacklistedArtistIds: StateFlow<Set<String>> =
        blacklistRepository.blacklistedArtists
            .map { artists -> artists.mapTo(HashSet()) { it.id } as Set<String> }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    val trackOptionsContext: StateFlow<TrackOptionsContext> = trackActions.optionsContext

    /** What the header's Play button shows. */
    val playback: StateFlow<CollectionPlaybackState> =
        combine(
            _state,
            audioPlayerQueue.queueFlow,
            audioPlayerQueue.currentCollectionEntryFlow,
            audioPlayer.playerStateFlow,
            combine(playbackUiState, trackOptionsContext, ::Pair),
        ) { state, queue, collection, player, (busy, context) ->
            val top = (state as? ArtistScreenState.Loaded)?.topTracks.orEmpty()
            topTracksPlaybackState(
                // Blacklisted tracks are never queued, so they don't count.
                topTrackIds = top.filterNot { context.stateFor(it).isBlacklisted }.mapTo(HashSet()) { it.id },
                queueTrackIds = queue.map { (it as? QueueEntry.StreamingTrack)?.track?.id },
                collection = collection,
                player = player,
                isLoading = busy.isPlayLoading,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), CollectionPlaybackState.Idle)

    init {
        viewModelScope.launch {
            libraryRepository.savedArtistIdsFlow.collect {
                val currentState = _state.value
                if (currentState is ArtistScreenState.Loaded) {
                    _state.value = currentState.copy(isArtistSaved = it.contains(artistId))
                }
            }
        }
        loadOverview()
    }

    fun refresh() {
        repository.invalidateCaches()
        loadOverview()
    }

    fun toggleSavedArtist() {
        if ((_state.value as? ArtistScreenState.Loaded)?.isSaving == true) return
        setSaving(true)
        viewModelScope.launch {
            runCatching {
                val isLiked = libraryRepository.isSavedArtists(listOf(artistId)).firstOrNull() ?: false
                if (isLiked) {
                    libraryRepository.removeSavedArtists(listOf(artistId))
                } else {
                    libraryRepository.saveArtists(listOf(artistId))
                }
            }.onFailure { e ->
                logger.e(e) { "Failed to toggle saved artist" }
            }
            setSaving(false)
        }
    }

    private fun setSaving(isSaving: Boolean) {
        _state.update { state ->
            if (state is ArtistScreenState.Loaded) state.copy(isSaving = isSaving) else state
        }
    }

    fun toggleArtistBlacklist(artist: MetadataArtist) {
        viewModelScope.launch {
            blacklistRepository.toggleArtist(artist)
        }
    }

    fun loadMoreAlbums() {
        val currentState = _state.value
        if (currentState !is ArtistScreenState.Loaded) return
        val pagination = currentState.albumsNextPagination ?: return

        viewModelScope.launch {
            runCatching {
                repository.albums(artistId, pagination)
            }.onSuccess { result ->
                if (result != null) {
                    _state.value =
                        currentState.copy(
                            albums = currentState.albums + result.items,
                            albumsNextPagination = result.nextPagination,
                        )
                }
            }.onFailure { e ->
                logger.e(e) { "Failed to load more albums" }
            }
        }
    }

    fun loadMoreRelatedArtists() {
        val currentState = _state.value
        if (currentState !is ArtistScreenState.Loaded) return
        val pagination = currentState.relatedArtistsNextPagination ?: return

        viewModelScope.launch {
            runCatching {
                repository.relatedArtists(artistId, pagination)
            }.onSuccess { result ->
                if (result != null) {
                    _state.value =
                        currentState.copy(
                            relatedArtists = currentState.relatedArtists + result.items,
                            relatedArtistsNextPagination = result.nextPagination,
                        )
                }
            }.onFailure { e ->
                logger.e(e) { "Failed to load more related artists" }
            }
        }
    }

    fun loadMoreFeaturedPlaylists() {
        val currentState = _state.value
        if (currentState !is ArtistScreenState.Loaded) return
        val pagination = currentState.featuredPlaylistsNextPagination ?: return

        viewModelScope.launch {
            runCatching {
                repository.featuredPlaylists(artistId, pagination)
            }.onSuccess { result ->
                if (result != null) {
                    _state.value =
                        currentState.copy(
                            featuredPlaylists = currentState.featuredPlaylists + result.items,
                            featuredPlaylistsNextPagination = result.nextPagination,
                        )
                }
            }.onFailure { e ->
                logger.e(e) { "Failed to load more featured playlists" }
            }
        }
    }

    fun addTopTracksToQueue() {
        val artistName = (_state.value as? ArtistScreenState.Loaded)?.artist?.name ?: "Artist"
        remotePlaybackController.requestCollectionAddToQueue(
            RemoteCollectionType.ArtistTopTracks,
            artistId,
            artistName,
        )
    }

    /** Play, or pause and resume while the queue is these top tracks. */
    fun playTopTracks() {
        when (playback.value) {
            CollectionPlaybackState.Loading -> Unit
            CollectionPlaybackState.Playing, CollectionPlaybackState.Paused -> togglePlayback()
            CollectionPlaybackState.Idle -> requestTopTracks(shuffle = false)
        }
    }

    fun shuffleTopTracks() = requestTopTracks(shuffle = true)

    private fun requestTopTracks(shuffle: Boolean) {
        val artistName = (_state.value as? ArtistScreenState.Loaded)?.artist?.name ?: "Artist"
        remotePlaybackController.requestCollectionPlay(
            RemoteCollectionType.ArtistTopTracks,
            artistId,
            artistName,
            shuffle = shuffle,
        )
    }

    fun togglePlayback() = playerController.onEvent(PlayerEvent.TogglePlay)

    fun share() {
        val artist = (_state.value as? ArtistScreenState.Loaded)?.artist ?: return
        artist.externalUri?.takeIf { it.isNotBlank() }?.let { shareService.share(it, artist.name) }
    }

    fun playTopTracksFromTrack(track: MetadataTrack) {
        val artistName = (_state.value as? ArtistScreenState.Loaded)?.artist?.name ?: "Artist"
        remotePlaybackController.requestCollectionPlay(
            type = RemoteCollectionType.ArtistTopTracks,
            id = artistId,
            title = artistName,
            startTrack = track,
        )
    }

    fun addTracksToJam(tracks: List<MetadataTrack>) {
        remotePlaybackController.addTracksToJam(tracks)
    }

    fun addTracksToQueue(tracks: List<MetadataTrack>) {
        val artistName = (_state.value as? ArtistScreenState.Loaded)?.artist?.name ?: "Artist"
        remotePlaybackController.requestTracksAddToQueue(tracks, artistName)
    }

    fun playTracksNext(tracks: List<MetadataTrack>) {
        val artistName = (_state.value as? ArtistScreenState.Loaded)?.artist?.name ?: "Artist"
        remotePlaybackController.requestTracksPlayNext(tracks, artistName)
    }

    fun handleTrackOptionsAction(
        track: MetadataTrack,
        action: TrackOptionsAction,
    ) = trackActions.handle(track, action)

    fun addToPlaylist(tracks: List<MetadataTrack>) = trackActions.requestAddToPlaylist(tracks)

    fun downloadTracks(tracks: List<MetadataTrack>) {
        tracks.forEach { track -> downloadManager.enqueue(track) }
    }

    private fun loadOverview() {
        _state.value = ArtistScreenState.Loading
        viewModelScope.launch {
            runCatching {
                repository.artistOverview(artistId)
            }.onSuccess { overview ->
                if (overview != null) {
                    runCatching { savedTracksRepository.isSavedTracks(overview.top10Tracks.map { it.id }) }
                    _state.value =
                        ArtistScreenState.Loaded(
                            artist = overview.artist,
                            isArtistSaved = libraryRepository.savedArtistIdsFlow.value.contains(artistId),
                            topTracks = overview.top10Tracks,
                            albums = overview.albums.items,
                            albumsNextPagination = overview.albums.nextPagination,
                            relatedArtists = overview.relatedArtists.items,
                            relatedArtistsNextPagination = overview.relatedArtists.nextPagination,
                            featuredPlaylists = overview.featuredPlaylists.items,
                            featuredPlaylistsNextPagination = overview.featuredPlaylists.nextPagination,
                        )
                } else {
                    _state.value = ArtistScreenState.Error(getString(Res.string.artist_error_load_failed))
                }
            }.onFailure { e ->
                logger.e(e) { "Failed to load artist overview" }
                _state.value = ArtistScreenState.Error(e.message ?: getString(Res.string.artist_error_load_failed))
            }
        }
    }
}

/**
 * Top tracks have no collection entry of their own, so they count as playing when the queue holds exactly
 * them (in any order) and nothing else claimed it.
 */
internal fun topTracksPlaybackState(
    topTrackIds: Set<String>,
    queueTrackIds: List<String?>,
    collection: QueueCollectionEntry?,
    player: PlayerState,
    isLoading: Boolean,
): CollectionPlaybackState =
    when {
        isLoading -> CollectionPlaybackState.Loading

        collection != null || topTrackIds.isEmpty() || queueTrackIds.size != topTrackIds.size ||
            queueTrackIds.toSet() != topTrackIds -> CollectionPlaybackState.Idle

        player == PlayerState.PLAYING || player == PlayerState.BUFFERING -> CollectionPlaybackState.Playing

        else -> CollectionPlaybackState.Paused
    }
