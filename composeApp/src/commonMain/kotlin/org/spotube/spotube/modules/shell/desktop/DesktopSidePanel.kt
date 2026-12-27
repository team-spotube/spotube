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

package org.spotube.spotube.modules.shell.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.coerceAtMost
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import com.composeunstyled.Text
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.millennium.theme.collectIsKeyboardFocusedAsState
import org.spotube.spotube.core.shortcuts.ShortcutTooltip
import org.spotube.spotube.core.ui.component.HorizontalResizePointerIcon
import org.spotube.spotube.core.ui.component.WindowControlsHeight
import org.spotube.spotube.core.ui.component.movesWindow
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.DesktopSlots
import org.spotube.spotube.core.ui.theming.engine.SidePanelRootProps
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxCloseSquare
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.panel_close
import spotube.composeapp.generated.resources.panel_resize
import spotube.composeapp.generated.resources.panel_tab_lyrics
import spotube.composeapp.generated.resources.panel_tab_queue
import spotube.composeapp.generated.resources.panel_tab_track

internal data class SidePanelMetrics(val docked: Boolean, val width: Dp, val maxWidth: Dp)

/** Fits the panel into [available], the width it shares with the page: docked if the page stays usable, else floating. */
internal fun sidePanelMetrics(available: Dp, wanted: Dp?, theme: SidePanelRootProps): SidePanelMetrics {
    val room = available - theme.minPageWidth
    val docked = room >= theme.minWidth
    val maxWidth = min(theme.maxWidth, if (docked) room else available)
    return SidePanelMetrics(docked, (wanted ?: theme.width).coerceIn(theme.minWidth.coerceAtMost(maxWidth), maxWidth), maxWidth)
}

/** The state a slot is read at. Selection outranks hovering, so the current item never loses its look. */
@Composable
internal fun MutableInteractionSource.collectAppState(selected: Boolean = false): AppState {
    val pressed by collectIsPressedAsState()
    val focused by collectIsKeyboardFocusedAsState()
    val hovered by collectIsHoveredAsState()
    return when {
        pressed -> AppState.Pressed
        selected -> AppState.Selected
        focused -> AppState.Focused
        hovered -> AppState.Hovered
        else -> AppState.Default
    }
}

@Composable
internal fun DesktopSidePanel(
    tab: SidePanelTab,
    metrics: SidePanelMetrics,
    onSelectTab: (SidePanelTab) -> Unit,
    onClose: () -> Unit,
    /** Null puts the panel back to the theme's width. */
    onResize: (Dp?) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (SidePanelTab) -> Unit
) {
    val root = AppComponents.slot(DesktopSlots.SidePanelRoot)[AppState.Default]
    Row(modifier.width(metrics.width).fillMaxHeight().background(root.background)) {
        ResizeHandle(metrics, root.minWidth, onResize)
        Column(Modifier.weight(1f).fillMaxHeight().windowInsetsPadding(WindowInsets.statusBars)) {
            // The window's buttons lie over the panel's corner, so the tabs start below them.
            if (WindowControlsHeight > 0.dp) Spacer(Modifier.fillMaxWidth().height(WindowControlsHeight).movesWindow())
            PanelHeader(tab, onSelectTab, onClose)
            Box(Modifier.weight(1f).fillMaxWidth().padding(root.contentPadding)) { content(tab) }
        }
    }
}

@Composable
private fun PanelHeader(tab: SidePanelTab, onSelectTab: (SidePanelTab) -> Unit, onClose: () -> Unit) {
    val theme = AppComponents.slot(DesktopSlots.SidePanelTab)[AppState.Default]
    Row(
        Modifier.fillMaxWidth().padding(theme.headerPadding),
        horizontalArrangement = Arrangement.spacedBy(theme.spacing),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(theme.spacing)) {
            SidePanelTab.entries.forEach { PanelTab(it, selected = it == tab, onClick = { onSelectTab(it) }) }
        }
        Spacer(Modifier.weight(1f))
        ShortcutTooltip(stringResource(Res.string.panel_close)) {
            MillenniumIconButton(onClick = onClose, style = MillenniumIconButtonStyle.Quiet) {
                AppIcon(Iconsax.IconsaxCloseSquare, contentDescription = stringResource(Res.string.panel_close))
            }
        }
    }
}

@Composable
private fun PanelTab(tab: SidePanelTab, selected: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val theme = AppComponents.slot(DesktopSlots.SidePanelTab)[interaction.collectAppState(selected)]
    Box(
        Modifier
            .height(theme.height)
            .clip(theme.shape)
            .then(theme.background?.let { Modifier.background(it) } ?: Modifier)
            .border(theme.borderWidth, theme.borderColor, theme.shape)
            .hoverable(interaction)
            .selectable(selected, interactionSource = interaction, indication = null, role = Role.Tab, onClick = onClick)
            .padding(theme.padding),
        contentAlignment = Alignment.Center
    ) {
        Text(
            stringResource(when (tab) {
                SidePanelTab.Queue -> Res.string.panel_tab_queue
                SidePanelTab.Lyrics -> Res.string.panel_tab_lyrics
                SidePanelTab.Track -> Res.string.panel_tab_track
            }),
            style = theme.textStyle,
            maxLines = 1)
    }
}

/** Dragged, moved with the arrow keys, or double-clicked to go back to the theme's width. */
@Composable
private fun ResizeHandle(metrics: SidePanelMetrics, minWidth: Dp, onResize: (Dp?) -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val dragged by interaction.collectIsDraggedAsState()
    val slot = AppComponents.slot(DesktopSlots.SidePanelHandle)
    val state = interaction.collectAppState()
    val theme = slot[if (dragged) AppState.Pressed else state]
    val density = LocalDensity.current
    val towardsPage = if (LocalLayoutDirection.current == LayoutDirection.Ltr) -1f else 1f
    val current by rememberUpdatedState(metrics)
    val resize by rememberUpdatedState(onResize)
    // Unclamped, so the edge stays under the pointer after overshooting a limit and coming back.
    var dragWidth by remember { mutableFloatStateOf(0f) }
    fun apply(width: Dp) = resize(width.coerceIn(minWidth.coerceAtMost(current.maxWidth), current.maxWidth))

    val label = stringResource(Res.string.panel_resize)
    Box(
        Modifier
            .width(theme.hitWidth)
            .fillMaxHeight()
            .pointerHoverIcon(HorizontalResizePointerIcon)
            .semantics { contentDescription = label }
            .onKeyEvent { event ->
                val step = when (event.key) {
                    Key.DirectionLeft -> -theme.keyboardStep
                    Key.DirectionRight -> theme.keyboardStep
                    else -> return@onKeyEvent false
                }
                if (event.type == KeyEventType.KeyDown) apply(current.width + step * towardsPage)
                true
            }
            .hoverable(interaction)
            .focusable(interactionSource = interaction)
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { resize(null) }) }
            .draggable(
                state = rememberDraggableState { delta ->
                    dragWidth += delta * towardsPage
                    apply(with(density) { dragWidth.toDp() })
                },
                orientation = Orientation.Horizontal,
                interactionSource = interaction,
                startDragImmediately = false,
                onDragStarted = { dragWidth = with(density) { current.width.toPx() } }),
        contentAlignment = Alignment.CenterStart
    ) {
        Box(Modifier.width(theme.lineWidth).fillMaxHeight().background(theme.color))
    }
}
