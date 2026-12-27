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

import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.composeunstyled.AnchorAlignment
import com.composeunstyled.Text
import compose.icons.FeatherIcons
import compose.icons.feathericons.Download
import compose.icons.feathericons.Grid
import compose.icons.feathericons.List
import compose.icons.feathericons.Upload
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.composables.MillenniumButton
import org.spotube.millennium.composables.MillenniumButtonStyle
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.millennium.composables.MillenniumTextField
import org.spotube.spotube.core.ui.component.AdaptiveDropdownBottomSheet
import org.spotube.spotube.core.ui.component.AdaptiveMenuItem
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.DiscoverSlots
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.Iconsax3DotsMore
import org.spotube.spotube.resources.iconsax.IconsaxAddSquare
import org.spotube.spotube.resources.iconsax.IconsaxCloseSquare
import org.spotube.spotube.resources.iconsax.IconsaxFilterSearch
import org.spotube.spotube.resources.iconsax.IconsaxGlobe
import org.spotube.spotube.resources.iconsax.IconsaxMusic
import org.spotube.spotube.resources.iconsax.IconsaxMusicLibrary
import org.spotube.spotube.resources.iconsax.IconsaxRefreshRight
import org.spotube.spotube.resources.iconsax.IconsaxSearchBroken
import org.spotube.spotube.resources.iconsax.IconsaxSort
import spotube.composeapp.generated.resources.*

@Composable
internal fun LibraryToolbarTitle(
    state: LibraryToolbarUiState,
    expandedDesktop: Boolean,
    compactDesktop: Boolean = false,
) {
    if (!expandedDesktop && state.searchMode) {
        LibraryFilterField(
            state.searchState,
            state.currentTab.filterPlaceholder,
            Modifier.fillMaxWidth(),
            autoFocus = true,
        )
    } else if (!expandedDesktop) {
        Text(
            stringResource(if (compactDesktop) Res.string.library_toolbar_compact_title else Res.string.library_screen_title),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun RowScope.LibraryToolbarActions(
    state: LibraryToolbarUiState,
    expandedDesktop: Boolean,
    onOpenSearch: () -> Unit,
    onCloseSearch: () -> Unit,
    onCreatePlaylist: () -> Unit,
    onRefresh: () -> Unit,
    onImportPlaylist: () -> Unit = {},
    onExportPlaylists: () -> Unit = {},
    onFilterSource: (LibrarySourceFilter) -> Unit = {},
    onSort: (LibrarySort) -> Unit = {},
    onToggleView: () -> Unit = {},
    viewMode: LibraryViewMode = state.viewModeOverride ?: defaultLibraryViewMode(!expandedDesktop),
    compactDesktop: Boolean = false,
    /** Other actions share the bar. */
    narrowField: Boolean = false,
) {
    val look = AppComponents.slot(DiscoverSlots.LibraryToolbar)[AppState.Default]
    val action = Modifier.size(if (compactDesktop) look.narrowActionSize else look.actionSize)
    if (!expandedDesktop && state.searchMode) {
        QuietAction(Iconsax.IconsaxCloseSquare, Res.string.library_action_close_search, onCloseSearch, action)
        return
    }
    if (state.canFilter) {
        if (expandedDesktop) {
            LibraryFilterField(
                state.searchState,
                state.currentTab.filterPlaceholder,
                Modifier.width(if (narrowField) look.narrowFieldWidth else look.fieldWidth),
            )
        } else {
            QuietAction(Iconsax.IconsaxSearchBroken, Res.string.library_action_search, onOpenSearch, action)
        }
    }
    if (state.canFilterSource) SourceFilterMenu(state, onFilterSource, action, expandedDesktop)
    if (state.sorts.isNotEmpty()) SortMenu(state, onSort, viewMode, onToggleView, action, expandedDesktop)
    // Without the room for one more button, the view is chosen in the sort menu.
    if (state.canChangeView && (expandedDesktop || state.sorts.isEmpty())) {
        QuietAction(
            if (viewMode == LibraryViewMode.List) FeatherIcons.Grid else FeatherIcons.List,
            if (viewMode == LibraryViewMode.List) Res.string.library_action_grid_view else Res.string.library_action_list_view,
            onToggleView,
            action,
        )
    }
    if (state.canCreatePlaylist) {
        QuietAction(Iconsax.IconsaxAddSquare, Res.string.library_action_create_playlist, onCreatePlaylist, action)
        AdaptiveDropdownBottomSheet(
            items =
                listOf(
                    AdaptiveMenuItem(FeatherIcons.Upload, stringResource(Res.string.playlist_transfer_import_action), onImportPlaylist),
                    AdaptiveMenuItem(FeatherIcons.Download, stringResource(Res.string.playlist_transfer_bulk_export_action), onExportPlaylists),
                ),
            menuMinWidth = look.menuMinWidth,
            alignment = AnchorAlignment.End,
            trigger = { open -> QuietAction(Iconsax.Iconsax3DotsMore, Res.string.library_more_actions, open, action) },
        )
    }
    if (state.canRefresh) {
        QuietAction(Iconsax.IconsaxRefreshRight, Res.string.library_action_refresh_local_tracks, onRefresh, action, loading = state.isRefreshing)
    }
}

@Composable
private fun SourceFilterMenu(
    state: LibraryToolbarUiState,
    onSelect: (LibrarySourceFilter) -> Unit,
    action: Modifier,
    expandedDesktop: Boolean,
) = ToolbarMenu(
    icon = Iconsax.IconsaxFilterSearch,
    description = stringResource(Res.string.library_filter_source_content_description),
    label = stringResource(state.sourceFilter.labelResource),
    isActive = state.sourceFilter != LibrarySourceFilter.All,
    showLabel = expandedDesktop,
    items =
        LibrarySourceFilter.entries.map { filter ->
            AdaptiveMenuItem(
                icon =
                    when (filter) {
                        LibrarySourceFilter.All -> Iconsax.IconsaxMusic
                        LibrarySourceFilter.Online -> Iconsax.IconsaxGlobe
                        LibrarySourceFilter.Local -> Iconsax.IconsaxMusicLibrary
                    },
                label = stringResource(filter.labelResource),
                selected = state.sourceFilter == filter,
                onClick = { onSelect(filter) },
            )
        },
    action = action,
)

@Composable
private fun SortMenu(
    state: LibraryToolbarUiState,
    onSort: (LibrarySort) -> Unit,
    viewMode: LibraryViewMode,
    onToggleView: () -> Unit,
    action: Modifier,
    expandedDesktop: Boolean,
) {
    val sorts =
        state.sorts.map { sort ->
            AdaptiveMenuItem(
                label = stringResource(sort.label(state.currentTab)),
                subtitle = if (sort == LibrarySort.Default) stringResource(Res.string.library_sort_default_description) else null,
                selected = state.sort == sort,
                onClick = { onSort(sort) },
            )
        }
    val view =
        AdaptiveMenuItem(
            icon = if (viewMode == LibraryViewMode.List) FeatherIcons.Grid else FeatherIcons.List,
            label = stringResource(if (viewMode == LibraryViewMode.List) Res.string.library_view_grid else Res.string.library_view_list),
            dividerBefore = true,
            onClick = onToggleView,
        )
    val withView = !expandedDesktop && state.canChangeView
    ToolbarMenu(
        icon = Iconsax.IconsaxSort,
        description = stringResource(if (withView) Res.string.library_sort_and_view_action else Res.string.library_sort_action),
        label = stringResource(state.sort.label(state.currentTab)),
        isActive = state.sort != LibrarySort.Default,
        showLabel = expandedDesktop,
        items = if (withView) sorts + view else sorts,
        action = action,
    )
}

/** A menu that shows its choice where there is room, and is an icon where there isn't. */
@Composable
private fun ToolbarMenu(
    icon: ImageVector,
    description: String,
    label: String,
    /** Something else than the default is chosen. */
    isActive: Boolean,
    showLabel: Boolean,
    items: List<AdaptiveMenuItem>,
    action: Modifier,
) {
    val look = AppComponents.slot(DiscoverSlots.LibraryToolbar)[AppState.Default]
    AdaptiveDropdownBottomSheet(
        items = items,
        menuMinWidth = look.menuMinWidth,
        alignment = AnchorAlignment.End,
        trigger = { open ->
            if (showLabel) {
                MillenniumButton(
                    onClick = open,
                    modifier = Modifier.padding(vertical = look.controlSpacing).semantics { contentDescription = "$description: $label" },
                    minSize = DpSize(0.dp, look.controlHeight),
                    padding = look.menuPadding,
                    style = MillenniumButtonStyle.Secondary,
                ) {
                    AppIcon(icon, null, modifier = Modifier.size(look.menuIconSize))
                    Text(label, maxLines = 1)
                }
            } else {
                MillenniumIconButton(
                    icon = icon,
                    contentDescription = "$description: $label",
                    onClick = open,
                    modifier = action,
                    style = if (isActive) MillenniumIconButtonStyle.Secondary else MillenniumIconButtonStyle.Quiet,
                )
            }
        },
    )
}

@Composable
private fun QuietAction(
    icon: ImageVector,
    description: StringResource,
    onClick: () -> Unit,
    modifier: Modifier,
    loading: Boolean = false,
) = MillenniumIconButton(
    icon = icon,
    contentDescription = stringResource(description),
    onClick = onClick,
    loading = loading,
    modifier = modifier,
    style = MillenniumIconButtonStyle.Quiet,
)

@Composable
private fun LibraryFilterField(
    state: TextFieldState,
    placeholder: StringResource,
    modifier: Modifier,
    autoFocus: Boolean = false,
) {
    val look = AppComponents.slot(DiscoverSlots.LibraryToolbar)[AppState.Default]
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(autoFocus) {
        if (autoFocus) focusRequester.requestFocus()
    }
    MillenniumTextField(
        state = state,
        placeholder = stringResource(placeholder),
        minimumHeight = look.controlHeight,
        contentPadding = look.fieldPadding,
        modifier = modifier.padding(vertical = look.controlSpacing).focusRequester(focusRequester),
    )
}
