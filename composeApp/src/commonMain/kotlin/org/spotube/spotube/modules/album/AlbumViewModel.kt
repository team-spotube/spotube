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

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.spotube.plugin_interfaces.plugin_apis.metadata.album.MetadataAlbum
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationStrategy
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.di.injectLogger
import org.spotube.spotube.core.i18n.getString
import org.spotube.spotube.core.playback.CollectionPlaybackHelper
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
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.common_unknown_error

sealed interface AlbumScreenState {
    data object Loading : AlbumScreenState

    sealed interface Data : AlbumScreenState {
        val album: MetadataAlbum.Detailed?
        val isSaved: Boolean
        val tracks: List<MetadataTrack>
        val nextPagination: PaginationStrategy?
        val isSaving: Boolean

        data class Loaded(
            override val album: MetadataAlbum.Detailed? = null,
            override val isSaved: Boolean = false,
            override val tracks: List<MetadataTrack> = emptyList(),
            override val nextPagination: PaginationStrategy? = null,
            override val isSaving: Boolean = false,
        ) : Data {
            fun toLoadingMore(): LoadingMore =
                LoadingMore(
                    album = album,
                    isSaved = isSaved,
                    tracks = tracks,
                    nextPagination = nextPagination,
                    isSaving = isSaving,
                )
        }

        data class LoadingMore(
            override val album: MetadataAlbum.Detailed? = null,
            override val isSaved: Boolean = false,
            override val tracks: List<MetadataTrack> = emptyList(),
            override val nextPagination: PaginationStrategy? = null,
            override val isSaving: Boolean = false,
        ) : Data
    }

    data class Error(
        val message: String,
    ) : AlbumScreenState
}

@OptIn(ExperimentalCoroutinesApi::class)
class AlbumViewModel(
    private val albumId: String,
    private val repository: AlbumRepository,
    private val savedTracksRepository: SavedTracksRepository,
    private val libraryRepository: LibraryRepository,
    private val playbackHelper: CollectionPlaybackHelper,
    private val audioPlayerQueue: AudioPlayerQueue,
    private val blacklistRepository: BlacklistRepository,
    private val shareService: ShareService,
    private val downloadManager: DownloadManager,
    private val remotePlaybackController: RemotePlaybackController,
    private val trackActionHandler: TrackActionHandler,
) : ViewModel(),
    KoinComponent {
    private val logger by injectLogger<AlbumViewModel>()

    private val _uiState = MutableStateFlow<AlbumScreenState>(AlbumScreenState.Loading)
    val uiState: StateFlow<AlbumScreenState> = _uiState.asStateFlow()

    /** Loading flags for this screen's play / shuffle / add-to-queue buttons. */
    val playbackUiState: StateFlow<CollectionPlaybackUiState> =
        remotePlaybackController
            .collectionPlaybackUiState(RemoteCollectionType.Album, albumId)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), CollectionPlaybackUiState())
    val savedAlbumIds
        get() = libraryRepository.savedAlbumIdsFlow

    private val _currentUserId = MutableStateFlow<String?>(null)
    val currentUserId: StateFlow<String?> = _currentUserId.asStateFlow()

    private val _blacklistedTrackIds = MutableStateFlow<Set<String>>(emptySet())
    val blacklistedTrackIds: StateFlow<Set<String>> = _blacklistedTrackIds.asStateFlow()

    private val _blacklistedArtistIds = MutableStateFlow<Set<String>>(emptySet())
    val blacklistedArtistIds: StateFlow<Set<String>> = _blacklistedArtistIds.asStateFlow()

    private val tracksToAddToPlaylist = MutableStateFlow<List<MetadataTrack>>(emptyList())
    private val _showAddToPlaylistPicker = MutableStateFlow(false)
    val showAddToPlaylistPicker: StateFlow<Boolean> = _showAddToPlaylistPicker.asStateFlow()

    val trackOptionsContext: StateFlow<TrackOptionsContext> =
        combine(
            audioPlayerQueue.queueFlow,
            audioPlayerQueue.currentQueueEntryFlow,
            savedTracksRepository.savedTracksIdsFlow,
            _blacklistedTrackIds,
            _blacklistedArtistIds,
        ) { queue, currentEntry, savedIds, blacklistedTracks, blacklistedArtists ->
            TrackOptionsContext(
                currentTrackId = (currentEntry as? QueueEntry.StreamingTrack)?.track?.id,
                queueTrackIds =
                    queue
                        .mapNotNull { entry ->
                            (entry as? QueueEntry.StreamingTrack)?.track?.id
                        }.toSet(),
                savedTrackIds = savedIds,
                blacklistedTrackIds = blacklistedTracks,
                blacklistedArtistIds = blacklistedArtists,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), TrackOptionsContext())

    init {
        viewModelScope.launch {
            repository.pluginManager.selectedMetadataPlugin
                .filterNotNull()
                .flatMapLatest { it.loggedInFlow }
                .distinctUntilChanged()
                .collect {
                    loadInitialData()
                    loadCurrentUser()
                }
        }
        blacklistRepository.blacklistedTracks
            .onEach { tracks -> _blacklistedTrackIds.value = tracks.map { it.id }.toSet() }
            .launchIn(viewModelScope)
        blacklistRepository.blacklistedArtists
            .onEach { artists -> _blacklistedArtistIds.value = artists.map { it.id }.toSet() }
            .launchIn(viewModelScope)
    }

    private suspend fun loadCurrentUser() {
        runCatching {
            _currentUserId.value = libraryRepository.currentUser()?.id
        }.onFailure { e ->
            logger.e(e) { "Failed to load current user" }
        }
    }

    private suspend fun loadInitialData() =
        runCatching {
            _uiState.value = AlbumScreenState.Loading
            val albumInfo = repository.getAlbumInfo(albumId)
            val tracksResult = repository.getAlbumTracks(albumId)
            tracksResult?.items?.let { items ->
                runCatching { savedTracksRepository.isSavedTracks(items.map { item -> item.id }) }
            }
            _uiState.value =
                AlbumScreenState.Data.Loaded(
                    album = albumInfo?.first,
                    isSaved = albumInfo?.second ?: false,
                    tracks = tracksResult?.items ?: emptyList(),
                    nextPagination = tracksResult?.nextPagination,
                )
        }.onFailure { e ->
            logger.e(e) { "Failed to load album" }
            _uiState.value = AlbumScreenState.Error(e.message ?: getString(Res.string.common_unknown_error))
        }

    suspend fun loadMoreTracks() =
        runCatching {
            val currentState = _uiState.value
            if (currentState is AlbumScreenState.Data.Loaded && currentState.nextPagination != null) {
                _uiState.value = currentState.toLoadingMore()
                val result = repository.getAlbumTracks(albumId, currentState.nextPagination)
                result?.items?.let { items ->
                    runCatching { savedTracksRepository.isSavedTracks(items.map { item -> item.id }) }
                }
                _uiState.value =
                    AlbumScreenState.Data.Loaded(
                        album = currentState.album,
                        isSaved = currentState.isSaved,
                        tracks = currentState.tracks + (result?.items ?: emptyList()),
                        nextPagination = result?.nextPagination,
                        isSaving = currentState.isSaving,
                    )
            }
        }.onFailure { e ->
            logger.e(e) { "Failed to load more tracks" }
            _uiState.value = AlbumScreenState.Error(e.message ?: getString(Res.string.common_unknown_error))
        }

    fun loadNextTracksPage() {
        viewModelScope.launch {
            loadMoreTracks()
        }
    }

    fun toggleSavedAlbum() {
        if ((_uiState.value as? AlbumScreenState.Data)?.isSaving == true) return
        setSaving(true)
        viewModelScope.launch {
            runCatching {
                val isLiked =
                    libraryRepository.isSavedAlbums(listOf(albumId)).firstOrNull() ?: false
                if (isLiked) {
                    libraryRepository.removeSavedAlbums(listOf(albumId))
                } else {
                    libraryRepository.saveAlbums(listOf(albumId))
                }
            }.onFailure { e ->
                logger.e(e) { "Failed to toggle saved album" }
            }
            setSaving(false)
        }
    }

    private fun setSaving(isSaving: Boolean) {
        _uiState.update { state ->
            when (state) {
                is AlbumScreenState.Data.Loaded -> state.copy(isSaving = isSaving)
                is AlbumScreenState.Data.LoadingMore -> state.copy(isSaving = isSaving)
                else -> state
            }
        }
    }

    fun playAlbum() {
        val title = (_uiState.value as? AlbumScreenState.Data)?.album?.title ?: "Album"
        remotePlaybackController.requestCollectionPlay(RemoteCollectionType.Album, albumId, title)
    }

    fun shufflePlayAlbum() {
        val title = (_uiState.value as? AlbumScreenState.Data)?.album?.title ?: "Album"
        remotePlaybackController.requestCollectionPlay(RemoteCollectionType.Album, albumId, title, shuffle = true)
    }

    fun addAlbumToQueue() {
        val title = (_uiState.value as? AlbumScreenState.Data)?.album?.title ?: "Album"
        remotePlaybackController.requestCollectionAddToQueue(RemoteCollectionType.Album, albumId, title)
    }

    fun playAlbumNext() {
        val title = (_uiState.value as? AlbumScreenState.Data)?.album?.title ?: "Album"
        remotePlaybackController.requestCollectionPlayNext(RemoteCollectionType.Album, albumId, title)
    }

    fun playAlbumFromTrack(track: MetadataTrack) {
        val title = (_uiState.value as? AlbumScreenState.Data)?.album?.title ?: "Album"
        remotePlaybackController.requestCollectionPlay(
            type = RemoteCollectionType.Album,
            id = albumId,
            title = title,
            startTrack = track,
        )
    }

    fun refresh() {
        viewModelScope.launch {
            repository.invalidateCaches()
            loadInitialData()
        }
    }

    fun handleTrackOptionsAction(
        track: MetadataTrack,
        action: TrackOptionsAction,
    ) {
        viewModelScope.launch {
            when (action) {
                is TrackOptionsAction.StartRadio -> {
                    trackActionHandler.startRadio(track)
                }

                is TrackOptionsAction.PlayNext -> {
                    val queue = audioPlayerQueue.getQueue()
                    val existing =
                        queue.find { entry ->
                            (entry as? QueueEntry.StreamingTrack)?.track?.matchesTrack(track) == true
                        }
                    if (existing != null) {
                        // Already in the local queue: move it to the next position
                        audioPlayerQueue.removeFromQueue(existing)
                        audioPlayerQueue.addAllAfterCurrent(listOf(QueueEntry.StreamingTrack(track = track, url = "")))
                    } else {
                        remotePlaybackController.requestTrackPlayNext(track)
                    }
                }

                is TrackOptionsAction.AddToQueue -> {
                    remotePlaybackController.requestTrackAddToQueue(track)
                }

                is TrackOptionsAction.AddToJam -> {
                    remotePlaybackController.addTrackToJam(track)
                }

                is TrackOptionsAction.RemoveFromQueue -> {
                    val queue = audioPlayerQueue.getQueue()
                    queue
                        .find { entry ->
                            (entry as? QueueEntry.StreamingTrack)?.track?.matchesTrack(track) == true
                        }?.let { audioPlayerQueue.removeFromQueue(it) }
                }

                is TrackOptionsAction.ToggleFavorite -> {
                    val savedIds = savedTrackIds.value
                    if (savedIds.contains(track.id)) {
                        savedTracksRepository.removeSavedTracks(listOf(track.id))
                    } else {
                        savedTracksRepository.saveTracks(listOf(track.id))
                    }
                }

                is TrackOptionsAction.Download -> {
                    downloadManager.enqueue(track)
                }

                is TrackOptionsAction.ToggleBlacklist -> {
                    toggleTrackBlacklist(track)
                }

                is TrackOptionsAction.Share -> {
                    val uri = track.externalUri?.takeIf { it.isNotBlank() }
                    if (uri != null) {
                        shareService.share(uri, track.title)
                    }
                }

                is TrackOptionsAction.AddToPlaylist -> {
                    tracksToAddToPlaylist.value = listOf(track)
                    _showAddToPlaylistPicker.value = true
                }

                is TrackOptionsAction.RemoveFromPlaylist -> {}
            }
        }
    }

    fun addTracksToPlaylist(playlistId: String) {
        viewModelScope.launch {
            runCatching {
                libraryRepository.addTracksToPlaylist(
                    playlistId,
                    tracksToAddToPlaylist.value.map { it.id },
                )
            }.onFailure { e ->
                logger.e(e) { "Failed to add tracks to playlist" }
            }.onSuccess {
                _showAddToPlaylistPicker.value = false
            }
        }
    }

    fun showAddToPlaylistPicker(tracks: List<MetadataTrack>) {
        tracksToAddToPlaylist.value = tracks
        _showAddToPlaylistPicker.value = true
    }

    fun dismissAddToPlaylistPicker() {
        _showAddToPlaylistPicker.value = false
    }

    fun downloadTracks(tracks: List<MetadataTrack>) {
        val data = _uiState.value as? AlbumScreenState.Data
        if (data != null && tracks.size == data.tracks.size && data.nextPagination != null) {
            viewModelScope.launch {
                val all =
                    runCatching {
                        playbackHelper.resolveCollectionTracks(RemoteCollectionType.Album, albumId)
                    }.getOrDefault(tracks).ifEmpty { tracks }
                all.forEach { track -> downloadManager.enqueue(track) }
            }
        } else {
            tracks.forEach { track -> downloadManager.enqueue(track) }
        }
    }

    fun addTracksToJam(tracks: List<MetadataTrack>) {
        remotePlaybackController.addTracksToJam(tracks)
    }

    fun addTracksToQueue(tracks: List<MetadataTrack>) {
        val title = (_uiState.value as? AlbumScreenState.Data)?.album?.title ?: "Album"
        remotePlaybackController.requestTracksAddToQueue(tracks, title)
    }

    fun playTracksNext(tracks: List<MetadataTrack>) {
        val title = (_uiState.value as? AlbumScreenState.Data)?.album?.title ?: "Album"
        remotePlaybackController.requestTracksPlayNext(tracks, title)
    }

    fun isTrackBlacklisted(track: MetadataTrack): Boolean {
        val trackIds = _blacklistedTrackIds.value
        val artistIds = _blacklistedArtistIds.value
        return track.id in trackIds || track.artists.any { it.id in artistIds }
    }

    fun toggleTrackBlacklist(track: MetadataTrack) {
        viewModelScope.launch {
            blacklistRepository.toggleTrack(track)
        }
    }

    val savedTrackIds
        get() = savedTracksRepository.savedTracksIdsFlow

    private fun MetadataTrack.matchesTrack(other: MetadataTrack): Boolean {
        if (id.isNotBlank() && other.id.isNotBlank()) return id == other.id
        return title == other.title &&
            durationMs == other.durationMs &&
            album?.id == other.album?.id &&
            artists.map { it.id.ifBlank { it.name } } == other.artists.map { it.id.ifBlank { it.name } }
    }
}
