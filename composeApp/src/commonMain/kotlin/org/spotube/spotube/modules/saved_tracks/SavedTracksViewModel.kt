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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.koin.core.component.KoinComponent
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationStrategy
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.audioplayer.QueueCollectionEntry
import org.spotube.spotube.core.di.injectLogger
import org.spotube.spotube.core.i18n.getString
import org.spotube.spotube.core.playback.CollectionPlayback
import org.spotube.spotube.core.playback.CollectionPlaybackHelper
import org.spotube.spotube.core.playback.CollectionPlaybackState
import org.spotube.spotube.core.playback.PlayerController
import org.spotube.spotube.core.playback.PlayerEvent
import org.spotube.spotube.core.playback.TrackActionHandler
import org.spotube.spotube.core.remote.CollectionPlaybackUiState
import org.spotube.spotube.core.remote.RemoteCollectionType
import org.spotube.spotube.core.remote.RemotePlaybackController
import org.spotube.spotube.core.ui.component.TrackOptionsAction
import org.spotube.spotube.core.ui.component.TrackOptionsContext
import org.spotube.spotube.modules.downloads.DownloadManager
import spotube.composeapp.generated.resources.*

const val SAVED_TRACKS_COLLECTION_ID = "saved_tracks"

sealed interface SavedTracksScreenState {
    data object Loading : SavedTracksScreenState

    sealed interface Data : SavedTracksScreenState {
        val tracks: List<MetadataTrack>
        val nextPagination: PaginationStrategy?
        val totalCount: Int
        val loadMoreError: String? get() = null

        /** Only known once every song has been loaded. */
        val totalDurationMs: Long?
            get() = tracks.sumOf { it.durationMs }.takeIf { nextPagination == null && tracks.isNotEmpty() }

        data class Loaded(
            override val tracks: List<MetadataTrack> = emptyList(),
            override val nextPagination: PaginationStrategy? = null,
            override val totalCount: Int = 0,
            override val loadMoreError: String? = null,
        ) : Data {
            fun toLoadingMore(): LoadingMore =
                LoadingMore(
                    tracks = tracks,
                    nextPagination = nextPagination,
                    totalCount = totalCount,
                )
        }

        data class LoadingMore(
            override val tracks: List<MetadataTrack> = emptyList(),
            override val nextPagination: PaginationStrategy? = null,
            override val totalCount: Int = 0,
        ) : Data
    }

    data class Error(
        val message: String,
    ) : SavedTracksScreenState
}

@OptIn(ExperimentalCoroutinesApi::class)
class SavedTracksViewModel(
    private val repository: SavedTracksRepository,
    private val playbackHelper: CollectionPlaybackHelper,
    private val downloadManager: DownloadManager,
    private val remotePlaybackController: RemotePlaybackController,
    private val trackActions: TrackActionHandler,
    private val collectionPlayback: CollectionPlayback,
    private val playerController: PlayerController,
) : ViewModel(),
    KoinComponent {
    private val logger by injectLogger<SavedTracksViewModel>()

    private val _uiState = MutableStateFlow<SavedTracksScreenState>(SavedTracksScreenState.Loading)
    val uiState: StateFlow<SavedTracksScreenState> = _uiState.asStateFlow()

    /** Loading flags for this screen's play / shuffle / add-to-queue buttons. */
    val playbackUiState: StateFlow<CollectionPlaybackUiState> =
        remotePlaybackController
            .collectionPlaybackUiState(RemoteCollectionType.SavedTracks, SAVED_TRACKS_COLLECTION_ID)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), CollectionPlaybackUiState())

    /** What the header's Play button shows. */
    val playback: StateFlow<CollectionPlaybackState> =
        collectionPlayback.state(QueueCollectionEntry.SavedTracks).stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5000),
            collectionPlayback.currentState(QueueCollectionEntry.SavedTracks),
        )

    /** Everything on this page is a liked song, whether or not the ids have been looked up. */
    val trackOptionsContext: StateFlow<TrackOptionsContext> =
        trackActions.optionsContext
            .map { it.copy(forceFavorite = true) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), TrackOptionsContext(forceFavorite = true))

    init {
        viewModelScope.launch {
            combine(
                repository.pluginManager.selectedMetadataPlugin
                    .filterNotNull()
                    .flatMapLatest { it.loggedInFlow }
                    .distinctUntilChanged(),
                repository.libraryChanges,
            ) { _, _ -> }.collect {
                loadInitialData()
            }
        }
    }

    private suspend fun loadInitialData() {
        runCatching {
            val tracksResult = repository.getSavedTracks()
            val totalCount = repository.getSavedTracksCount() ?: 0
            _uiState.value =
                SavedTracksScreenState.Data.Loaded(
                    tracks = tracksResult?.items ?: emptyList(),
                    nextPagination = tracksResult?.nextPagination,
                    totalCount = totalCount,
                )
        }.onFailure { e ->
            logger.e(e) { "Failed to load saved tracks" }
            _uiState.value = SavedTracksScreenState.Error(e.message ?: getString(Res.string.common_unknown_error))
        }
    }

    fun loadNextTracksPage() {
        viewModelScope.launch {
            val currentState = _uiState.value
            if (currentState is SavedTracksScreenState.Data.Loaded && currentState.nextPagination != null) {
                _uiState.value = currentState.toLoadingMore()
                runCatching {
                    val result = repository.getSavedTracks(currentState.nextPagination)
                    val existingIds = currentState.tracks.mapTo(HashSet()) { it.id }
                    val newItems = result?.items.orEmpty().filter { it.id !in existingIds }
                    _uiState.value =
                        SavedTracksScreenState.Data.Loaded(
                            tracks = currentState.tracks + newItems,
                            nextPagination = result?.nextPagination,
                            totalCount = currentState.totalCount,
                        )
                }.onFailure { e ->
                    logger.e(e) { "Failed to load more tracks" }
                    _uiState.value =
                        currentState.copy(loadMoreError = e.message ?: getString(Res.string.common_unknown_error))
                }
            }
        }
    }

    fun playSavedTracks() {
        viewModelScope.launch {
            collectionPlayback.toggle(QueueCollectionEntry.SavedTracks, getString(Res.string.saved_tracks_title))
        }
    }

    fun togglePlayback() = playerController.onEvent(PlayerEvent.TogglePlay)

    fun shufflePlaySavedTracks() {
        viewModelScope.launch {
            remotePlaybackController.requestCollectionPlay(
                RemoteCollectionType.SavedTracks,
                SAVED_TRACKS_COLLECTION_ID,
                getString(Res.string.saved_tracks_title),
                shuffle = true,
            )
        }
    }

    fun addSavedTracksToQueue() {
        viewModelScope.launch {
            remotePlaybackController.requestCollectionAddToQueue(
                RemoteCollectionType.SavedTracks,
                SAVED_TRACKS_COLLECTION_ID,
                getString(Res.string.saved_tracks_title),
            )
        }
    }

    fun playSavedTracksFromTrack(track: MetadataTrack) {
        viewModelScope.launch {
            remotePlaybackController.requestCollectionPlay(
                type = RemoteCollectionType.SavedTracks,
                id = SAVED_TRACKS_COLLECTION_ID,
                title = getString(Res.string.saved_tracks_title),
                startTrack = track,
            )
        }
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
        // Liked here by definition: the handler's id lookup may not have this one yet.
        if (action == TrackOptionsAction.ToggleFavorite) {
            repository.toggleSavedTrack(track.id, isSaved = true)
        } else {
            trackActions.handle(track, action)
        }
    }

    fun addToPlaylist(tracks: List<MetadataTrack>) = trackActions.requestAddToPlaylist(tracks)

    fun downloadTracks(tracks: List<MetadataTrack>) {
        val data = _uiState.value as? SavedTracksScreenState.Data
        if (data != null && tracks.size == data.tracks.size && data.nextPagination != null) {
            viewModelScope.launch {
                val all =
                    runCatching {
                        playbackHelper.resolveCollectionTracks(RemoteCollectionType.SavedTracks, SAVED_TRACKS_COLLECTION_ID)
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
        viewModelScope.launch {
            remotePlaybackController.requestTracksAddToQueue(tracks, getString(Res.string.saved_tracks_title))
        }
    }

    fun playTracksNext(tracks: List<MetadataTrack>) {
        viewModelScope.launch {
            remotePlaybackController.requestTracksPlayNext(tracks, getString(Res.string.saved_tracks_title))
        }
    }

    suspend fun isSavedTracks(trackIds: List<String>): List<Boolean> {
        return repository.isSavedTracks(trackIds)
    }

    suspend fun saveTracks(trackIds: List<String>) {
        repository.saveTracks(trackIds)
    }

    suspend fun removeSavedTracks(trackIds: List<String>) {
        repository.removeSavedTracks(trackIds)
    }
}

sealed interface SavedState<out T> {
    data class Success<T>(
        val data: T,
    ) : SavedState<T>

    data object Loading : SavedState<Nothing>

    data class Error(
        val message: String,
    ) : SavedState<Nothing>
}

@Composable
fun rememberIsSavedTracks(
    trackIds: List<String>,
    repository: SavedTracksRepository = koinInject(),
): SavedState<List<Boolean>> {
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<SavedState<List<Boolean>>>(SavedState.Loading) }

    LaunchedEffect(trackIds) {
        scope.launch {
            state = SavedState.Loading
            runCatching {
                val result = repository.isSavedTracks(trackIds)
                state = SavedState.Success(result)
            }.onFailure { e ->
                state = SavedState.Error(e.message ?: getString(Res.string.common_unknown_error))
            }
        }
    }

    return state
}
