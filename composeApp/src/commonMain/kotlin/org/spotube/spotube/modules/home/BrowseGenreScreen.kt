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

package org.spotube.spotube.modules.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composeunstyled.Text
import kotlinx.coroutines.flow.distinctUntilChanged
import org.jetbrains.compose.resources.stringResource
import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseItem
import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseSection
import org.spotube.spotube.core.ui.component.ApplicationMainBar
import org.spotube.spotube.core.ui.component.ErrorDisplay
import org.spotube.spotube.core.ui.component.cards.MediaEmptyState
import org.spotube.spotube.core.ui.component.verticalScrollbar
import org.spotube.spotube.core.ui.theming.appBackground
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.ScreensSlots
import org.spotube.spotube.modules.shell.LocalAppShellBottomInset
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxMusic
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.browse_section_empty

@Composable
fun BrowseGenreScreen(viewModel: BrowseGenreViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().appBackground()) {
        ApplicationMainBar(title = { Text(viewModel.title, maxLines = 1, overflow = TextOverflow.Ellipsis) })
        BrowseGenreContent(state, viewModel::retry, viewModel::loadMore, viewModel::onItemsVisible)
    }
}

@Composable
internal fun BrowseGenreContent(
    state: Paged<MetadataBrowseSection>,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
    onItemsVisible: (Int?, Int) -> Unit,
    card: @Composable (MetadataBrowseItem, Modifier) -> Unit = { item, modifier -> BrowseItemCard(item, modifier) },
) {
    if (state.error != null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { ErrorDisplay(state.error, onRetry) }
        return
    }
    if (!state.isLoading && state.items.isEmpty()) {
        MediaEmptyState(Iconsax.IconsaxMusic, stringResource(Res.string.browse_section_empty))
        return
    }
    val listState = rememberLazyListState()
    val report by rememberUpdatedState(onItemsVisible)
    LaunchedEffect(listState) {
        snapshotFlow {
            listState.layoutInfo.let { info ->
                val last = info.visibleItemsInfo.lastOrNull()?.takeIf { it.contentType != PLACEHOLDER_ITEM }
                last?.index to info.totalItemsCount
            }
        }.distinctUntilChanged()
            .collect { (last, total) -> report(last, total) }
    }
    val screen = AppComponents.slot(ScreensSlots.ScreenRoot)[AppState.Default]
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().verticalScrollbar(listState),
        contentPadding =
            PaddingValues(top = screen.topPadding, bottom = screen.bottomPadding + LocalAppShellBottomInset.current),
        verticalArrangement = Arrangement.spacedBy(screen.sectionSpacing),
    ) {
        if (state.isLoading) items(SKELETON_ROWS, contentType = { PLACEHOLDER_ITEM }) { RowSkeleton() }
        items(state.items.size, key = { it }) { index ->
            val section = state.items[index]
            CardRow(
                title = section.title,
                items = section.items,
                subtitle = section.description,
                card = card,
            )
        }
        if (state.isLoadingMore) item(key = "more", contentType = PLACEHOLDER_ITEM) { RowSkeleton() }
        if (state.loadMoreFailed) item(key = "more-failed") { LoadMoreFailed(onLoadMore) }
    }
}
