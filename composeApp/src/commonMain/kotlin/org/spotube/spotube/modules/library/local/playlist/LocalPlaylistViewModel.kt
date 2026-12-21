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

package org.spotube.spotube.modules.library.local.playlist

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.vinceglb.filekit.PlatformFile
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.QueueCollectionEntry
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.di.injectLogger
import org.spotube.spotube.core.i18n.getString
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.share.ShareService
import org.spotube.spotube.core.share.playlist.PlaylistShareCodec
import org.spotube.spotube.core.share.playlist.PlaylistShareUiState
import org.spotube.spotube.core.share.playlist.SharedPlaylist
import org.spotube.spotube.core.share.playlist.SharedPlaylistTrack
import org.spotube.spotube.modules.library.local.LocalMediaCollectionsRepository
import org.spotube.spotube.modules.library.local.indexByReferencePath
import org.spotube.spotube.modules.library.local.LocalCollectionTrack
import org.spotube.spotube.modules.library.local.LocalPlaylist
import org.spotube.spotube.modules.library.local.LocalPlaylistRepository
import org.spotube.spotube.modules.library.local.reencodeLocalCoverBase64
import org.spotube.spotube.modules.library.local_tracks.media.LocalMediaTrack
import org.spotube.spotube.modules.library.playlist.PlaylistFormController
import org.spotube.spotube.modules.library.playlist.PlaylistFormData
import org.spotube.spotube.modules.library.playlist.PlaylistFormUiState
import org.spotube.spotube.modules.library.playlist.transfer.PendingPlaylistExportFile
import org.spotube.spotube.modules.library.playlist.transfer.PlaylistTransferCodec
import org.spotube.spotube.modules.library.playlist.transfer.PlaylistTransferFormat
import org.spotube.spotube.modules.library.playlist.transfer.PlaylistTransferService
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.common_unknown_error
import spotube.composeapp.generated.resources.local_playlist_not_found
import spotube.composeapp.generated.resources.media_unknown_artist
import spotube.composeapp.generated.resources.playlist_share_error_empty
import spotube.composeapp.generated.resources.playlist_share_title
import spotube.composeapp.generated.resources.playlist_transfer_export_failed
import spotube.composeapp.generated.resources.playlist_transfer_export_success

/** One resolved track of a local playlist, in playlist order; missing paths are skipped upstream. */
data class LocalPlaylistTrackUi(
    override val path: String,
    override val title: String,
    override val subtitle: String?,
    override val durationLabel: String?,
    override val artwork: ByteArray?
) : LocalCollectionTrack

/** One row of the add-tracks picker (the same mapping as [LocalPlaylistTrackUi], minus duration). */
data class LocalTrackPickerTrackUi(
    val path: String,
    val title: String,
    val subtitle: String?,
    val artwork: ByteArray?
)

/** State of the add-tracks sheet; the query and the selection live here, never in the composable. */
data class LocalTrackPickerUiState(
    val visible: Boolean = false,
    val query: String = "",
    val allTracks: List<LocalTrackPickerTrackUi> = emptyList(),
    val selectedPaths: Set<String> = emptySet(),
    val isSubmitting: Boolean = false
)

sealed interface LocalPlaylistUiState {
    data object Loading : LocalPlaylistUiState

    data object NotFound : LocalPlaylistUiState

    data class Loaded(
        val playlist: LocalPlaylist,
        val tracks: List<LocalPlaylistTrackUi>,
        val isPlaying: Boolean,
        val showEditForm: Boolean = false,
        val showAddTracks: Boolean = false,
        val showDeleteConfirm: Boolean = false,
        val editFormState: PlaylistFormUiState = PlaylistFormUiState(),
        val addTracksState: LocalTrackPickerUiState = LocalTrackPickerUiState()
    ) : LocalPlaylistUiState
}

/** Shared row mapping: artists joined " • " with the album appended, falling back to an unknown-artist label. */
private suspend fun localPlaylistTrackUi(track: LocalMediaTrack, referencePath: String = track.path): LocalPlaylistTrackUi {
    val artistLine = track.artists.filter { it.isNotBlank() }.joinToString(" • ")
        .ifBlank { getString(Res.string.media_unknown_artist) }
    val subtitle = listOfNotNull(
        artistLine.takeIf { it.isNotBlank() },
        track.album?.takeIf { it.isNotBlank() }
    ).joinToString(" • ").takeIf { it.isNotBlank() }
    val seconds = track.durationMs / 1000
    return LocalPlaylistTrackUi(
        path = referencePath,
        title = track.name,
        subtitle = subtitle,
        durationLabel = if (seconds > 0) "${seconds / 60}:${
            (seconds % 60).toString().padStart(2, '0')
        }" else null,
        artwork = track.coverBytes?.takeIf { it.isNotEmpty() })
}

private suspend fun pickerTrackUi(track: LocalMediaTrack): LocalTrackPickerTrackUi {
    val info = localPlaylistTrackUi(track)
    return LocalTrackPickerTrackUi(info.path, info.title, info.subtitle, info.artwork)
}

/**
 * Owns one user-created playlist ([org.spotube.spotube.core.navigation.Routes.LocalPlaylist]):
 * the resolved track list, playback, the edit sheet, the add-tracks picker and deletion.
 * Tracks are re-resolved from the local media index on every change, so deleted files simply
 * disappear from the list.
 */
class LocalPlaylistViewModel(
    private val playlistId: String,
    private val localPlaylistRepository: LocalPlaylistRepository,
    private val collectionsRepository: LocalMediaCollectionsRepository,
    private val audioPlayerQueue: AudioPlayerQueue,
    private val navigationCommands: NavigationCommands,
    private val audioPlayer: AudioPlayerInterface,
    private val playlistTransferService: PlaylistTransferService,
    private val shareService: ShareService
) : ViewModel(), KoinComponent {
    private val logger by injectLogger<LocalPlaylistViewModel>()

    private val _showExportDialog = MutableStateFlow(false)
    val showExportDialog: StateFlow<Boolean> = _showExportDialog.asStateFlow()

    private val _exportSaveRequests = Channel<PendingPlaylistExportFile>(Channel.BUFFERED)
    val exportSaveRequests = _exportSaveRequests.receiveAsFlow()

    private val _toastMessages = Channel<String>(Channel.BUFFERED)
    val toastMessages = _toastMessages.receiveAsFlow()

    private var pendingExportContent: String? = null

    /** Dialog/sheet flags plus the add-tracks picker state; merged into [uiState]. */
    private data class TransientState(
        val showDeleteConfirm: Boolean = false,
        val addTracks: LocalTrackPickerUiState = LocalTrackPickerUiState()
    )

    private val transient = MutableStateFlow(TransientState())

    private val _shareState = MutableStateFlow<PlaylistShareUiState>(PlaylistShareUiState.Hidden)
    val shareState: StateFlow<PlaylistShareUiState> = _shareState.asStateFlow()

    private val editForm = PlaylistFormController(viewModelScope, logger)
    private val playback = combine(audioPlayerQueue.currentCollectionEntryFlow, audioPlayer.playerStateFlow) { collection, player ->
        collection to player
    }

    val uiState: StateFlow<LocalPlaylistUiState> = combine(
        localPlaylistRepository.playlistsFlow,
        collectionsRepository.tracks,
        playback,
        editForm.uiState,
        transient
    ) { playlists, mediaTracks, playback, formState, t ->
        val playlist = playlists.firstOrNull { it.id == playlistId }
            ?: return@combine LocalPlaylistUiState.NotFound
        val tracksByPath = mediaTracks.indexByReferencePath()
        LocalPlaylistUiState.Loaded(
            playlist = playlist,
            tracks = playlist.trackPaths.mapNotNull { path -> tracksByPath[path]?.let { localPlaylistTrackUi(it, path) } },
            isPlaying = (playback.first as? QueueCollectionEntry.Playlist)?.id == playlistId && playback.second == PlayerState.PLAYING,
            showEditForm = formState.isVisible,
            showAddTracks = t.addTracks.visible,
            showDeleteConfirm = t.showDeleteConfirm,
            editFormState = formState,
            addTracksState = if (t.addTracks.visible) {
                val inPlaylist = playlist.trackPaths.toHashSet()
                val query = t.addTracks.query.trim()
                // Only tracks that can actually be added; the picker list is rebuilt while open.
                val candidates = mediaTracks
                    .filterNot { track -> track.referencePaths.any { it in inPlaylist } }
                    .map { pickerTrackUi(it) }
                t.addTracks.copy(
                    allTracks = if (query.isBlank()) candidates else candidates.filter {
                        it.title.contains(query, true) ||
                            (it.subtitle?.contains(query, true) == true)
                    })
            } else {
                t.addTracks
            })
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LocalPlaylistUiState.Loading)

    // ---------- Playback ----------

    /** The playlist's tracks in user order, resolved from the current index snapshot. */
    private fun resolveTracks(playlist: LocalPlaylist): List<LocalMediaTrack> {
        val tracksByPath = collectionsRepository.tracks.value.indexByReferencePath()
        return playlist.trackPaths.mapNotNull { tracksByPath[it] }
    }

    private fun LocalMediaTrack.toQueueEntry() = QueueEntry.LocalTrack(
        name = name,
        artists = artists,
        duration = durationMs,
        album = album,
        coverBytes = coverBytes,
        url = path
    )

    private fun playTracks(tracks: List<LocalMediaTrack>, startPosition: Int) {
        if (tracks.isEmpty()) return
        val entries = tracks.map { it.toQueueEntry() }
        viewModelScope.launch {
            audioPlayerQueue.load(
                entries = entries,
                autoPlay = true,
                startPosition = startPosition,
                collectionEntry = QueueCollectionEntry.Playlist(playlistId)
            )
        }
    }

    fun play() {
        if (audioPlayerQueue.isPlaylistPlaying(playlistId)) {
            viewModelScope.launch {
                if (audioPlayer.playerStateFlow.value == PlayerState.PLAYING) audioPlayer.pause()
                else audioPlayer.play()
            }
            return
        }
        val state = uiState.value as? LocalPlaylistUiState.Loaded ?: return
        playTracks(resolveTracks(state.playlist), 0)
    }

    fun playFrom(trackPath: String) {
        val state = uiState.value as? LocalPlaylistUiState.Loaded ?: return
        val tracks = resolveTracks(state.playlist)
        val index = tracks.indexOfFirst { trackPath in it.referencePaths }
        if (index >= 0) playTracks(tracks, index)
    }

    fun shufflePlay() {
        val state = uiState.value as? LocalPlaylistUiState.Loaded ?: return
        playTracks(resolveTracks(state.playlist).shuffled(), 0)
    }

    fun addToQueue() {
        val state = uiState.value as? LocalPlaylistUiState.Loaded ?: return
        val entries = resolveTracks(state.playlist).map { it.toQueueEntry() }
        if (entries.isEmpty()) return
        viewModelScope.launch { audioPlayerQueue.addAllToQueue(entries) }
    }

    fun removeTrack(trackPath: String) {
        viewModelScope.launch { localPlaylistRepository.removeTrack(playlistId, trackPath) }
    }

    // ---------- Edit form ----------

    fun showEdit() = editForm.show()

    fun dismissEdit() = editForm.dismiss()

    fun onEditImagePicked(file: PlatformFile) = editForm.onImagePicked(file)

    fun updatePlaylist(data: PlaylistFormData) {
        editForm.submit {
            localPlaylistRepository.rename(
                id = playlistId,
                name = data.name,
                description = data.description.ifBlank { null },
                // null keeps the current cover; the edit form's initial data already carries it,
                // so this only re-encodes a newly picked image.
                coverBase64 = if (data.imageBase64.isBlank()) null
                else reencodeLocalCoverBase64(data.imageBase64)
            )
        }
    }

    // ---------- Delete ----------

    /** Opens the "delete playlist?" confirmation dialog. */
    fun confirmDelete() {
        transient.update { it.copy(showDeleteConfirm = true) }
    }

    fun cancelDelete() {
        transient.update { it.copy(showDeleteConfirm = false) }
    }

    /** Actually deletes the playlist and leaves the screen. */
    fun deletePlaylist() {
        transient.update { it.copy(showDeleteConfirm = false) }
        viewModelScope.launch {
            localPlaylistRepository.delete(playlistId)
            navigationCommands.pop()
        }
    }

    // ---------- Export ----------

    fun showExport() {
        _showExportDialog.value = true
    }

    fun dismissExport() {
        _showExportDialog.value = false
    }

    fun requestExport(format: PlaylistTransferFormat) {
        val loaded = uiState.value as? LocalPlaylistUiState.Loaded ?: return
        _showExportDialog.value = false
        pendingExportContent = playlistTransferService.exportLocalPlaylist(loaded.playlist, format)
        _exportSaveRequests.trySend(
            PendingPlaylistExportFile(
                suggestedName = PlaylistTransferCodec.sanitizeFileName(loaded.playlist.name),
                extension = format.extension
            )
        )
    }

    fun onExportFileSelected(file: PlatformFile?) {
        val payload = pendingExportContent
        pendingExportContent = null
        if (file == null || payload == null) return
        viewModelScope.launch {
            val saved = runCatching { playlistTransferService.writeExportFile(file, payload) }.isSuccess
            _toastMessages.trySend(
                getString(
                    if (saved) Res.string.playlist_transfer_export_success
                    else Res.string.playlist_transfer_export_failed
                )
            )
        }
    }

    // ---------- Share ----------

    /** Local playlists store device paths, so the link carries portable track metadata instead. */
    fun showShare() {
        if (_shareState.value is PlaylistShareUiState.Loading) return
        _shareState.value = PlaylistShareUiState.Loading
        viewModelScope.launch {
            runCatching {
                val loaded = uiState.value as? LocalPlaylistUiState.Loaded
                    ?: throw IllegalStateException(getString(Res.string.local_playlist_not_found))
                val tracksByPath = collectionsRepository.tracks.value.indexByReferencePath()
                val sharedTracks = loaded.playlist.trackPaths.mapNotNull { path ->
                    tracksByPath[path]?.let { track ->
                        SharedPlaylistTrack(
                            title = track.name,
                            artists = track.artists,
                            durationMs = track.durationMs)
                    }
                }
                if (sharedTracks.isEmpty()) throw IllegalStateException(
                    getString(Res.string.playlist_share_error_empty))
                val shared = SharedPlaylist(
                    name = loaded.playlist.name,
                    description = loaded.playlist.description,
                    tracks = sharedTracks)
                val encoded = PlaylistShareCodec.encode(shared)
                PlaylistShareUiState.Ready(
                    link = encoded.link,
                    includedTracks = encoded.includedTracks,
                    droppedTracks = encoded.droppedTracks)
            }.onSuccess { _shareState.value = it }
                .onFailure { error ->
                    logger.e(error) { "Failed to build the local playlist share link" }
                    _shareState.value = PlaylistShareUiState.Error(
                        error.message ?: getString(Res.string.common_unknown_error))
                }
        }
    }

    fun dismissShare() {
        _shareState.value = PlaylistShareUiState.Hidden
    }

    fun shareLink(link: String) {
        viewModelScope.launch {
            shareService.share(link, currentPlaylistName())
        }
    }

    private suspend fun currentPlaylistName(): String =
        (uiState.value as? LocalPlaylistUiState.Loaded)?.playlist?.name
            ?: getString(Res.string.playlist_share_title)

    // ---------- Add-tracks picker ----------

    fun showAddTracks() {
        transient.update {
            it.copy(addTracks = LocalTrackPickerUiState(visible = true))
        }
    }

    fun dismissAddTracks() {
        if (transient.value.addTracks.isSubmitting) return
        transient.update { it.copy(addTracks = LocalTrackPickerUiState()) }
    }

    fun onAddTracksQueryChange(query: String) {
        transient.update {
            if (!it.addTracks.visible) it
            else it.copy(addTracks = it.addTracks.copy(query = query))
        }
    }

    fun toggleAddTrack(path: String) {
        transient.update {
            if (!it.addTracks.visible) it
            else {
                val selected = it.addTracks.selectedPaths
                it.copy(
                    addTracks = it.addTracks.copy(
                        selectedPaths = if (path in selected) selected - path else selected + path
                    )
                )
            }
        }
    }

    fun addSelectedTracks() {
        val selected = transient.value.addTracks.selectedPaths
        if (selected.isEmpty() || transient.value.addTracks.isSubmitting) return
        transient.update { it.copy(addTracks = it.addTracks.copy(isSubmitting = true)) }
        viewModelScope.launch {
            runCatching { localPlaylistRepository.addTracks(playlistId, selected.toList()) }
                .onSuccess {
                    // addTracks dedupes, so the sheet closes with a clean slate either way.
                    transient.update { it.copy(addTracks = LocalTrackPickerUiState()) }
                }
                .onFailure { e ->
                    logger.e(e) { "Failed to add tracks to local playlist" }
                    transient.update {
                        it.copy(addTracks = it.addTracks.copy(isSubmitting = false))
                    }
                }
        }
    }
}
