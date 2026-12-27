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

package org.spotube.spotube.modules.library

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composeunstyled.currentWindowWidthBreakpoint
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import org.spotube.millennium.adaptive.WindowBreakpoints
import org.spotube.spotube.core.ui.component.ApplicationMainBar
import org.spotube.spotube.core.ui.misc.MeasuredPage
import org.spotube.spotube.core.ui.misc.PageWidth
import org.spotube.spotube.core.ui.misc.currentPageWidth
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.DiscoverSlots
import org.spotube.spotube.getPlatform
import org.spotube.spotube.isDesktop
import org.spotube.spotube.modules.downloads.DownloadsScreen
import org.spotube.spotube.modules.home.TabStrip
import org.spotube.spotube.modules.library.album.LibraryAlbumsScreen
import org.spotube.spotube.modules.library.artist.LibraryArtistsScreen
import org.spotube.spotube.modules.library.local_tracks.BrowserFileActionButtons
import org.spotube.spotube.modules.library.local_tracks.BrowserFileActionLabel
import org.spotube.spotube.modules.library.local_tracks.LibraryLocalTracksScreen
import org.spotube.spotube.modules.library.local_tracks.LibraryLocalTracksViewModel
import org.spotube.spotube.modules.library.playlist.LibraryPlaylistsScreen
import org.spotube.spotube.modules.shell.AppShellViewModel
import org.spotube.spotube.modules.shell.LocalAppShellViewModel

@Composable
fun LibraryScreen(libraryState: LibraryState = koinInject()) = MeasuredPage { LibraryPage(libraryState) }

@Composable
private fun LibraryPage(libraryState: LibraryState) {
    val state by libraryState.uiState.collectAsStateWithLifecycle()
    val isCompact = currentPageWidth() != PageWidth.Expanded
    val expandedDesktop = getPlatform().isDesktop() && !isCompact
    val compactDesktop = getPlatform().isDesktop() && isCompact
    // Rows on phones. A desktop page doesn't switch when a panel is docked next to it.
    val prefersRows = currentPageWidth() == PageWidth.Compact && !getPlatform().isDesktop()
    val viewMode = state.viewModeOverride ?: defaultLibraryViewMode(prefersRows)
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    if (state.currentTab == LibraryTab.Downloads && !isCompact) {
        DownloadsScreen(
            headerInAppBar = true,
            topContent = { LibraryTabs(state.currentTab, libraryState::onTabSelected) },
        )
        return
    }

    val localTracksViewModel = if (state.currentTab == LibraryTab.LocalTracks) koinViewModel<LibraryLocalTracksViewModel>() else null
    val localTracksState = localTracksViewModel?.state?.collectAsStateWithLifecycle()?.value
    val fileActionsInAppBar = !isCompact && localTracksViewModel != null
    val contextualFileActions =
        if (fileActionsInAppBar) {
            localTracksState?.takeIf { it.hasFileActions }
        } else {
            null
        }
    // An open folder takes over the whole screen on phones, mini player included. That is about the window, not the page.
    val inCompactLocalFolder =
        currentWindowWidthBreakpoint() isBelow WindowBreakpoints.Expanded &&
            state.currentTab == LibraryTab.LocalTracks &&
            localTracksState?.breadcrumb?.isNotEmpty() == true
    val appShellViewModel = LocalAppShellViewModel.current ?: koinViewModel<AppShellViewModel>()
    DisposableEffect(inCompactLocalFolder) {
        appShellViewModel.setCompactPlayerHidden(inCompactLocalFolder)
        onDispose { appShellViewModel.setCompactPlayerHidden(false) }
    }

    Column(Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = !inCompactLocalFolder,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(Modifier.fillMaxWidth()) {
                ApplicationMainBar(
                    backButton = false,
                    title = {
                        if (contextualFileActions != null && (expandedDesktop || !state.searchMode)) {
                            BrowserFileActionLabel(contextualFileActions)
                        } else {
                            LibraryToolbarTitle(state, expandedDesktop, compactDesktop)
                        }
                    },
                    actions = {
                        if (contextualFileActions != null) {
                            BrowserFileActionButtons(contextualFileActions, requireNotNull(localTracksViewModel), inAppBar = true)
                        }
                        LibraryToolbarActions(
                            state = state,
                            expandedDesktop = expandedDesktop,
                            onOpenSearch = libraryState::openSearch,
                            onCloseSearch = {
                                focusManager.clearFocus()
                                keyboard?.hide()
                                libraryState.closeSearch()
                            },
                            onCreatePlaylist = libraryState::showCreatePlaylist,
                            onImportPlaylist = libraryState::requestImportPlaylist,
                            onExportPlaylists = libraryState::requestBulkExportPlaylists,
                            onFilterSource = { libraryState.setSourceFilter(state.currentTab, it) },
                            onSort = { libraryState.setSort(state.currentTab, it) },
                            onRefresh = libraryState::refreshLocalTracks,
                            onToggleView = { libraryState.toggleViewMode(prefersRows) },
                            viewMode = viewMode,
                            compactDesktop = compactDesktop,
                            narrowField = contextualFileActions != null,
                        )
                    },
                )
                LibraryTabs(state.currentTab, libraryState::onTabSelected)
            }
        }
        val tabStateHolder = rememberSaveableStateHolder()
        val look = AppComponents.slot(DiscoverSlots.LibraryCollection)[AppState.Default]
        Column(Modifier.weight(1f).padding(horizontal = look.horizontalPadding)) {
            tabStateHolder.SaveableStateProvider(state.currentTab) {
                when (state.currentTab) {
                    // Not guarded: on-device playlists/albums/artists work without a plugin; the
                    // screens show a notice when online content is unavailable.
                    LibraryTab.Playlists -> {
                        LibraryPlaylistsScreen(
                            showCreatePlaylist = state.showCreatePlaylist,
                            viewMode = viewMode,
                        )
                    }

                    LibraryTab.Albums -> {
                        LibraryAlbumsScreen(viewMode = viewMode)
                    }

                    LibraryTab.Artists -> {
                        LibraryArtistsScreen(viewMode = viewMode)
                    }

                    LibraryTab.LocalTracks -> {
                        LibraryLocalTracksScreen(
                            viewModel = requireNotNull(localTracksViewModel),
                            fileActionsInAppBar = fileActionsInAppBar,
                            topBarHidden = inCompactLocalFolder,
                        )
                    }

                    LibraryTab.Downloads -> {
                        DownloadsScreen()
                    }
                }
            }
        }
    }
}

/** The only way to the other tabs, so it is there at every width. */
@Composable
internal fun LibraryTabs(
    current: LibraryTab,
    onTabSelected: (LibraryTab) -> Unit,
) {
    val look = AppComponents.slot(DiscoverSlots.LibraryCollection)[AppState.Default]
    TabStrip(
        tabs = LibraryTab.entries,
        isSelected = { it == current },
        label = { stringResource(it.titleResource) },
        onSelect = onTabSelected,
        padding = look.tabsPadding,
        spacing = look.tabsSpacing,
    )
}
