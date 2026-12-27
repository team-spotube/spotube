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

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.composeunstyled.Text
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.theme.millenniumSurface
import org.spotube.spotube.core.history.RecentCollection
import org.spotube.spotube.core.playback.CollectionPlaybackState
import org.spotube.spotube.core.ui.component.cards.MediaArtwork
import org.spotube.spotube.core.ui.misc.PageWidth
import org.spotube.spotube.core.ui.misc.currentPageWidth
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.DiscoverSlots
import org.spotube.spotube.core.ui.theming.engine.ScreensSlots
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxHeart
import org.spotube.spotube.resources.iconsax.IconsaxMusic
import org.spotube.spotube.resources.iconsax.IconsaxPause
import org.spotube.spotube.resources.iconsax.IconsaxPlay
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.home_pause_item
import spotube.composeapp.generated.resources.home_play_item
import spotube.composeapp.generated.resources.home_recent_title
import spotube.composeapp.generated.resources.media_liked_tracks

/** What was played lately, as compact tiles: the quickest way back into it. */
@Composable
internal fun RecentGrid(
    items: List<RecentCollection>,
    onOpen: (RecentCollection) -> Unit,
    onTogglePlay: (RecentCollection) -> Unit,
    modifier: Modifier = Modifier,
    maxRows: Int = 4,
    padding: PaddingValues? = null,
) {
    val look = AppComponents.slot(DiscoverSlots.RecentGrid)[AppState.Default]
    val header = AppComponents.slot(ScreensSlots.SectionHeader)[AppState.Default]
    val width = currentPageWidth()
    val columns =
        when (width) {
            PageWidth.Compact -> look.compactColumns
            PageWidth.Medium -> look.mediumColumns
            PageWidth.Expanded -> look.expandedColumns
        }
    val rows = remember(items, columns, maxRows) { items.chunked(columns).take(maxRows).withoutStub(columns) }
    Column(
        modifier.fillMaxWidth().padding(padding ?: PaddingValues(horizontal = header.horizontalPadding)),
        verticalArrangement = Arrangement.spacedBy(look.titleSpacing),
    ) {
        Text(stringResource(Res.string.home_recent_title), style = header.titleStyle)
        Column(verticalArrangement = Arrangement.spacedBy(look.spacing)) {
            for (row in rows) {
                Row(horizontalArrangement = Arrangement.spacedBy(look.spacing)) {
                    for (item in row) {
                        RecentTile(item, { onOpen(item) }, { onTogglePlay(item) }, Modifier.weight(1f), isNarrow = width == PageWidth.Compact)
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

/** A lone tile under full rows looks like a mistake, and it is the oldest one: leave it out. */
private fun <T> List<List<T>>.withoutStub(columns: Int): List<List<T>> = if (size > 1 && columns > 1 && last().size == 1) dropLast(1) else this

@Composable
internal fun RecentTile(
    item: RecentCollection,
    onOpen: () -> Unit,
    onTogglePlay: () -> Unit,
    modifier: Modifier = Modifier,
    /** Two tiles across a phone leave no room beside the title: the button goes on the artwork. */
    isNarrow: Boolean = false,
) {
    val slot = AppComponents.slot(DiscoverSlots.RecentTile)
    val look = slot[if (item.playback.isCurrent) AppState.Selected else AppState.Default]
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    var focusWithin by remember { mutableStateOf(false) }
    val keyboard = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    val focused = focusWithin && keyboard
    val active =
        when {
            pressed -> AppState.Pressed
            focused -> AppState.Focused
            hovered -> AppState.Hovered
            else -> null
        }
    val highlight by animateFloatAsState(if (active != null) 1f else 0f, tween(look.transitionMillis))
    val lit = slot[active ?: AppState.Hovered].highlightBackground
    val ring = if (focused) slot[AppState.Focused] else look
    val title = if (item.isSavedTracks) stringResource(Res.string.media_liked_tracks) else item.title

    Row(
        modifier
            .height(look.height)
            .millenniumSurface(
                background = look.background,
                shape = look.shape,
                borderColor = ring.borderColor,
                borderWidth = ring.borderWidth,
            ).clip(look.shape)
            .drawBehind { if (lit != null && highlight > 0f) drawRect(lit, alpha = highlight) }
            .onFocusChanged { focusWithin = it.hasFocus }
            .focusGroup()
            .hoverable(interaction)
            .clickable(interaction, indication = null, role = Role.Button, onClick = onOpen),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(look.spacing),
    ) {
        val playButton: @Composable (Boolean) -> Unit = { visible ->
            AnimatedVisibility(
                visible = visible,
                enter = fadeIn(tween(look.transitionMillis)),
                exit = fadeOut(tween(look.transitionMillis)),
            ) {
                PlayToggle(item.playback, title, onTogglePlay, look.playSize, look.playIconSize)
            }
        }
        val isInPlayer = item.playback != CollectionPlaybackState.Idle
        Box(contentAlignment = Alignment.Center) {
            MediaArtwork(
                model = item.artwork,
                title = title,
                modifier = Modifier.size(look.height),
                shape = look.artworkShape,
                placeholderIcon = if (item.isSavedTracks) Iconsax.IconsaxHeart else Iconsax.IconsaxMusic,
            )
            if (isNarrow) playButton(isInPlayer || focused)
        }
        Text(
            title,
            style = look.titleStyle,
            maxLines = look.titleMaxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(end = if (isNarrow) look.spacing else 0.dp),
        )
        if (!isNarrow) {
            // Kept in the layout while hidden, so hovering never rewraps the title.
            Box(Modifier.padding(end = look.spacing).size(look.playSize), contentAlignment = Alignment.Center) {
                playButton(hovered || focused || isInPlayer)
            }
        }
    }
}

/** The one blue button of a tile or card: plays, pauses or resumes what it belongs to. */
@Composable
internal fun PlayToggle(
    playback: CollectionPlaybackState,
    title: String,
    onClick: () -> Unit,
    size: Dp,
    iconSize: Dp,
    modifier: Modifier = Modifier,
) {
    val isPlaying = playback == CollectionPlaybackState.Playing
    MillenniumIconButton(
        onClick = onClick,
        loading = playback == CollectionPlaybackState.Loading,
        size = DpSize(size, size),
        modifier = modifier,
    ) {
        AppIcon(
            imageVector = if (isPlaying) Iconsax.IconsaxPause else Iconsax.IconsaxPlay,
            contentDescription = stringResource(if (isPlaying) Res.string.home_pause_item else Res.string.home_play_item, title),
            modifier = Modifier.size(iconSize),
        )
    }
}
