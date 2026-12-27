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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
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
import org.spotube.spotube.core.ui.component.ApplicationMainBar
import org.spotube.spotube.core.ui.component.ErrorDisplay
import org.spotube.spotube.core.ui.component.cards.MediaEmptyState
import org.spotube.spotube.core.ui.component.cards.PlayableCard
import org.spotube.spotube.core.ui.component.verticalScrollbar
import org.spotube.spotube.core.ui.misc.SkeletonTree
import org.spotube.spotube.core.ui.misc.itemsWithUniqueKeys
import org.spotube.spotube.core.ui.theming.appBackground
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.DiscoverSlots
import org.spotube.spotube.modules.shell.LocalAppShellBottomInset
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxMusic
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.browse_section_empty
import spotube.composeapp.generated.resources.media_preview_subtitle
import spotube.composeapp.generated.resources.media_preview_title

@Composable
fun BrowseSectionScreen(viewModel: BrowseSectionViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().appBackground()) {
        ApplicationMainBar(title = { Text(state.title, maxLines = 1, overflow = TextOverflow.Ellipsis) })
        BrowseSectionContent(state, viewModel::load, viewModel::loadMore, viewModel::onItemsVisible)
    }
}

@Composable
internal fun BrowseSectionContent(
    state: BrowseSectionUiState,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
    onItemsVisible: (Int?, Int) -> Unit,
    card: @Composable (MetadataBrowseItem, Modifier) -> Unit = { item, modifier -> BrowseItemCard(item, modifier) }
) {
    when {
        state.error != null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            ErrorDisplay(state.error, onRetry)
        }
        !state.isLoading && state.items.isEmpty() ->
            MediaEmptyState(Iconsax.IconsaxMusic, stringResource(Res.string.browse_section_empty))
        else -> BrowseGrid(
            items = state.items,
            isLoading = state.isLoading,
            isLoadingMore = state.isLoadingMore,
            loadMoreFailed = state.loadMoreFailed,
            onLoadMore = onLoadMore,
            onItemsVisible = onItemsVisible,
            card = card)
    }
}

/** A page of cards that loads on as it is scrolled. */
@Composable
internal fun BrowseGrid(
    items: List<MetadataBrowseItem>,
    isLoading: Boolean,
    isLoadingMore: Boolean,
    loadMoreFailed: Boolean,
    onLoadMore: () -> Unit,
    onItemsVisible: (Int?, Int) -> Unit,
    card: @Composable (MetadataBrowseItem, Modifier) -> Unit
) {
    val look = AppComponents.slot(DiscoverSlots.BrowseGrid)[AppState.Default]
    val gridState = rememberLazyGridState()
    val report by rememberUpdatedState(onItemsVisible)
    LaunchedEffect(gridState) {
        snapshotFlow { gridState.layoutInfo.let { it.visibleItemsInfo.lastOrNull()?.index to it.totalItemsCount } }
            .distinctUntilChanged()
            .collect { (last, total) -> report(last, total) }
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(look.minCellSize),
        state = gridState,
        modifier = Modifier.fillMaxSize().verticalScrollbar(gridState),
        contentPadding = PaddingValues(
            start = look.padding, end = look.padding, top = look.padding,
            bottom = look.padding + LocalAppShellBottomInset.current),
        horizontalArrangement = Arrangement.spacedBy(look.spacing),
        verticalArrangement = Arrangement.spacedBy(look.spacing)
    ) {
        if (isLoading) {
            items(SKELETONS) { CardSkeleton() }
        } else {
            itemsWithUniqueKeys(items, id = { it.key }) { card(it, Modifier.fillMaxWidth()) }
            if (isLoadingMore) items(SKELETONS / 2) { CardSkeleton() }
            if (loadMoreFailed) {
                item(key = "retry", span = { GridItemSpan(maxLineSpan) }) { LoadMoreFailed(onLoadMore) }
            }
        }
    }
}

@Composable
internal fun CardSkeleton(modifier: Modifier = Modifier.fillMaxWidth()) {
    SkeletonTree(true) {
        PlayableCard(
            title = stringResource(Res.string.media_preview_title),
            subtitle = stringResource(Res.string.media_preview_subtitle),
            modifier = modifier)
    }
}

private const val SKELETONS = 12
