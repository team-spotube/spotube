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

package org.spotube.spotube.modules.library.playlist

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.name
import io.github.vinceglb.filekit.path
import io.github.vinceglb.filekit.readBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import org.spotube.plugin_interfaces.plugin_apis.metadata.playlist.MetadataPlaylist
import org.spotube.spotube.core.di.injectLogger
import org.spotube.spotube.core.history.ListeningHistoryRepository
import org.spotube.spotube.core.i18n.getString
import org.spotube.spotube.core.library.CollectionKind
import org.spotube.spotube.core.library.PinnedCollectionsRepository
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.modules.home.MetadataSource
import org.spotube.spotube.modules.library.LibraryEntry
import org.spotube.spotube.modules.library.LibraryRepository
import org.spotube.spotube.modules.library.LibraryState
import org.spotube.spotube.modules.library.LibraryTab
import org.spotube.spotube.modules.library.LibraryTabContent
import org.spotube.spotube.modules.library.LibraryTabState
import org.spotube.spotube.modules.library.local.LocalPlaylist
import org.spotube.spotube.modules.library.local.LocalPlaylistRepository
import org.spotube.spotube.modules.library.local.reencodeLocalCoverBase64
import org.spotube.spotube.modules.library.mapItems
import org.spotube.spotube.modules.library.playlist.transfer.ParsedImportItem
import org.spotube.spotube.modules.library.playlist.transfer.PlaylistBulkExportDialogState
import org.spotube.spotube.modules.library.playlist.transfer.PlaylistBulkImportDialogState
import org.spotube.spotube.modules.library.playlist.transfer.PlaylistFileTooLargeException
import org.spotube.spotube.modules.library.playlist.transfer.PlaylistImportDialogState
import org.spotube.spotube.modules.library.playlist.transfer.PlaylistTransferFormat
import org.spotube.spotube.modules.library.playlist.transfer.PlaylistTransferService
import org.spotube.spotube.modules.shell.SnackbarMessage
import spotube.composeapp.generated.resources.*

/** A playlist saved with the plugin, or one made on this device. */
sealed interface LibraryPlaylistEntry : LibraryEntry {
    val description: String?

    override fun matches(query: String) = title.contains(query, ignoreCase = true) || description?.contains(query, ignoreCase = true) == true

    data class Online(
        val playlist: MetadataPlaylist,
    ) : LibraryPlaylistEntry {
        override val id: String get() = playlist.id
        override val title: String get() = playlist.title
        override val description: String? get() = playlist.description
        override val isLocal: Boolean get() = false
        override val kind get() = CollectionKind.Playlist
    }

    data class Local(
        val playlist: LocalPlaylist,
    ) : LibraryPlaylistEntry {
        override val id: String get() = playlist.id
        override val title: String get() = playlist.name
        override val description: String? get() = playlist.description
        override val isLocal: Boolean get() = true
        override val kind get() = CollectionKind.LocalPlaylist
    }
}

class LibraryPlaylistsViewModel(
    private val repository: LibraryRepository,
    source: Flow<MetadataSource>,
    private val libraryState: LibraryState,
    private val localPlaylistRepository: LocalPlaylistRepository,
    private val playlistTransferService: PlaylistTransferService,
    history: ListeningHistoryRepository,
    pins: PinnedCollectionsRepository,
    private val navigation: NavigationCommands,
) : ViewModel(),
    KoinComponent {
    private val logger by injectLogger<LibraryPlaylistsViewModel>()

    private val content =
        LibraryTabContent<LibraryPlaylistEntry>(
            LibraryTab.Playlists,
            viewModelScope,
            libraryState,
            source,
            repository.playlistChanges,
            local = localPlaylistRepository.playlistsFlow.map { playlists -> playlists.map(LibraryPlaylistEntry::Local) },
            history = history.history,
            pins = pins.pins,
        ) { page -> repository.savedPlaylists(page)?.mapItems(LibraryPlaylistEntry::Online) }

    val uiState: StateFlow<LibraryTabState<LibraryPlaylistEntry>> = content.state

    private val _importDialogState = MutableStateFlow<PlaylistImportDialogState?>(null)
    val importDialogState: StateFlow<PlaylistImportDialogState?> = _importDialogState.asStateFlow()

    private val _bulkImportDialogState = MutableStateFlow<PlaylistBulkImportDialogState?>(null)
    val bulkImportDialogState: StateFlow<PlaylistBulkImportDialogState?> = _bulkImportDialogState.asStateFlow()

    private val _bulkExportDialogState = MutableStateFlow<PlaylistBulkExportDialogState?>(null)
    val bulkExportDialogState: StateFlow<PlaylistBulkExportDialogState?> = _bulkExportDialogState.asStateFlow()

    private val _toastMessages = Channel<SnackbarMessage>(Channel.BUFFERED)
    val toastMessages = _toastMessages.receiveAsFlow()

    fun onItemsVisible(
        lastVisibleIndex: Int?,
        totalItems: Int,
    ) = content.onItemsVisible(lastVisibleIndex, totalItems)

    fun loadMore() = content.loadMore()

    fun clearFilter() = libraryState.closeSearch()

    fun showCreatePlaylist() = libraryState.showCreatePlaylist()

    fun openPlugins() = navigation.navigateTo(Routes.Plugins)

    private val playlistForm = PlaylistFormController(viewModelScope, logger)
    val playlistFormState: StateFlow<PlaylistFormUiState> = playlistForm.uiState

    fun onPlaylistFormImagePicked(file: PlatformFile) = playlistForm.onImagePicked(file)

    fun dismissCreatePlaylist() {
        if (playlistFormState.value.isSubmitting) return
        playlistForm.dismiss()
        libraryState.dismissCreatePlaylist()
    }

    fun createPlaylist(data: PlaylistFormData) {
        when (data.source) {
            PlaylistFormSource.Local -> {
                playlistForm.submit(onSuccess = libraryState::dismissCreatePlaylist) {
                    localPlaylistRepository.create(
                        name = data.name,
                        description = data.description.ifBlank { null },
                        // The form already shrinks picked images; re-encoding still guarantees the cap.
                        coverBase64 =
                            data.imageBase64.takeIf { it.isNotBlank() }?.let {
                                reencodeLocalCoverBase64(it)
                            },
                    )
                }
            }

            PlaylistFormSource.Online -> {
                playlistForm.submit(onSuccess = libraryState::dismissCreatePlaylist) {
                    repository.createPlaylist(
                        name = data.name,
                        description = data.description.ifBlank { null },
                        isPublic = data.isPublic,
                        isCollaborating = data.isCollaborating,
                        imageBase64 = data.imageBase64,
                        trackIds = emptyList(),
                    )
                }
            }
        }
    }

    fun refresh() = repository.invalidateCaches()

    fun onImportFilesPicked(files: List<PlatformFile>) {
        if (files.isEmpty()) return
        if (files.size == 1) {
            onImportFilePicked(files.first())
            return
        }
        viewModelScope.launch {
            var tooLarge = false
            val parsedItems =
                files.mapNotNull { file ->
                    try {
                        val (format, parsed) = playlistTransferService.readAndParseImportFile(file)
                        if (parsed.tracks.isEmpty()) {
                            null
                        } else {
                            val sourceDir =
                                file.path
                                    .replace('\\', '/')
                                    .substringBeforeLast('/', "")
                                    .takeIf { it.isNotBlank() }
                            ParsedImportItem(format = format, playlist = parsed, sourceDir = sourceDir)
                        }
                    } catch (_: PlaylistFileTooLargeException) {
                        tooLarge = true
                        null
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logger.w(e) { "Failed to parse '${file.name}'" }
                        null
                    }
                }
            if (parsedItems.isEmpty()) {
                _toastMessages.trySend(
                    SnackbarMessage(
                        getString(
                            if (tooLarge) {
                                Res.string.playlist_transfer_file_too_large
                            } else {
                                Res.string.playlist_transfer_import_empty
                            },
                        ),
                    ),
                )
                return@launch
            }
            if (parsedItems.size == 1) {
                val item = parsedItems.first()
                val defaultDest =
                    if (item.format != PlaylistTransferFormat.M3U8 && uiState.value.isOnline) {
                        PlaylistFormSource.Online
                    } else {
                        PlaylistFormSource.Local
                    }
                _importDialogState.value =
                    PlaylistImportDialogState(
                        format = item.format,
                        playlist = item.playlist,
                        sourceDir = item.sourceDir,
                        editedName = item.playlist.title,
                        destination = defaultDest,
                    )
            } else {
                val allM3u8 = parsedItems.all { it.format == PlaylistTransferFormat.M3U8 }
                val defaultDest =
                    if (!allM3u8 && uiState.value.isOnline) {
                        PlaylistFormSource.Online
                    } else {
                        PlaylistFormSource.Local
                    }
                _bulkImportDialogState.value =
                    PlaylistBulkImportDialogState(
                        items = parsedItems,
                        destination = defaultDest,
                    )
            }
        }
    }

    fun updateBulkImportDestination(destination: PlaylistFormSource) {
        _bulkImportDialogState.update { it?.copy(destination = destination) }
    }

    fun dismissBulkImport() {
        if (_bulkImportDialogState.value?.isImporting == true) return
        _bulkImportDialogState.value = null
    }

    fun confirmBulkImport() {
        val current = _bulkImportDialogState.value ?: return
        if (current.isImporting || current.items.isEmpty()) return
        _bulkImportDialogState.update {
            it?.copy(isImporting = true, progressCompleted = 0, progressTotal = current.items.size)
        }
        viewModelScope.launch {
            runCatching {
                val result =
                    playlistTransferService.importPlaylists(
                        items = current.items,
                        destination = current.destination,
                        onProgress = { done, total ->
                            _bulkImportDialogState.update {
                                it?.copy(progressCompleted = done, progressTotal = total)
                            }
                        },
                    )
                if (current.destination == PlaylistFormSource.Online) {
                    repository.invalidateCaches()
                }
                result
            }.onSuccess { result ->
                _bulkImportDialogState.value = null
                _toastMessages.trySend(
                    SnackbarMessage(
                        getString(
                            Res.string.playlist_transfer_bulk_import_result,
                            result.importedPlaylists,
                            result.matchedTracks,
                            result.totalTracks,
                        ),
                    ),
                )
            }.onFailure { e ->
                logger.e(e) { "Failed bulk playlist import" }
                _bulkImportDialogState.update { it?.copy(isImporting = false) }
                _toastMessages.trySend(SnackbarMessage(getString(Res.string.playlist_transfer_import_failed), isError = true))
            }
        }
    }

    fun openBulkExport() {
        val entries = uiState.value.items
        if (entries.isEmpty()) return
        val hasOnlyLocal = entries.all { it is LibraryPlaylistEntry.Local }
        _bulkExportDialogState.value =
            PlaylistBulkExportDialogState(
                entries = entries,
                format = if (hasOnlyLocal) PlaylistTransferFormat.M3U8 else PlaylistTransferFormat.JSPF,
            )
    }

    fun toggleBulkExportPlaylist(id: String) {
        _bulkExportDialogState.update { state ->
            state?.copy(
                selectedIds = if (id in state.selectedIds) state.selectedIds - id else state.selectedIds + id,
            )
        }
    }

    fun toggleBulkExportAll() {
        _bulkExportDialogState.update { state ->
            if (state == null) return@update null
            val allSelected = state.selectedIds.size == state.entries.size
            state.copy(selectedIds = if (allSelected) emptySet() else state.entries.map { it.id }.toSet())
        }
    }

    fun updateBulkExportFormat(format: PlaylistTransferFormat) {
        _bulkExportDialogState.update { it?.copy(format = format) }
    }

    fun dismissBulkExport() {
        if (_bulkExportDialogState.value?.isExporting == true) return
        _bulkExportDialogState.value = null
    }

    fun exportSelectedPlaylistsToDirectory(directory: PlatformFile) {
        val current = _bulkExportDialogState.value ?: return
        if (current.isExporting) return
        val selected = current.entries.filter { it.id in current.selectedIds }
        if (selected.isEmpty()) return
        _bulkExportDialogState.update {
            it?.copy(isExporting = true, progressCompleted = 0, progressTotal = selected.size)
        }
        viewModelScope.launch {
            runCatching {
                playlistTransferService.exportPlaylistsToDirectory(
                    directory = directory,
                    entries = selected,
                    format = current.format,
                    onProgress = { done, total ->
                        _bulkExportDialogState.update {
                            it?.copy(progressCompleted = done, progressTotal = total)
                        }
                    },
                )
            }.onSuccess { result ->
                _bulkExportDialogState.value = null
                _toastMessages.trySend(
                    SnackbarMessage(
                        getString(
                            Res.string.playlist_transfer_bulk_export_result,
                            result.exportedCount,
                            result.totalCount,
                        ),
                    ),
                )
            }.onFailure { e ->
                logger.e(e) { "Failed bulk playlist export" }
                _bulkExportDialogState.update { it?.copy(isExporting = false) }
                _toastMessages.trySend(SnackbarMessage(getString(Res.string.playlist_transfer_export_failed), isError = true))
            }
        }
    }

    fun onImportFilePicked(file: PlatformFile) {
        viewModelScope.launch {
            try {
                val (format, parsed) = playlistTransferService.readAndParseImportFile(file)
                if (parsed.tracks.isEmpty()) {
                    _toastMessages.trySend(SnackbarMessage(getString(Res.string.playlist_transfer_import_empty)))
                    return@launch
                }
                val sourceDir =
                    file.path
                        .replace('\\', '/')
                        .substringBeforeLast('/', "")
                        .takeIf { it.isNotBlank() }
                val defaultDest =
                    if (format != PlaylistTransferFormat.M3U8 && uiState.value.isOnline) {
                        PlaylistFormSource.Online
                    } else {
                        PlaylistFormSource.Local
                    }
                _importDialogState.value =
                    PlaylistImportDialogState(
                        format = format,
                        playlist = parsed,
                        sourceDir = sourceDir,
                        editedName = parsed.title,
                        destination = defaultDest,
                    )
            } catch (_: PlaylistFileTooLargeException) {
                _toastMessages.trySend(SnackbarMessage(getString(Res.string.playlist_transfer_file_too_large)))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.e(e) { "Failed to parse imported playlist file" }
                _toastMessages.trySend(SnackbarMessage(getString(Res.string.playlist_transfer_import_failed), isError = true))
            }
        }
    }

    fun updateImportName(name: String) {
        _importDialogState.update { it?.copy(editedName = name) }
    }

    fun updateImportDestination(destination: PlaylistFormSource) {
        _importDialogState.update { it?.copy(destination = destination) }
    }

    fun dismissImport() {
        if (_importDialogState.value?.isImporting == true) return
        _importDialogState.value = null
    }

    fun confirmImport() {
        val current = _importDialogState.value ?: return
        if (current.isImporting || current.editedName.isBlank()) return
        _importDialogState.update { it?.copy(isImporting = true) }
        val playlistToImport = current.playlist.copy(title = current.editedName.trim())
        viewModelScope.launch {
            runCatching {
                when (current.destination) {
                    PlaylistFormSource.Local -> {
                        playlistTransferService.importAsLocalPlaylist(
                            playlist = playlistToImport,
                            sourceDir = current.sourceDir,
                        )
                    }

                    PlaylistFormSource.Online -> {
                        val res = playlistTransferService.importAsOnlinePlaylist(playlistToImport)
                        repository.invalidateCaches()
                        res
                    }
                }
            }.onSuccess { result ->
                _importDialogState.value = null
                _toastMessages.trySend(
                    SnackbarMessage(
                        getString(
                            Res.string.playlist_transfer_import_result,
                            result.playlistName,
                            result.matchedTracks,
                            result.totalTracks,
                        ),
                    ),
                )
            }.onFailure { e ->
                logger.e(e) { "Failed to import playlist" }
                _importDialogState.update { it?.copy(isImporting = false) }
                _toastMessages.trySend(SnackbarMessage(getString(Res.string.playlist_transfer_import_failed), isError = true))
            }
        }
    }
}
