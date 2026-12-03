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
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationResult
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationStrategy
import org.spotube.plugin_interfaces.plugin_apis.metadata.playlist.MetadataPlaylist
import org.spotube.spotube.core.di.injectLogger
import org.spotube.spotube.modules.library.LibraryRepository
import org.spotube.spotube.modules.library.LibrarySourceFilter
import org.spotube.spotube.modules.library.LibraryState
import org.spotube.spotube.modules.library.LibraryTab
import org.spotube.spotube.modules.library.local.LocalPlaylist
import org.spotube.spotube.modules.library.local.LocalPlaylistRepository
import org.spotube.spotube.modules.library.local.reencodeLocalCoverBase64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import io.github.vinceglb.filekit.PlatformFile
import org.koin.core.component.KoinComponent
import org.spotube.spotube.core.i18n.getString
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.common_unknown_error

/** One row of the merged Playlists tab: a plugin (online) playlist or a user-created local one. */
sealed interface LibraryPlaylistEntry {
    val id: String
    val title: String

    data class Online(val playlist: MetadataPlaylist) : LibraryPlaylistEntry {
        override val id: String get() = playlist.id
        override val title: String get() = playlist.title
    }

    data class Local(val playlist: LocalPlaylist) : LibraryPlaylistEntry {
        override val id: String get() = playlist.id
        override val title: String get() = playlist.name
    }
}

sealed interface LibraryPlaylistsState {
    data object Loading : LibraryPlaylistsState

    data class Data(
        val query: String,
        val sourceFilter: LibrarySourceFilter,
        val onlineAvailable: Boolean,
        val items: List<LibraryPlaylistEntry>,
        val loading: Boolean,
        val loadingMore: Boolean,
        val onlineError: String?,
        val showLikedTracks: Boolean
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
    query: String
): List<LibraryPlaylistEntry> {
    val online = if (onlineAvailable && sourceFilter != LibrarySourceFilter.Local) {
        onlineItems
            .filter { playlistMatchesQuery(it.title, it.description, query) }
            .map { LibraryPlaylistEntry.Online(it) }
    } else {
        emptyList()
    }
    val local = if (sourceFilter != LibrarySourceFilter.Online) {
        localItems
            .filter { playlistMatchesQuery(it.name, it.description, query) }
            .map { LibraryPlaylistEntry.Local(it) }
    } else {
        emptyList()
    }
    return online + local
}

private fun playlistMatchesQuery(title: String, description: String?, query: String): Boolean =
    query.isBlank() || title.contains(query, ignoreCase = true) ||
        (description?.contains(query, ignoreCase = true) == true)

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryPlaylistsViewModel(
    private val repository: LibraryRepository,
    private val libraryState: LibraryState,
    private val localPlaylistRepository: LocalPlaylistRepository
) : ViewModel(), KoinComponent {
    private val logger by injectLogger<LibraryPlaylistsViewModel>()

    private val playlists = LibraryPlaylistLoader(
        scope = viewModelScope,
        savedPlaylists = repository::savedPlaylists,
        errorMessage = { error ->
            logger.e(error) { "Failed to load online playlists" }
            error.message ?: getString(Res.string.common_unknown_error)
        }
    )

    val uiState: StateFlow<LibraryPlaylistsState> = playlists.uiState(
        libraryState.queryFlow(LibraryTab.Playlists),
        libraryState.sourceFilterFlow(LibraryTab.Playlists),
        localPlaylistRepository.playlistsFlow
    ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryPlaylistsState.Loading)

    init {
        viewModelScope.launch {
            val account = repository.pluginManager.selectedMetadataPlugin.flatMapLatest { plugin ->
                plugin?.loggedInFlow?.map { loggedIn -> plugin.takeIf { loggedIn } } ?: flowOf(null)
            }
            combine(account, repository.playlistRevision) { plugin, revision -> plugin to revision }
                .collect { (plugin, _) -> playlists.loadInitial(onlineAvailable = plugin != null) }
        }
    }
    fun onQueryChange(query: String) {
        libraryState.setQuery(LibraryTab.Playlists, query)
    }

    fun onItemsVisible(lastVisibleIndex: Int?, totalItems: Int) {
        if (lastVisibleIndex != null && totalItems > 0 && lastVisibleIndex >= totalItems - 4) {
            // While the tab shows local playlists only, hidden online items must not page in
            // (and flash load-more skeletons under the local list).
            val current = uiState.value as? LibraryPlaylistsState.Data ?: return
            if (current.sourceFilter == LibrarySourceFilter.Local) return
            playlists.loadMore()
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
            PlaylistFormSource.Local -> playlistForm.submit(onSuccess = libraryState::dismissCreatePlaylist) {
                localPlaylistRepository.create(
                    name = data.name,
                    description = data.description.ifBlank { null },
                    // The form already shrinks picked images; re-encoding still guarantees the cap.
                    coverBase64 = data.imageBase64.takeIf { it.isNotBlank() }?.let {
                        reencodeLocalCoverBase64(it)
                    }
                )
            }

            PlaylistFormSource.Online -> playlistForm.submit(onSuccess = libraryState::dismissCreatePlaylist) {
                repository.createPlaylist(
                    name = data.name,
                    description = data.description.ifBlank { null },
                    isPublic = data.isPublic,
                    isCollaborating = data.isCollaborating,
                    imageBase64 = data.imageBase64,
                    trackIds = emptyList()
                )
            }
        }
    }

    fun refresh() = playlists.retry()
}

/** Online requests have their own state. Combining it with the local flow never waits for a request. */
internal class LibraryPlaylistLoader(
    private val scope: CoroutineScope,
    private val savedPlaylists: suspend (PaginationStrategy?) -> PaginationResult<MetadataPlaylist>?,
    private val errorMessage: suspend (Exception) -> String
) {
    private data class OnlineState(
        val available: Boolean = false,
        val items: List<MetadataPlaylist> = emptyList(),
        val nextPage: PaginationStrategy? = null,
        val loading: Boolean = false,
        val error: String? = null
    )

    private val online = MutableStateFlow(OnlineState())
    private var request: Job? = null

    fun uiState(
        query: Flow<String>,
        filter: Flow<LibrarySourceFilter>,
        local: Flow<List<LocalPlaylist>>
    ): Flow<LibraryPlaylistsState> = combine(online, query, filter, local) { remote, text, source, playlists ->
        val includeOnline = remote.available && source != LibrarySourceFilter.Local
        val items = mergedPlaylistItems(remote.items, playlists, source, remote.available, text)
        val loading = includeOnline && remote.loading
        LibraryPlaylistsState.Data(
            query = text,
            sourceFilter = source,
            onlineAvailable = remote.available,
            items = items,
            loading = loading && items.isEmpty(),
            loadingMore = loading && items.isNotEmpty(),
            onlineError = remote.error.takeIf { includeOnline },
            showLikedTracks = includeOnline && (remote.error == null || remote.items.isNotEmpty())
        )
    }

    fun loadInitial(onlineAvailable: Boolean) {
        request?.cancel()
        val initial = OnlineState(available = onlineAvailable)
        if (onlineAvailable) load(initial, null) else online.value = initial
    }

    fun loadMore() {
        val current = online.value
        val page = current.nextPage ?: return
        if (current.loading || current.error != null) return
        load(current, page)
    }

    fun retry() {
        val current = online.value
        if (current.error == null) return
        load(current, current.nextPage)
    }

    private fun load(previous: OnlineState, page: PaginationStrategy?) {
        online.value = previous.copy(loading = true, error = null)
        request = scope.launch {
            try {
                val result = savedPlaylists(page)
                ensureActive()
                online.value = previous.copy(
                    items = previous.items + result?.items.orEmpty(),
                    nextPage = result?.nextPagination,
                    loading = false,
                    error = null
                )
            } catch (error: Exception) {
                ensureActive()
                val message = errorMessage(error)
                ensureActive()
                online.value = previous.copy(loading = false, error = message)
            }
        }
    }
}
