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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.composeunstyled.Text
import kotlinx.coroutines.flow.distinctUntilChanged
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.composables.MillenniumButton
import org.spotube.millennium.composables.MillenniumButtonStyle
import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseItem
import org.spotube.spotube.core.ui.component.cards.PlayableCard
import org.spotube.spotube.core.ui.component.verticalScrollbar
import org.spotube.spotube.core.ui.misc.SkeletonTree
import org.spotube.spotube.core.ui.misc.TextWithShimmer
import org.spotube.spotube.core.ui.misc.itemsWithUniqueKeys
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.DiscoverSlots
import org.spotube.spotube.core.ui.theming.engine.ScreensSlots
import org.spotube.spotube.modules.shell.LocalAppShellBottomInset
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.common_retry
import spotube.composeapp.generated.resources.home_load_more_failed
import spotube.composeapp.generated.resources.media_preview_subtitle
import spotube.composeapp.generated.resources.media_preview_title

/**
 * The `contentType` of skeletons. Items that replace as many skeletons change neither the count nor the last index,
 * so a list that watches those must tell the two apart, or it never asks for the next page.
 */
internal const val PLACEHOLDER_ITEM = "placeholder"

/** A page of cards that loads on as it is scrolled. */
@Composable
internal fun BrowseGrid(
    page: Paged<MetadataBrowseItem>,
    onLoadMore: () -> Unit,
    onItemsVisible: (Int?, Int) -> Unit,
    card: @Composable (MetadataBrowseItem, Modifier) -> Unit,
) {
    val look = AppComponents.slot(DiscoverSlots.BrowseGrid)[AppState.Default]
    val gridState = rememberLazyGridState()
    val report by rememberUpdatedState(onItemsVisible)
    LaunchedEffect(gridState) {
        snapshotFlow {
            gridState.layoutInfo.let { info ->
                val last = info.visibleItemsInfo.lastOrNull()?.takeIf { it.contentType != PLACEHOLDER_ITEM }
                last?.index to info.totalItemsCount
            }
        }.distinctUntilChanged()
            .collect { (last, total) -> report(last, total) }
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(look.minCellSize),
        state = gridState,
        modifier = Modifier.fillMaxSize().verticalScrollbar(gridState),
        contentPadding =
            PaddingValues(
                start = look.padding,
                end = look.padding,
                top = look.padding,
                bottom = look.padding + LocalAppShellBottomInset.current,
            ),
        horizontalArrangement = Arrangement.spacedBy(look.spacing),
        verticalArrangement = Arrangement.spacedBy(look.spacing),
    ) {
        if (page.isLoading && page.items.isEmpty()) {
            items(SKELETONS, contentType = { PLACEHOLDER_ITEM }) { CardSkeleton() }
        } else {
            itemsWithUniqueKeys(page.items, id = { it.key }) { card(it, Modifier.fillMaxWidth()) }
            if (page.isLoadingMore) items(SKELETONS / 2, contentType = { PLACEHOLDER_ITEM }) { CardSkeleton() }
            if (page.loadMoreFailed) {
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
            modifier = modifier,
        )
    }
}

private const val SKELETONS = 12

@Composable
internal fun RowSkeleton() {
    val header = AppComponents.slot(ScreensSlots.SectionHeader)[AppState.Default]
    SkeletonTree(true) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(header.spacing)) {
            Box(Modifier.padding(horizontal = header.horizontalPadding)) {
                TextWithShimmer(stringResource(Res.string.media_preview_title), style = header.titleStyle)
            }
            LazyRow(
                contentPadding = PaddingValues(horizontal = header.horizontalPadding),
                horizontalArrangement = Arrangement.spacedBy(header.itemSpacing),
                userScrollEnabled = false,
            ) {
                items(SKELETON_CARDS) { CardSkeleton(Modifier) }
            }
        }
    }
}

@Composable
internal fun LoadMoreFailed(onRetry: () -> Unit) = RetryLine(stringResource(Res.string.home_load_more_failed), onRetry)

/** A failure that only concerns part of a page: one line, and a way to try again. */
@Composable
internal fun RetryLine(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val look = AppComponents.slot(DiscoverSlots.BrowseGrid)[AppState.Default]
    Row(
        modifier.fillMaxWidth().padding(horizontal = look.padding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(look.statusSpacing, Alignment.CenterHorizontally),
    ) {
        Text(message, style = look.statusStyle)
        MillenniumButton(onClick = onRetry, style = MillenniumButtonStyle.Secondary) {
            Text(stringResource(Res.string.common_retry))
        }
    }
}

internal const val SKELETON_ROWS = 3
private const val SKELETON_CARDS = 8
