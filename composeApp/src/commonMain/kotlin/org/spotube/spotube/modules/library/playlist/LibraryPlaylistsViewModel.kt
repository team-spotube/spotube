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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationStrategy
import org.spotube.plugin_interfaces.plugin_apis.metadata.playlist.MetadataPlaylist
import org.spotube.spotube.core.di.injectLogger
import org.spotube.spotube.core.i18n.getString
import org.spotube.spotube.modules.library.LibraryRepository
import org.spotube.spotube.modules.library.LibrarySourceFilter
import org.spotube.spotube.modules.library.LibraryState
import org.spotube.spotube.modules.library.LibraryTab
import org.spotube.spotube.modules.library.local.LocalPlaylist
import org.spotube.spotube.modules.library.local.LocalPlaylistRepository
import org.spotube.spotube.modules.library.local.reencodeLocalCoverBase64
import org.spotube.spotube.modules.library.playlist.transfer.ParsedImportItem
import org.spotube.spotube.modules.library.playlist.transfer.PlaylistBulkExportDialogState
import org.spotube.spotube.modules.library.playlist.transfer.PlaylistBulkImportDialogState
import org.spotube.spotube.modules.library.playlist.transfer.PlaylistFileTooLargeException
import org.spotube.spotube.modules.library.playlist.transfer.PlaylistImportDialogState
import org.spotube.spotube.modules.library.playlist.transfer.PlaylistTransferFormat
import org.spotube.spotube.modules.library.playlist.transfer.PlaylistTransferService
import org.spotube.spotube.modules.shell.SnackbarMessage
import spotube.composeapp.generated.resources.*

/** One row of the merged Playlists tab: a plugin (online) playlist or a user-created local one. */
sealed interface LibraryPlaylistEntry {
    val id: String
    val title: String

    data class Online(
        val playlist: MetadataPlaylist,
    ) : LibraryPlaylistEntry {
        override val id: String get() = playlist.id
        override val title: String get() = playlist.title
    }

    data class Local(
        val playlist: LocalPlaylist,
    ) : LibraryPlaylistEntry {
        override val id: String get() = playlist.id
        override val title: String get() = playlist.name
    }
}

sealed interface LibraryPlaylistsState {
    data object Loading : LibraryPlaylistsState

    sealed interface Data : LibraryPlaylistsState {
        val query: String
        val onlineItems: List<MetadataPlaylist>
        val localItems: List<LocalPlaylist>
        val sourceFilter: LibrarySourceFilter
        val onlineAvailable: Boolean
        val nextPagination: PaginationStrategy?
        val items: List<LibraryPlaylistEntry>

        data class Loaded(
            override val query: String = "",
            override val onlineItems: List<MetadataPlaylist> = emptyList(),
            override val localItems: List<LocalPlaylist> = emptyList(),
            override val sourceFilter: LibrarySourceFilter = LibrarySourceFilter.All,
            override val onlineAvailable: Boolean = true,
            override val nextPagination: PaginationStrategy? = null,
        ) : Data {
            override val items: List<LibraryPlaylistEntry> =
                mergedPlaylistItems(
                    onlineItems,
                    localItems,
                    sourceFilter,
                    onlineAvailable,
                    query,
                )

            fun toLoadingMore(): LoadingMore =
                LoadingMore(
                    query = query,
                    onlineItems = onlineItems,
                    localItems = localItems,
                    sourceFilter = sourceFilter,
                    onlineAvailable = onlineAvailable,
                    nextPagination = nextPagination,
                )
        }

        data class LoadingMore(
            override val query: String = "",
            override val onlineItems: List<MetadataPlaylist> = emptyList(),
            override val localItems: List<LocalPlaylist> = emptyList(),
            override val sourceFilter: LibrarySourceFilter = LibrarySourceFilter.All,
            override val onlineAvailable: Boolean = true,
            override val nextPagination: PaginationStrategy? = null,
        ) : Data {
            override val items: List<LibraryPlaylistEntry> =
                mergedPlaylistItems(
                    onlineItems,
                    localItems,
                    sourceFilter,
                    onlineAvailable,
                    query,
                )
        }
    }

    data class Error(
        val message: String,
    ) : LibraryPlaylistsState
}

/**
 * The merged Playlists-tab list: online items first, then local ones, honoring the tab's source
 * filter and search query. Online items disappear while the plugin/account is unavailable.
 */
private fun mergedPlaylistItems(
    onlineItems: List<MetadataPlaylist>,
    localItems: List<LocalPlaylist>,
    sourceFilter: LibrarySourceFilter,
    onlineAvailable: Boolean,
    query: String,
): List<LibraryPlaylistEntry> {
    val online =
        if (onlineAvailable && sourceFilter != LibrarySourceFilter.Local) {
            onlineItems
                .filter { playlistMatchesQuery(it.title, it.description, query) }
                .map { LibraryPlaylistEntry.Online(it) }
        } else {
            emptyList()
        }
    val local =
        if (sourceFilter != LibrarySourceFilter.Online) {
            localItems
                .filter { playlistMatchesQuery(it.name, it.description, query) }
                .map { LibraryPlaylistEntry.Local(it) }
        } else {
            emptyList()
        }
    return online + local
}

private fun playlistMatchesQuery(
    title: String,
    description: String?,
    query: String,
): Boolean =
    query.isBlank() || title.contains(query, ignoreCase = true) ||
        (description?.contains(query, ignoreCase = true) == true)

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryPlaylistsViewModel(
    private val repository: LibraryRepository,
    private val libraryState: LibraryState,
    private val localPlaylistRepository: LocalPlaylistRepository,
    private val playlistTransferService: PlaylistTransferService,
) : ViewModel(),
    KoinComponent {
    private val logger by injectLogger<LibraryPlaylistsViewModel>()

    private val loadState = MutableStateFlow<LibraryPlaylistsState>(LibraryPlaylistsState.Loading)

    /** False while no metadata plugin is selected or it isn't logged in; drives the sign-in hint. */
    private val onlineAvailable = MutableStateFlow(false)

    private val _importDialogState = MutableStateFlow<PlaylistImportDialogState?>(null)
    val importDialogState: StateFlow<PlaylistImportDialogState?> = _importDialogState.asStateFlow()

    private val _bulkImportDialogState = MutableStateFlow<PlaylistBulkImportDialogState?>(null)
    val bulkImportDialogState: StateFlow<PlaylistBulkImportDialogState?> = _bulkImportDialogState.asStateFlow()

    private val _bulkExportDialogState = MutableStateFlow<PlaylistBulkExportDialogState?>(null)
    val bulkExportDialogState: StateFlow<PlaylistBulkExportDialogState?> = _bulkExportDialogState.asStateFlow()

    private val _toastMessages = Channel<SnackbarMessage>(Channel.BUFFERED)
    val toastMessages = _toastMessages.receiveAsFlow()

    val uiState: StateFlow<LibraryPlaylistsState> =
        combine(
            loadState,
            libraryState.queryFlow(LibraryTab.Playlists),
            libraryState.sourceFilterFlow(LibraryTab.Playlists),
            localPlaylistRepository.playlistsFlow,
            onlineAvailable,
        ) { state, query, sourceFilter, localPlaylists, online ->
            when (state) {
                is LibraryPlaylistsState.Data.Loaded -> {
                    state.copy(
                        query = query,
                        localItems = localPlaylists,
                        sourceFilter = sourceFilter,
                        onlineAvailable = online,
                    )
                }

                is LibraryPlaylistsState.Data.LoadingMore -> {
                    state.copy(
                        query = query,
                        localItems = localPlaylists,
                        sourceFilter = sourceFilter,
                        onlineAvailable = online,
                    )
                }

                else -> {
                    state
                }
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryPlaylistsState.Loading)

    init {
        viewModelScope.launch {
            combine(
                repository.pluginManager.selectedMetadataPlugin
                    // Emits false with no plugin selected or while logged out instead of never
                    // emitting: the tab is no longer plugin-guarded and must never hang on Loading.
                    .flatMapLatest { plugin -> plugin?.loggedInFlow ?: flowOf(false) }
                    .distinctUntilChanged(),
                repository.playlistChanges,
            ) { _, _ -> }.collect {
                onlineAvailable.value = repository.pluginManager.selectedMetadataPlugin.value
                    ?.loggedInFlow
                    ?.value == true
                loadInitialData()
            }
        }
    }

    private suspend fun loadInitialData() =
        runCatching {
            loadState.value = LibraryPlaylistsState.Loading
            // null (no plugin/logged out) still lands in Data with empty online items.
            val result = repository.savedPlaylists()
            loadState.value =
                LibraryPlaylistsState.Data.Loaded(
                    onlineItems = result?.items ?: emptyList(),
                    nextPagination = result?.nextPagination,
                )
        }.onFailure { e ->
            logger.e(e) { "Failed to load playlists" }
            loadState.value = LibraryPlaylistsState.Error(e.message ?: getString(Res.string.common_unknown_error))
        }

    suspend fun loadMoreData() =
        runCatching {
            val currentState = loadState.value
            if (currentState is LibraryPlaylistsState.Data.Loaded && currentState.nextPagination != null) {
                loadState.value = currentState.toLoadingMore()
                val result = repository.savedPlaylists(currentState.nextPagination)
                loadState.value =
                    LibraryPlaylistsState.Data.Loaded(
                        onlineItems = currentState.onlineItems + (result?.items ?: emptyList()),
                        nextPagination = result?.nextPagination,
                    )
            }
        }.onFailure { e ->
            logger.e(e) { "Failed to load more playlists" }
            loadState.value = LibraryPlaylistsState.Error(e.message ?: getString(Res.string.common_unknown_error))
        }

    fun onQueryChange(query: String) {
        libraryState.setQuery(LibraryTab.Playlists, query)
    }

    fun onItemsVisible(
        lastVisibleIndex: Int?,
        totalItems: Int,
    ) {
        if (lastVisibleIndex != null && totalItems > 0 && lastVisibleIndex >= totalItems - 4) {
            // While the tab shows local playlists only, hidden online items must not page in
            // (and flash load-more skeletons under the local list).
            val current = uiState.value as? LibraryPlaylistsState.Data ?: return
            if (current.sourceFilter == LibrarySourceFilter.Local) return
            viewModelScope.launch { loadMoreData() }
        }
    }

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
                    repository.invalidateCaches()
                    loadInitialData()
                }
            }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            repository.invalidateCaches()
            loadInitialData()
        }
    }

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
                    if (item.format != PlaylistTransferFormat.M3U8 && onlineAvailable.value) {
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
                    if (!allM3u8 && onlineAvailable.value) {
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
                    loadInitialData()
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
        val entries = (uiState.value as? LibraryPlaylistsState.Data)?.items.orEmpty()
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
                    if (format != PlaylistTransferFormat.M3U8 && onlineAvailable.value) {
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
                        loadInitialData()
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
