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

package org.spotube.spotube.modules.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import com.composeunstyled.Text
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.millennium.theme.millenniumSurface
import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseGenre
import org.spotube.spotube.core.ui.component.cards.MediaEmptyState
import org.spotube.spotube.core.ui.component.verticalScrollbar
import org.spotube.spotube.core.ui.misc.itemsWithUniqueKeys
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.DiscoverSlots
import org.spotube.spotube.modules.home.RecentGrid
import org.spotube.spotube.modules.home.SectionTitle
import org.spotube.spotube.modules.shell.LocalAppShellBottomInset
import org.spotube.spotube.resources.iconsax.FluentDismiss
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxSearch
import org.spotube.spotube.resources.iconsax.InconsaxClock
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.search_categories_title
import spotube.composeapp.generated.resources.search_landing_message
import spotube.composeapp.generated.resources.search_landing_title
import spotube.composeapp.generated.resources.search_recent_clear
import spotube.composeapp.generated.resources.search_recent_clear_description
import spotube.composeapp.generated.resources.search_recent_remove
import spotube.composeapp.generated.resources.search_recent_title

/** Search before anything is typed: a way back into old searches, and something to browse. */
@Composable
internal fun SearchLanding(
    state: SearchContent.Landing,
    events: SearchEvents,
) {
    if (state.recentSearches.isEmpty() && state.categories.isEmpty() && state.recentlyPlayed.isEmpty()) {
        MediaEmptyState(
            Iconsax.IconsaxSearch,
            stringResource(Res.string.search_landing_title),
            description = stringResource(Res.string.search_landing_message),
        )
        return
    }
    val page = AppComponents.slot(DiscoverSlots.SearchPage)[AppState.Default]
    val tile = AppComponents.slot(DiscoverSlots.SearchCategory)[AppState.Default]
    val gridState = rememberLazyGridState()
    LazyVerticalGrid(
        columns = GridCells.Adaptive(tile.minWidth),
        state = gridState,
        modifier = Modifier.fillMaxSize().verticalScrollbar(gridState),
        contentPadding =
            PaddingValues(
                start = page.horizontalPadding,
                end = page.horizontalPadding,
                top = page.sectionSpacing / 2,
                bottom = page.sectionSpacing + LocalAppShellBottomInset.current,
            ),
        horizontalArrangement = Arrangement.spacedBy(tile.spacing),
        verticalArrangement = Arrangement.spacedBy(tile.spacing),
    ) {
        if (state.recentSearches.isNotEmpty()) {
            fullRow("recent-title") {
                SectionTitle(
                    title = stringResource(Res.string.search_recent_title),
                    modifier = Modifier.widthIn(max = page.fieldMaxWidth),
                    padding = PaddingValues(),
                    onAction = events.onClearRecentSearches,
                    actionLabel = stringResource(Res.string.search_recent_clear),
                    actionDescription = stringResource(Res.string.search_recent_clear_description),
                )
            }
            fullRow("recent") {
                Column(Modifier.widthIn(max = page.fieldMaxWidth)) {
                    for (search in state.recentSearches) {
                        RecentSearchRow(search, { events.onRecentSearchClick(search) }, { events.onRemoveRecentSearch(search) })
                    }
                }
            }
        }
        if (state.categories.isNotEmpty()) {
            fullRow("categories-title") {
                SectionTitle(
                    title = stringResource(Res.string.search_categories_title),
                    modifier = Modifier.padding(top = page.sectionSpacing / 2),
                    padding = PaddingValues(),
                )
            }
            itemsWithUniqueKeys(state.categories, id = { it.id }, keyPrefix = "category:") {
                CategoryTile(it, { events.onOpenCategory(it) })
            }
        }
        if (state.recentlyPlayed.isNotEmpty()) {
            fullRow("played") {
                RecentGrid(
                    state.recentlyPlayed,
                    events.onOpenRecentPlay,
                    events.onToggleRecentPlay,
                    Modifier.padding(top = page.sectionSpacing / 2),
                    padding = PaddingValues(),
                )
            }
        }
    }
}

private fun LazyGridScope.fullRow(
    key: String,
    content: @Composable () -> Unit,
) = item(key = key, span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.fillMaxWidth()) { content() } }

@Composable
private fun RecentSearchRow(
    search: String,
    onClick: () -> Unit,
    onRemove: () -> Unit,
) {
    val look = AppComponents.slot(DiscoverSlots.RecentSearchRow)[AppState.Default]
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = look.height)
            .clip(look.shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(look.padding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(look.spacing),
    ) {
        AppIcon(Iconsax.InconsaxClock, null, modifier = Modifier.size(look.iconSize), tint = look.iconTint)
        Text(
            search,
            style = look.textStyle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        MillenniumIconButton(
            onClick = onRemove,
            style = MillenniumIconButtonStyle.Quiet,
            size = DpSize(look.removeSize, look.removeSize),
        ) {
            AppIcon(
                Iconsax.FluentDismiss,
                stringResource(Res.string.search_recent_remove, search),
                modifier = Modifier.size(look.removeIconSize),
                tint = look.removeTint,
            )
        }
    }
}

@Composable
private fun CategoryTile(
    genre: MetadataBrowseGenre,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val look = AppComponents.slot(DiscoverSlots.SearchCategory)[interaction.appState()]
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = look.height)
            .millenniumSurface(
                background = look.background,
                shape = look.shape,
                borderColor = look.borderColor,
                borderWidth = look.borderWidth,
            ).clip(look.shape)
            .clickable(interaction, indication = null, role = Role.Button, onClick = onClick)
            .padding(look.padding),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(genre.name, style = look.textStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** The state to look a slot up with; focus only counts when it came from the keyboard. */
@Composable
internal fun MutableInteractionSource.appState(isSelected: Boolean = false): AppState {
    val hovered by collectIsHoveredAsState()
    val pressed by collectIsPressedAsState()
    val focused by collectIsFocusedAsState()
    return when {
        pressed -> AppState.Pressed
        focused && LocalInputModeManager.current.inputMode == InputMode.Keyboard -> AppState.Focused
        hovered -> AppState.Hovered
        isSelected -> AppState.Selected
        else -> AppState.Default
    }
}
