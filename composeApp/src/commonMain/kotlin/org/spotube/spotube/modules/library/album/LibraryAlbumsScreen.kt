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

package org.spotube.spotube.modules.library.album

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel
import org.spotube.spotube.core.ui.component.AlbumCard
import org.spotube.spotube.core.ui.component.LocalAlbumCard
import org.spotube.spotube.core.ui.component.cards.PlayableCard
import org.spotube.spotube.modules.library.LibraryTab
import org.spotube.spotube.modules.library.LibraryTabEvents
import org.spotube.spotube.modules.library.LibraryTabView
import org.spotube.spotube.modules.library.LibraryViewMode
import spotube.composeapp.generated.resources.*

@Composable
fun LibraryAlbumsScreen(
    modifier: Modifier = Modifier,
    viewMode: LibraryViewMode = LibraryViewMode.Grid,
    viewModel: LibraryAlbumsViewModel = koinViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LibraryTabView(
        tab = LibraryTab.Albums,
        state = state,
        viewMode = viewMode,
        events =
            remember(viewModel) {
                LibraryTabEvents(
                    onItemsVisible = viewModel::onItemsVisible,
                    onLoadMore = viewModel::loadMore,
                    onRetry = viewModel::refresh,
                    onOpenPlugins = viewModel::openPlugins,
                    onClearFilter = viewModel::clearFilter,
                )
            },
        card = { entry, isRow ->
            when (entry) {
                is LibraryAlbumEntry.Online -> AlbumCard(entry.album, Modifier.fillMaxWidth(), listMode = isRow)
                is LibraryAlbumEntry.Local -> LocalAlbumCard(entry.album, Modifier.fillMaxWidth(), listMode = isRow)
            }
        },
        skeleton = { isRow ->
            PlayableCard(
                stringResource(Res.string.media_preview_title),
                stringResource(Res.string.media_preview_subtitle),
                modifier = Modifier.fillMaxWidth(),
                listMode = isRow,
            )
        },
        modifier = modifier,
    )
}
