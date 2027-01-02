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

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.vinceglb.filekit.PlatformFile
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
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
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationStrategy
import org.spotube.plugin_interfaces.plugin_apis.metadata.playlist.MetadataPlaylist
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
import org.spotube.spotube.core.ui.component.TrackOptionsState
import org.spotube.spotube.modules.blacklist.BlacklistRepository
import org.spotube.spotube.modules.downloads.DownloadManager
import org.spotube.spotube.modules.library.LibraryRepository
import org.spotube.spotube.modules.library.playlist.PlaylistFormController
import org.spotube.spotube.modules.library.playlist.PlaylistFormData
import org.spotube.spotube.modules.library.playlist.PlaylistFormUiState
import org.spotube.spotube.modules.library.playlist.transfer.PendingPlaylistExportFile
import org.spotube.spotube.modules.library.playlist.transfer.PlaylistTransferCodec
import org.spotube.spotube.modules.library.playlist.transfer.PlaylistTransferFormat
import org.spotube.spotube.modules.library.playlist.transfer.PlaylistTransferService
import org.spotube.spotube.modules.saved_tracks.SavedTracksRepository
import org.spotube.spotube.modules.shell.SnackbarMessage
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.common_unknown_error
import spotube.composeapp.generated.resources.playlist_remove_track_failed
import spotube.composeapp.generated.resources.playlist_transfer_default_name
import spotube.composeapp.generated.resources.playlist_transfer_export_failed
import spotube.composeapp.generated.resources.playlist_transfer_export_success

sealed interface PlaylistScreenState {
    data object Loading : PlaylistScreenState

    sealed interface Data : PlaylistScreenState {
        val playlist: MetadataPlaylist?
        val isSaved: Boolean
        val tracks: List<MetadataTrack>
        val nextPagination: PaginationStrategy?
        val isSaving: Boolean

        data class Loaded(
            override val playlist: MetadataPlaylist? = null,
            override val isSaved: Boolean = false,
            override val tracks: List<MetadataTrack> = emptyList(),
            override val nextPagination: PaginationStrategy? = null,
            override val isSaving: Boolean = false,
        ) : Data {
            fun toLoadingMore(): LoadingMore =
                LoadingMore(
                    playlist = playlist,
                    isSaved = isSaved,
                    tracks = tracks,
                    nextPagination = nextPagination,
                    isSaving = isSaving,
                )
        }

        data class LoadingMore(
            override val playlist: MetadataPlaylist? = null,
            override val isSaved: Boolean = false,
            override val tracks: List<MetadataTrack> = emptyList(),
            override val nextPagination: PaginationStrategy? = null,
            override val isSaving: Boolean = false,
        ) : Data
    }

    data class Error(
        val message: String,
    ) : PlaylistScreenState
}

@OptIn(ExperimentalCoroutinesApi::class)
class PlaylistViewModel(
    private val playlistId: String,
    private val repository: PlaylistRepository,
    private val libraryRepository: LibraryRepository,
    private val savedTracksRepository: SavedTracksRepository,
    private val playbackHelper: CollectionPlaybackHelper,
    private val audioPlayerQueue: AudioPlayerQueue,
    private val blacklistRepository: BlacklistRepository,
    private val shareService: ShareService,
    private val downloadManager: DownloadManager,
    private val remotePlaybackController: RemotePlaybackController,
    private val trackActionHandler: TrackActionHandler,
    private val playlistTransferService: PlaylistTransferService,
) : ViewModel(),
    KoinComponent {
    private val logger by injectLogger<PlaylistViewModel>()

    private val _showExportDialog = MutableStateFlow(false)
    val showExportDialog: StateFlow<Boolean> = _showExportDialog.asStateFlow()

    private val _isExporting = MutableStateFlow(false)
    val isExporting: StateFlow<Boolean> = _isExporting.asStateFlow()

    private val _exportSaveRequests = Channel<PendingPlaylistExportFile>(Channel.BUFFERED)
    val exportSaveRequests = _exportSaveRequests.receiveAsFlow()

    private val _toastMessages = Channel<SnackbarMessage>(Channel.BUFFERED)
    val toastMessages = _toastMessages.receiveAsFlow()

    private var pendingExportContent: String? = null

    private val _uiState = MutableStateFlow<PlaylistScreenState>(PlaylistScreenState.Loading)
    val uiState: StateFlow<PlaylistScreenState> = _uiState.asStateFlow()

    /** Loading flags for this screen's play / shuffle / add-to-queue buttons. */
    val playbackUiState: StateFlow<CollectionPlaybackUiState> =
        remotePlaybackController
            .collectionPlaybackUiState(RemoteCollectionType.Playlist, playlistId)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), CollectionPlaybackUiState())
    val savedPlaylistIds
        get() = libraryRepository.savedPlaylistIdsFlow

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
            _uiState.value = PlaylistScreenState.Loading
            val playlistInfo = repository.getPlaylistInfo(playlistId)
            val tracksResult = repository.getPlaylistTracks(playlistId)

            tracksResult?.items?.let { savedTracksRepository.isSavedTracks(it.map { item -> item.id }) }
            _uiState.value =
                PlaylistScreenState.Data.Loaded(
                    playlist = playlistInfo?.first,
                    isSaved = playlistInfo?.second ?: false,
                    tracks = tracksResult?.items ?: emptyList(),
                    nextPagination = tracksResult?.nextPagination,
                )
        }.onFailure { e ->
            logger.e(e) { "Failed to load playlist" }
            _uiState.value = PlaylistScreenState.Error(e.message ?: getString(Res.string.common_unknown_error))
        }

    suspend fun loadMoreTracks() =
        runCatching {
            val currentState = _uiState.value
            if (currentState is PlaylistScreenState.Data.Loaded && currentState.nextPagination != null) {
                _uiState.value = currentState.toLoadingMore()
                val result = repository.getPlaylistTracks(playlistId, currentState.nextPagination)

                result?.items?.let { savedTracksRepository.isSavedTracks(it.map { item -> item.id }) }
                _uiState.value =
                    PlaylistScreenState.Data.Loaded(
                        playlist = currentState.playlist,
                        isSaved = currentState.isSaved,
                        tracks = currentState.tracks + (result?.items ?: emptyList()),
                        nextPagination = result?.nextPagination,
                        isSaving = currentState.isSaving,
                    )
            }
        }.onFailure { e ->
            logger.e(e) { "Failed to load more tracks" }
            _uiState.value = PlaylistScreenState.Error(e.message ?: getString(Res.string.common_unknown_error))
        }

    fun loadNextTracksPage() {
        viewModelScope.launch {
            loadMoreTracks()
        }
    }

    fun toggleSavedPlaylist() {
        if ((_uiState.value as? PlaylistScreenState.Data)?.isSaving == true) return
        setSaving(true)
        viewModelScope.launch {
            runCatching {
                val isLiked = libraryRepository.isSavedPlaylists(listOf(playlistId)).firstOrNull() ?: false
                if (isLiked) {
                    libraryRepository.removeSavedPlaylists(listOf(playlistId))
                } else {
                    libraryRepository.savePlaylists(listOf(playlistId))
                }
            }.onFailure { e ->
                logger.e(e) { "Failed to toggle saved playlist" }
            }
            setSaving(false)
        }
    }

    private fun setSaving(isSaving: Boolean) {
        _uiState.update { state ->
            when (state) {
                is PlaylistScreenState.Data.Loaded -> state.copy(isSaving = isSaving)
                is PlaylistScreenState.Data.LoadingMore -> state.copy(isSaving = isSaving)
                else -> state
            }
        }
    }

    fun playPlaylist() {
        val title = (_uiState.value as? PlaylistScreenState.Data)?.playlist?.title ?: "Playlist"
        remotePlaybackController.requestCollectionPlay(RemoteCollectionType.Playlist, playlistId, title)
    }

    fun shufflePlayPlaylist() {
        val title = (_uiState.value as? PlaylistScreenState.Data)?.playlist?.title ?: "Playlist"
        remotePlaybackController.requestCollectionPlay(RemoteCollectionType.Playlist, playlistId, title, shuffle = true)
    }

    fun addPlaylistToQueue() {
        val title = (_uiState.value as? PlaylistScreenState.Data)?.playlist?.title ?: "Playlist"
        remotePlaybackController.requestCollectionAddToQueue(RemoteCollectionType.Playlist, playlistId, title)
    }

    fun playPlaylistNext() {
        val title = (_uiState.value as? PlaylistScreenState.Data)?.playlist?.title ?: "Playlist"
        remotePlaybackController.requestCollectionPlayNext(RemoteCollectionType.Playlist, playlistId, title)
    }

    fun playPlaylistFromTrack(track: MetadataTrack) {
        val title = (_uiState.value as? PlaylistScreenState.Data)?.playlist?.title ?: "Playlist"
        remotePlaybackController.requestCollectionPlay(
            type = RemoteCollectionType.Playlist,
            id = playlistId,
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

    private val editPlaylistForm = PlaylistFormController(viewModelScope, logger)
    val editPlaylistFormState: StateFlow<PlaylistFormUiState> = editPlaylistForm.uiState

    fun showEditPlaylist() = editPlaylistForm.show()

    fun dismissEditPlaylist() = editPlaylistForm.dismiss()

    fun onEditPlaylistImagePicked(file: PlatformFile) = editPlaylistForm.onImagePicked(file)

    fun updatePlaylist(data: PlaylistFormData) {
        editPlaylistForm.submit {
            libraryRepository.updatePlaylist(
                id = playlistId,
                name = data.name,
                description = data.description.ifBlank { null },
                isPublic = data.isPublic,
                isCollaborating = data.isCollaborating,
                imageBase64 = data.imageBase64.ifBlank { null },
                trackIds = null,
            )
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

                is TrackOptionsAction.RemoveFromPlaylist -> {
                    removeTrackFromPlaylist(track.id)
                }
            }
        }
    }

    fun removeTrackFromPlaylist(trackId: String) {
        val data = _uiState.value as? PlaylistScreenState.Data ?: return
        val ownerId = data.playlist?.owner?.id
        val userId = _currentUserId.value
        if (userId == null || ownerId != userId) return
        viewModelScope.launch {
            runCatching {
                libraryRepository.removeTracksFromPlaylist(playlistId, listOf(trackId))
            }.onSuccess {
                repository.invalidateCaches()
                _uiState.update { state ->
                    when (state) {
                        is PlaylistScreenState.Data.Loaded -> {
                            val remaining = state.tracks.filterNot { it.id == trackId }
                            val removedCount = state.tracks.size - remaining.size
                            state.copy(
                                tracks = remaining,
                                nextPagination = adjustOffsetPagination(state.nextPagination, removedCount),
                            )
                        }

                        is PlaylistScreenState.Data.LoadingMore -> {
                            val remaining = state.tracks.filterNot { it.id == trackId }
                            val removedCount = state.tracks.size - remaining.size
                            state.copy(
                                tracks = remaining,
                                nextPagination = adjustOffsetPagination(state.nextPagination, removedCount),
                            )
                        }

                        else -> {
                            state
                        }
                    }
                }
            }.onFailure { e ->
                logger.e(e) { "Failed to remove track from playlist" }
                _toastMessages.send(SnackbarMessage(getString(Res.string.playlist_remove_track_failed), isError = true))
            }
        }
    }

    private fun adjustOffsetPagination(
        pagination: PaginationStrategy?,
        removedCount: Int,
    ): PaginationStrategy? =
        when {
            removedCount > 0 && pagination is PaginationStrategy.Offset && pagination.offset > 0 -> {
                pagination.copy(offset = (pagination.offset - removedCount).coerceAtLeast(0))
            }

            else -> {
                pagination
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

    fun showExportDialog() {
        _showExportDialog.value = true
    }

    fun dismissExportDialog() {
        if (_isExporting.value) return
        _showExportDialog.value = false
    }

    fun requestExport(format: PlaylistTransferFormat) {
        val data = _uiState.value as? PlaylistScreenState.Data ?: return
        if (_isExporting.value) return
        _isExporting.value = true
        viewModelScope.launch {
            try {
                val exportTitle =
                    data.playlist?.title?.takeIf { it.isNotBlank() }
                        ?: getString(Res.string.playlist_transfer_default_name)
                val payload =
                    playlistTransferService.exportOnlinePlaylistFull(
                        playlistId = playlistId,
                        title = exportTitle,
                        description = data.playlist?.description,
                        loadedTracks = data.tracks,
                        hasMore = data.nextPagination != null,
                        format = format,
                    )
                pendingExportContent = payload
                _showExportDialog.value = false
                _exportSaveRequests.trySend(
                    PendingPlaylistExportFile(
                        suggestedName = PlaylistTransferCodec.sanitizeFileName(exportTitle),
                        extension = format.extension,
                    ),
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.e(e) { "Failed to prepare online playlist export" }
                _toastMessages.trySend(SnackbarMessage(getString(Res.string.playlist_transfer_export_failed), isError = true))
            } finally {
                _isExporting.value = false
            }
        }
    }

    fun onExportFileSelected(file: PlatformFile?) {
        val payload = pendingExportContent
        pendingExportContent = null
        if (file == null || payload == null) return
        viewModelScope.launch {
            val saved = runCatching { playlistTransferService.writeExportFile(file, payload) }.isSuccess
            _toastMessages.trySend(
                SnackbarMessage(
                    getString(
                        if (saved) {
                            Res.string.playlist_transfer_export_success
                        } else {
                            Res.string.playlist_transfer_export_failed
                        },
                    ),
                    isError = !saved,
                ),
            )
        }
    }

    fun downloadTracks(tracks: List<MetadataTrack>) {
        val data = _uiState.value as? PlaylistScreenState.Data
        if (data != null && tracks.size == data.tracks.size && data.nextPagination != null) {
            viewModelScope.launch {
                val all =
                    runCatching {
                        playbackHelper.resolveCollectionTracks(RemoteCollectionType.Playlist, playlistId)
                    }.getOrDefault(tracks).ifEmpty { tracks }
                all.forEach { track -> downloadManager.enqueue(track) }
            }
        } else {
            tracks.forEach { track -> downloadManager.enqueue(track) }
        }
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

    fun addTracksToJam(tracks: List<MetadataTrack>) {
        remotePlaybackController.addTracksToJam(tracks)
    }

    fun addTracksToQueue(tracks: List<MetadataTrack>) {
        val title = (_uiState.value as? PlaylistScreenState.Data)?.playlist?.title ?: "Playlist"
        remotePlaybackController.requestTracksAddToQueue(tracks, title)
    }

    fun playTracksNext(tracks: List<MetadataTrack>) {
        val title = (_uiState.value as? PlaylistScreenState.Data)?.playlist?.title ?: "Playlist"
        remotePlaybackController.requestTracksPlayNext(tracks, title)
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
