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

package org.spotube.spotube.modules.shell.player_queue

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import io.github.vinceglb.filekit.PlatformFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.jam.JamParticipant
import org.spotube.spotube.core.jam.JamRole
import org.spotube.spotube.core.jam.JamRoomService
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.core.playback.TrackActionHandler
import org.spotube.spotube.core.ui.component.TrackOptionsAction
import org.spotube.spotube.modules.library.LibraryRepository
import org.spotube.spotube.modules.library.local.LocalPlaylist
import org.spotube.spotube.modules.library.local.LocalPlaylistRepository
import org.spotube.spotube.modules.library.playlist.PlaylistFormController
import org.spotube.spotube.modules.library.playlist.PlaylistFormData
import org.spotube.spotube.modules.library.playlist.PlaylistFormSource
import org.spotube.spotube.modules.library.playlist.PlaylistFormUiState

data class QueueItemUi(
    val id: String,
    val title: String,
    val subtitle: String,
    val durationLabel: String,
    val isCurrent: Boolean,
    val artwork: Any?,
    val originalIndex: Int,
    /** Participant who added this item to the jam queue, if any. */
    val addedByParticipant: JamParticipant? = null,
    val streamingTrack: MetadataTrack? = null,
    val localTrackPath: String? = null,
)

enum class QueueSection { Played, NowPlaying, NextUp }

/** What the list shows: the tracks, with a heading before what was played, what is playing and what comes next. */
sealed interface QueueRow {
    val key: String

    data class Heading(
        val section: QueueSection,
    ) : QueueRow {
        override val key: String get() = "section:$section"
    }

    data class Track(
        val item: QueueItemUi,
    ) : QueueRow {
        override val key: String get() = item.id
    }
}

internal fun queueRows(
    items: List<QueueItemUi>,
    isFiltered: Boolean,
): List<QueueRow> {
    val current = items.indexOfFirst { it.isCurrent }
    // Search results are scattered over the queue, so "next up" would mean nothing among them.
    if (isFiltered || current < 0) return items.map { QueueRow.Track(it) }
    return buildList(items.size + QueueSection.entries.size) {
        items.forEachIndexed { index, item ->
            when (index) {
                current -> add(QueueRow.Heading(QueueSection.NowPlaying))
                current + 1 -> add(QueueRow.Heading(QueueSection.NextUp))
                0 -> add(QueueRow.Heading(QueueSection.Played))
            }
            add(QueueRow.Track(item))
        }
    }
}

data class QueueContentUiState(
    val filterQuery: String = "",
    val rows: List<QueueRow> = emptyList(),
    /** Tracks in [rows]. */
    val shownCount: Int = 0,
    /** Where the list opens: what played before stays above, a scroll away. */
    val nowPlayingRow: Int = 0,
    val loadedCount: Int = 0,
    val totalCount: Int? = null,
    val hasMore: Boolean = false,
    val isLoadingMore: Boolean = false,
    val isFiltered: Boolean = false,
    /** Guests cannot reorder/remove/clear the shared jam queue. */
    val isReadOnly: Boolean = false,
    val isJamHost: Boolean = false,
    val participants: List<JamParticipant> = emptyList(),
    val canSaveAsPlaylist: Boolean = false,
    val hasStreamingTracks: Boolean = false,
    val hasLocalTracks: Boolean = false,
    val showSaveQueueDialog: Boolean = false,
    val trackPathForLocalPlaylistPicker: String? = null,
    val localPlaylists: List<LocalPlaylist> = emptyList(),
)

class PlayerQueueContentViewModel(
    private val audioPlayerQueue: AudioPlayerQueue,
    private val jamRoomService: JamRoomService,
    private val libraryRepository: LibraryRepository,
    private val localPlaylistRepository: LocalPlaylistRepository,
    private val navigationCommands: NavigationCommands,
    private val trackActions: TrackActionHandler,
) : ViewModel(),
    QueueActions {
    private val queueVisibilityFlow = MutableStateFlow(false)
    private val queueFilterFlow = MutableStateFlow("")
    private val reorderBuffer = MutableStateFlow<List<QueueItemUi>?>(null)
    private val showSaveQueueFlow = MutableStateFlow(false)
    private val localPickerTrackPathFlow = MutableStateFlow<String?>(null)
    private val playlistFormController =
        PlaylistFormController(
            viewModelScope,
            Logger.withTag("PlayerQueueContentViewModel"),
        )
    val saveQueueFormState: StateFlow<PlaylistFormUiState> = playlistFormController.uiState
    private var moveFromOriginal: Int? = null
    private var moveToDisplay: Int? = null

    val isQueueVisible: StateFlow<Boolean> = queueVisibilityFlow.asStateFlow()

    private val computedItems: StateFlow<List<QueueItemUi>> =
        combine(
            audioPlayerQueue.queueFlow,
            audioPlayerQueue.currentQueueEntryFlow,
            jamRoomService.participants,
        ) { queue, currentEntry, participants ->
            val currentIndex =
                if (currentEntry != null) {
                    queue.indexOfFirst { it.matchesCurrent(currentEntry) }
                } else {
                    -1
                }
            queue.mapIndexed { index, entry ->
                val title: String
                val subtitle: String
                val durationMs: Long
                val streamingTrack: MetadataTrack?
                val localTrackPath: String?

                when (entry) {
                    is QueueEntry.StreamingTrack -> {
                        title = entry.track.title
                        subtitle = entry.track.artists.joinToString(", ") { it.name }
                        durationMs = entry.track.durationMs
                        streamingTrack = entry.track
                        localTrackPath = null
                    }

                    is QueueEntry.LocalTrack -> {
                        title = entry.name
                        subtitle = entry.artists.joinToString(", ")
                        durationMs = entry.duration
                        streamingTrack = null
                        localTrackPath = entry.url
                    }
                }

                val addedByParticipant = participants.firstOrNull { it.id == entry.addedBy }

                QueueItemUi(
                    id = "${entry.url}@$index",
                    title = title,
                    subtitle = subtitle,
                    durationLabel = durationMs.toDurationLabel(),
                    isCurrent = index == currentIndex,
                    artwork = entry.artworkModel,
                    originalIndex = index,
                    addedByParticipant = addedByParticipant,
                    streamingTrack = streamingTrack,
                    localTrackPath = localTrackPath,
                )
            }
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList(),
        )

    private val pickerStateFlow =
        combine(
            showSaveQueueFlow,
            localPickerTrackPathFlow,
            localPlaylistRepository.playlistsFlow,
            ::QueuePickerState,
        )

    private data class QueuePickerState(
        val showSave: Boolean,
        val localPath: String?,
        val localPlaylists: List<LocalPlaylist>,
    )

    val queueContentUiState: StateFlow<QueueContentUiState> =
        combine(
            computedItems,
            reorderBuffer,
            queueFilterFlow,
            combine(jamRoomService.role, audioPlayerQueue.lazyQueueProgressFlow, ::Pair),
            combine(jamRoomService.participants, pickerStateFlow, ::Pair),
        ) { items, buffer, filterQuery, (role, lazyProgress), (participants, picker) ->
            val normalizedFilter = filterQuery.trim().lowercase()
            val isFiltered = normalizedFilter.isNotBlank()
            val filtered =
                if (isFiltered) {
                    items.filter { item ->
                        item.title.lowercase().contains(normalizedFilter) ||
                            item.subtitle.lowercase().contains(normalizedFilter) ||
                            item.addedByParticipant
                                ?.displayName
                                ?.lowercase()
                                ?.contains(normalizedFilter) == true
                    }
                } else {
                    items
                }
            val hasStreaming = items.any { it.streamingTrack != null }
            val hasLocal = items.any { it.localTrackPath != null }
            val shown = buffer ?: filtered
            val rows = queueRows(shown, isFiltered)
            QueueContentUiState(
                filterQuery = filterQuery,
                rows = rows,
                shownCount = shown.size,
                nowPlayingRow = rows.indexOfFirst { (it as? QueueRow.Heading)?.section == QueueSection.NowPlaying }.coerceAtLeast(0),
                loadedCount = items.size,
                totalCount = lazyProgress?.totalCount?.coerceAtLeast(items.size),
                hasMore = lazyProgress?.hasMore == true,
                isLoadingMore = lazyProgress?.isLoadingMore == true,
                isFiltered = isFiltered,
                isReadOnly = role == JamRole.Guest,
                isJamHost = role == JamRole.Host,
                participants = participants,
                canSaveAsPlaylist = items.isNotEmpty(),
                hasStreamingTracks = hasStreaming,
                hasLocalTracks = hasLocal,
                showSaveQueueDialog = picker.showSave,
                trackPathForLocalPlaylistPicker = picker.localPath,
                localPlaylists = picker.localPlaylists,
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = QueueContentUiState(),
        )

    override fun onQueueVisibleRangeChanged(lastVisibleRow: Int) {
        val lastTrack =
            queueContentUiState.value.rows
                .take(lastVisibleRow + 1)
                .count { it is QueueRow.Track } - 1
        if (lastTrack >= 0) audioPlayerQueue.requestMoreIfNeeded(lastTrack)
    }

    fun toggleQueueVisibility() {
        queueVisibilityFlow.update { !it }
    }

    fun setQueueVisibility(isVisible: Boolean) {
        queueVisibilityFlow.value = isVisible
    }

    override fun setQueueFilter(query: String) {
        queueFilterFlow.value = query
    }

    override fun playQueueItem(index: Int) {
        if (index < 0 || queueContentUiState.value.isReadOnly) return
        viewModelScope.launch {
            audioPlayerQueue.jumpTo(index)
        }
    }

    override fun removeQueueItem(index: Int) {
        if (index < 0 || queueContentUiState.value.isReadOnly) return
        viewModelScope.launch {
            val currentQueue = audioPlayerQueue.queueFlow.value
            if (index < currentQueue.size) {
                audioPlayerQueue.removeFromQueue(currentQueue[index])
            }
        }
    }

    fun moveQueueItem(
        fromIndex: Int,
        toIndex: Int,
    ) {
        if (fromIndex == toIndex || fromIndex < 0 || toIndex < 0) return
        if (queueContentUiState.value.isReadOnly) return
        viewModelScope.launch {
            audioPlayerQueue.move(fromIndex, toIndex)
        }
    }

    override fun clearQueue() = trackActions.clearQueue()

    override fun moveQueueItemNext(fromIndex: Int) {
        if (fromIndex < 0 || queueContentUiState.value.isReadOnly) return
        val queue = audioPlayerQueue.queueFlow.value
        val currentEntry = audioPlayerQueue.currentQueueEntryFlow.value ?: return
        val currentIndex = queue.indexOfFirst { it.matchesCurrent(currentEntry) }
        if (currentIndex < 0 || fromIndex == currentIndex) return
        val targetIndex = if (fromIndex < currentIndex) currentIndex else currentIndex + 1
        if (targetIndex in queue.indices && targetIndex != fromIndex) {
            moveQueueItem(fromIndex, targetIndex)
        }
    }

    override fun downloadTrack(track: MetadataTrack) = trackActions.handle(track, TrackOptionsAction.Download)

    override fun goToAlbum(albumId: String) {
        val normalized = albumId.trim().removePrefix("spotify:album:")
        if (normalized.isBlank()) return
        setQueueVisibility(false)
        navigationCommands.navigateTo(Routes.Album(normalized))
    }

    override fun goToArtist(artistId: String) {
        val normalized = artistId.trim().removePrefix("spotify:artist:")
        if (normalized.isBlank()) return
        setQueueVisibility(false)
        navigationCommands.navigateTo(Routes.Artist(normalized))
    }

    override fun shareTrack(track: MetadataTrack) = trackActions.handle(track, TrackOptionsAction.Share)

    /** Online tracks use the shell's playlist picker, on-device ones the picker in this list. */
    override fun openAddToPlaylist(item: QueueItemUi) {
        item.streamingTrack?.let { trackActions.requestAddToPlaylist(listOf(it)) }
        item.localTrackPath?.let { localPickerTrackPathFlow.value = it }
    }

    fun dismissAddToPlaylist() {
        localPickerTrackPathFlow.value = null
    }

    fun addTrackToLocalPlaylist(playlistId: String) {
        val path = localPickerTrackPathFlow.value ?: return
        localPickerTrackPathFlow.value = null
        viewModelScope.launch {
            localPlaylistRepository.addTracks(playlistId, listOf(path))
        }
    }

    override fun openSaveQueueDialog() {
        playlistFormController.show()
        showSaveQueueFlow.value = true
    }

    fun dismissSaveQueueDialog() {
        playlistFormController.dismiss()
        showSaveQueueFlow.value = false
    }

    fun onSaveQueueImagePicked(file: PlatformFile) {
        playlistFormController.onImagePicked(file)
    }

    fun saveQueueAsPlaylist(data: PlaylistFormData) {
        val entries = audioPlayerQueue.queueFlow.value
        if (entries.isEmpty()) return
        val coverBase64 = playlistFormController.uiState.value.pickedImageBase64 ?: data.imageBase64
        playlistFormController.submit(onSuccess = { showSaveQueueFlow.value = false }) {
            when (data.source) {
                PlaylistFormSource.Local -> {
                    val localPaths = entries.filterIsInstance<QueueEntry.LocalTrack>().map { it.url }
                    localPlaylistRepository.create(
                        name = data.name,
                        description = data.description.ifBlank { null },
                        coverBase64 = coverBase64.ifBlank { null },
                        trackPaths = localPaths,
                    )
                }

                PlaylistFormSource.Online -> {
                    val trackIds = entries.filterIsInstance<QueueEntry.StreamingTrack>().map { it.track.id }
                    val created =
                        libraryRepository.createPlaylist(
                            name = data.name,
                            description = data.description.ifBlank { null },
                            isPublic = data.isPublic,
                            isCollaborating = data.isCollaborating,
                            imageBase64 = coverBase64,
                            trackIds = emptyList(),
                        )
                    if (created != null && trackIds.isNotEmpty()) {
                        trackIds.chunked(100).forEach { chunk ->
                            libraryRepository.addTracksToPlaylist(created.id, chunk)
                        }
                    }
                }
            }
        }
    }

    // ---------- Jam participant moderation (host only) ----------

    fun kickParticipant(participantId: String) {
        if (!queueContentUiState.value.isJamHost) return
        viewModelScope.launch { jamRoomService.kickParticipant(participantId) }
    }

    fun banParticipant(participantId: String) {
        if (!queueContentUiState.value.isJamHost) return
        viewModelScope.launch { jamRoomService.banParticipant(participantId) }
    }

    /** Removes every queue item that the given participant suggested. */
    fun removeParticipantTracks(participantId: String) {
        if (!queueContentUiState.value.isJamHost) return
        viewModelScope.launch {
            val entries = audioPlayerQueue.queueFlow.value.filter { it.addedBy == participantId }
            entries.forEach { audioPlayerQueue.removeFromQueue(it) }
        }
    }

    override fun onDragStart() {
        if (reorderBuffer.value != null) return
        if (queueContentUiState.value.isReadOnly) return
        reorderBuffer.value = queueContentUiState.value.rows.mapNotNull { (it as? QueueRow.Track)?.item }
    }

    /** Moves by row key: the headings between the tracks have positions in the list but not in the queue. */
    override fun onMove(
        fromKey: Any,
        toKey: Any,
    ) {
        if (queueContentUiState.value.run { isReadOnly || isFiltered }) return
        val buffer = reorderBuffer.value ?: return
        val from = buffer.indexOfFirst { it.id == fromKey }
        val to = buffer.indexOfFirst { it.id == toKey }
        if (from == to || from < 0 || to < 0) return
        val item = buffer[from]
        val newList =
            buffer.toMutableList().apply {
                removeAt(from)
                add(to, item)
            }
        reorderBuffer.value = newList
        moveFromOriginal = item.originalIndex
        moveToDisplay = to
    }

    override fun onDragStop() {
        val fromOriginal = moveFromOriginal
        val toDisplay = moveToDisplay
        if (fromOriginal != null && toDisplay != null) {
            moveQueueItem(fromOriginal, toDisplay)
        }
        moveFromOriginal = null
        moveToDisplay = null
        reorderBuffer.value = null
    }
}

private fun QueueEntry.matchesCurrent(current: QueueEntry): Boolean {
    return when {
        this is QueueEntry.StreamingTrack && current is QueueEntry.StreamingTrack -> {
            this.track.id == current.track.id
        }

        this is QueueEntry.LocalTrack && current is QueueEntry.LocalTrack -> {
            this.url == current.url && this.name == current.name
        }

        else -> {
            false
        }
    }
}

private fun Long.toDurationLabel(): String {
    val totalSeconds = (this / 1000).coerceAtLeast(0)
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "$minutes:${seconds.toString().padStart(2, '0')}"
}
