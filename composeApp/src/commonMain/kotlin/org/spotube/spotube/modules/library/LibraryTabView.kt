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

@file:Suppress("MatchingDeclarationName")

package org.spotube.spotube.modules.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Pin
import com.composeunstyled.Text
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.composables.MillenniumButton
import org.spotube.millennium.composables.MillenniumButtonStyle
import org.spotube.millennium.theme.millenniumSurface
import org.spotube.spotube.core.ui.component.ErrorDisplay
import org.spotube.spotube.core.ui.component.cards.MediaEmptyState
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.DiscoverSlots
import org.spotube.spotube.modules.home.LoadMoreFailed
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxInformation
import org.spotube.spotube.resources.iconsax.IconsaxSearch
import spotube.composeapp.generated.resources.*

class LibraryTabEvents(
    val onItemsVisible: (Int?, Int) -> Unit = { _, _ -> },
    val onLoadMore: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onOpenPlugins: () -> Unit = {},
    val onClearFilter: () -> Unit = {},
    /** Null on tabs where nothing can be made. */
    val onCreate: (() -> Unit)? = null,
)

/** The Playlists, Albums or Artists tab under the toolbar. Cards are drawn as a row when their last argument is true. */
@Composable
internal fun <E : LibraryEntry> LibraryTabView(
    tab: LibraryTab,
    state: LibraryTabState<E>,
    viewMode: LibraryViewMode,
    events: LibraryTabEvents,
    card: @Composable (E, Boolean) -> Unit,
    skeleton: @Composable (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    likedTracks: (@Composable (Boolean) -> Unit)? = null,
) {
    val header = likedTracks.takeIf { state.showLikedTracks }
    val notice: (@Composable () -> Unit)? = state.notice?.let { notice -> { NoticeRow(tab, notice, events) } }
    when {
        state.error != null -> {
            Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                ErrorDisplay(errorMessage = state.error, onRetry = events.onRetry)
            }
        }

        state.isEmpty && header == null -> {
            Column(modifier.fillMaxSize()) {
                if (notice != null) {
                    val look = AppComponents.slot(DiscoverSlots.LibraryCollection)[AppState.Default]
                    Box(Modifier.padding(top = look.verticalPadding)) { notice() }
                }
                EmptyTab(tab, state, events, Modifier.weight(1f))
            }
        }

        else -> {
            LibraryMediaCollection(
                items = state.items,
                itemKey = { (if (it.isLocal) "local:" else "") + it.id },
                viewMode = viewMode,
                onViewportChanged = events.onItemsVisible,
                itemContent = { entry, isRow ->
                    if (state.isPinned(entry)) PinMarked { card(entry, isRow) } else card(entry, isRow)
                },
                skeleton = skeleton,
                loading = state.isLoading,
                loadingMore = state.isLoadingMore,
                order = Triple(state.sort, state.sourceFilter, state.query),
                notice = notice,
                header = header,
                footer =
                    when {
                        state.isEmpty -> ({ EmptyTab(tab, state, events) })
                        state.loadMoreFailed -> ({ LoadMoreFailed(events.onLoadMore) })
                        else -> null
                    },
                modifier = modifier,
            )
        }
    }
}

@Composable
private fun PinMarked(card: @Composable () -> Unit) {
    val look = AppComponents.slot(DiscoverSlots.PinMark)[AppState.Default]
    val description = stringResource(Res.string.sidebar_pinned)
    Box {
        card()
        Box(
            Modifier
                .padding(look.margin)
                .size(look.size)
                .background(look.background, look.shape)
                .semantics { contentDescription = description },
            contentAlignment = Alignment.Center,
        ) { AppIcon(Lucide.Pin, contentDescription = null, modifier = Modifier.size(look.iconSize), tint = look.iconTint) }
    }
}

@Composable
private fun EmptyTab(
    tab: LibraryTab,
    state: LibraryTabState<*>,
    events: LibraryTabEvents,
    modifier: Modifier = Modifier,
) {
    if (state.query.isNotEmpty()) {
        MediaEmptyState(
            Iconsax.IconsaxSearch,
            stringResource(tab.noResults, state.query),
            modifier,
            action = { SecondaryButton(Res.string.library_clear_filter, events.onClearFilter) },
        )
        return
    }
    val isLocal = state.sourceFilter == LibrarySourceFilter.Local
    MediaEmptyState(
        tab.icon,
        stringResource(if (isLocal) tab.emptyLocal else tab.empty),
        modifier,
        description = stringResource(if (isLocal && tab != LibraryTab.Playlists) Res.string.library_local_media_empty_hint else tab.emptyHint),
        action = events.onCreate?.let { create -> { SecondaryButton(Res.string.library_action_create_playlist, create) } },
    )
}

private val LibraryTab.empty: StringResource
    get() =
        when (this) {
            LibraryTab.Albums -> Res.string.library_albums_empty
            LibraryTab.Artists -> Res.string.library_artists_empty
            else -> Res.string.library_playlists_empty
        }

private val LibraryTab.emptyLocal: StringResource
    get() =
        when (this) {
            LibraryTab.Albums -> Res.string.library_albums_empty_local
            LibraryTab.Artists -> Res.string.library_artists_empty_local
            else -> Res.string.library_playlists_empty_local
        }

private val LibraryTab.emptyHint: StringResource
    get() =
        when (this) {
            LibraryTab.Albums -> Res.string.library_albums_empty_hint
            LibraryTab.Artists -> Res.string.library_artists_empty_hint
            else -> Res.string.library_playlists_empty_hint
        }

private val LibraryTab.noResults: StringResource
    get() =
        when (this) {
            LibraryTab.Albums -> Res.string.library_albums_no_results
            LibraryTab.Artists -> Res.string.library_artists_no_results
            else -> Res.string.library_playlists_no_results
        }

@Composable
private fun NoticeRow(
    tab: LibraryTab,
    notice: LibraryNotice,
    events: LibraryTabEvents,
) {
    val look = AppComponents.slot(DiscoverSlots.LibraryNotice)[AppState.Default]
    Row(
        Modifier
            .fillMaxWidth()
            .millenniumSurface(background = look.background, shape = look.shape, borderColor = look.borderColor, borderWidth = look.borderWidth)
            .padding(look.padding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(look.spacing),
    ) {
        AppIcon(Iconsax.IconsaxInformation, contentDescription = null, modifier = Modifier.size(look.iconSize), tint = look.iconTint)
        Text(notice.text(tab), Modifier.weight(1f), style = look.textStyle)
        when (notice) {
            LibraryNotice.ChoosePlugin, LibraryNotice.PluginFailed, LibraryNotice.SignIn -> {
                SecondaryButton(Res.string.home_setup_failed_action, events.onOpenPlugins)
            }

            LibraryNotice.LoadFailed -> {
                SecondaryButton(Res.string.common_retry, events.onRetry)
            }

            is LibraryNotice.Partial -> {
                when (notice.progress) {
                    LibraryNotice.Partial.Progress.Loading -> Unit
                    LibraryNotice.Partial.Progress.Failed -> SecondaryButton(Res.string.common_retry, events.onLoadMore)
                    LibraryNotice.Partial.Progress.Paused -> SecondaryButton(Res.string.library_load_more, events.onLoadMore)
                }
            }
        }
    }
}

@Composable
private fun LibraryNotice.text(tab: LibraryTab): String =
    when (this) {
        LibraryNotice.ChoosePlugin -> {
            stringResource(Res.string.library_notice_choose_plugin)
        }

        LibraryNotice.PluginFailed -> {
            stringResource(Res.string.library_notice_plugin_failed)
        }

        LibraryNotice.LoadFailed -> {
            stringResource(Res.string.library_notice_load_failed)
        }

        LibraryNotice.SignIn -> {
            stringResource(
                when (tab) {
                    LibraryTab.Albums -> Res.string.library_online_hint_albums
                    LibraryTab.Artists -> Res.string.library_online_hint_artists
                    else -> Res.string.library_online_hint_playlists
                },
            )
        }

        is LibraryNotice.Partial -> {
            stringResource(
                when (progress) {
                    LibraryNotice.Partial.Progress.Loading -> Res.string.library_partial_loading
                    LibraryNotice.Partial.Progress.Failed -> Res.string.library_partial_failed
                    LibraryNotice.Partial.Progress.Paused -> Res.string.library_partial_paused
                },
                loaded,
            )
        }
    }

@Composable
private fun SecondaryButton(
    label: StringResource,
    onClick: () -> Unit,
) = MillenniumButton(onClick = onClick, style = MillenniumButtonStyle.Secondary) { Text(stringResource(label)) }
