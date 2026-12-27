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

import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import kotlinx.coroutines.flow.distinctUntilChanged
import org.spotube.spotube.core.ui.component.verticalScrollbar
import org.spotube.spotube.core.ui.misc.SkeletonTree
import org.spotube.spotube.core.ui.misc.itemsWithUniqueKeys
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.DiscoverSlots
import org.spotube.spotube.modules.shell.LocalAppShellBottomInset

/**
 * Only reports viewport geometry. The owning ViewModel decides when to load another page.
 *
 * @param order changes when the items are sorted or filtered differently, which starts again from the top
 * @param notice a line above everything
 * @param header an item before the others, as large as them
 * @param footer a line after the items
 */
@Composable
internal fun <T> LibraryMediaCollection(
    items: List<T>,
    itemKey: (T) -> String,
    viewMode: LibraryViewMode,
    onViewportChanged: (Int?, Int) -> Unit,
    itemContent: @Composable (T, Boolean) -> Unit,
    skeleton: @Composable (Boolean) -> Unit,
    loading: Boolean = false,
    loadingMore: Boolean = false,
    order: Any? = null,
    notice: (@Composable () -> Unit)? = null,
    header: (@Composable (Boolean) -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val look = AppComponents.slot(DiscoverSlots.LibraryCollection)[AppState.Default]
    val gridState = rememberLazyGridState()
    val listState = rememberLazyListState()
    val reportViewport by rememberUpdatedState(onViewportChanged)
    val padding = PaddingValues(top = look.verticalPadding, bottom = LocalAppShellBottomInset.current + look.verticalPadding)
    LaunchedEffect(viewMode, gridState, listState) {
        val positions =
            if (viewMode == LibraryViewMode.List) {
                snapshotFlow {
                    listState.layoutInfo.let { it.visibleItemsInfo.lastOrNull()?.index to it.totalItemsCount }
                }
            } else {
                snapshotFlow {
                    gridState.layoutInfo.let { it.visibleItemsInfo.lastOrNull()?.index to it.totalItemsCount }
                }
            }
        positions.distinctUntilChanged().collect { (last, total) -> reportViewport(last, total) }
    }
    // A lazy list holds on to its first visible item, so what is sorted in above it would push it out of sight.
    KeepAtTop(listState, order, items, { listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0 }) {
        listState.requestScrollToItem(0)
    }
    KeepAtTop(gridState, order, items, { gridState.firstVisibleItemIndex == 0 && gridState.firstVisibleItemScrollOffset == 0 }) {
        gridState.requestScrollToItem(0)
    }
    if (viewMode == LibraryViewMode.List) {
        LazyColumn(
            modifier.fillMaxSize().verticalScrollbar(listState),
            state = listState,
            contentPadding = padding,
            verticalArrangement = Arrangement.spacedBy(look.listSpacing),
        ) {
            if (notice != null) item(key = "library_notice") { notice() }
            if (header != null) item(key = "library_header") { header(true) }
            if (loading) {
                items(SKELETONS) { SkeletonTree(true) { skeleton(true) } }
            } else {
                itemsWithUniqueKeys(items, id = itemKey, keyPrefix = "media:") { itemContent(it, true) }
                if (loadingMore) items(MORE_SKELETONS) { SkeletonTree(true) { skeleton(true) } }
                if (footer != null) item(key = "library_footer") { footer() }
            }
        }
    } else {
        LazyVerticalGrid(
            GridCells.Adaptive(look.minCellSize),
            modifier.fillMaxSize().verticalScrollbar(gridState),
            state = gridState,
            contentPadding = padding,
            horizontalArrangement = Arrangement.spacedBy(look.gridSpacing),
            verticalArrangement = Arrangement.spacedBy(look.gridSpacing),
        ) {
            if (notice != null) item(key = "library_notice", span = { GridItemSpan(maxLineSpan) }) { notice() }
            if (header != null) item(key = "library_header") { header(false) }
            if (loading) {
                items(SKELETONS) { SkeletonTree(true) { skeleton(false) } }
            } else {
                itemsWithUniqueKeys(items, id = itemKey, keyPrefix = "media:") { itemContent(it, false) }
                if (loadingMore) items(MORE_SKELETONS) { SkeletonTree(true) { skeleton(false) } }
                if (footer != null) item(key = "library_footer", span = { GridItemSpan(maxLineSpan) }) { footer() }
            }
        }
    }
}

/** Stays at the top while [items] change above it, and goes back there when [order] changes. */
@Composable
private fun KeepAtTop(
    state: ScrollableState,
    order: Any?,
    items: List<*>,
    isAtTop: () -> Boolean,
    scrollToTop: () -> Unit,
) {
    val last = remember(state) { arrayOf(order, items) }
    if (last[0] != order || last[1] !== items) {
        val changedOrder = last[0] != order
        last[0] = order
        last[1] = items
        if (Snapshot.withoutReadObservation { changedOrder || isAtTop() }) scrollToTop()
    }
}

private const val SKELETONS = 8
private const val MORE_SKELETONS = 4
