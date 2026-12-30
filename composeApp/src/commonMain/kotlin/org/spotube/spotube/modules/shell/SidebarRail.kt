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

package org.spotube.spotube.modules.shell

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.util.lerp
import com.composeunstyled.LocalTextStyle
import com.composeunstyled.Text
import org.spotube.millennium.composables.MillenniumSidebar
import org.spotube.millennium.composables.MillenniumSidebarGroupLabel
import org.spotube.millennium.composables.MillenniumSidebarItem
import org.spotube.millennium.theme.MillenniumControlState
import org.spotube.millennium.theme.MillenniumTheme
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.AppTheme
import kotlin.math.roundToInt

/** The part of the way to the rail over which labels fade; they are gone before they'd touch anything. */
private const val LABEL_FADE_START = 0.45f

/**
 * How far the sidebar is between its icon rail and its full width.
 *
 * Millennium's own `collapsed` flag swaps to the rail's layout at the click, while the width is still
 * on its way: icons jump, and labels squeezed into the narrow rail wrap and push everything down. So
 * the shell keeps one layout, and its parts slide with [progress]. All of it is read while measuring
 * or drawing, so a frame of the animation recomposes nothing.
 */
@Stable
internal class SidebarRail(
    val isExpanded: Boolean,
    private val fullWidth: Dp,
    private val railWidth: Dp,
    private val animatedWidth: State<Dp>,
) {
    // A bouncing spring would drag the whole page back and forth at the end.
    val width: Dp
        get() = animatedWidth.value.coerceIn(minOf(railWidth, fullWidth), maxOf(railWidth, fullWidth))

    /** 0 as the icon rail, 1 at full width. */
    val progress: Float
        get() = if (fullWidth == railWidth) 1f else (width - railWidth) / (fullWidth - railWidth)

    /** Opacity of what only the full width shows. */
    val labelAlpha: Float
        get() = ((progress - LABEL_FADE_START) / (1f - LABEL_FADE_START)).coerceIn(0f, 1f)

    /** How much wider than the rail the sidebar is right now. Things are centred in what remains without it. */
    val extraWidth: Dp
        get() = (width - railWidth).coerceAtLeast(0.dp)

    /** How much of the full width is missing right now. */
    fun missingWidth(density: Density): Int = with(density) { (fullWidth - width).roundToPx().coerceAtLeast(0) }
}

/** Sidebar shell whose [content] moves smoothly between full width and the icon rail. */
@Composable
internal fun RailSidebar(
    isExpanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.(SidebarRail) -> Unit,
) {
    val root = MillenniumTheme.sidebarTheme.root.resolve(MillenniumControlState.Default)
    val animatedWidth =
        animateDpAsState(
            targetValue = if (isExpanded) root.width else root.collapsedWidth,
            animationSpec =
                root.widthAnimationMillis?.let { tween(it, easing = FastOutSlowInEasing) }
                    ?: spring(dampingRatio = root.widthSpringDamping, stiffness = Spring.StiffnessMediumLow),
        )
    val rail =
        remember(isExpanded, root.width, root.collapsedWidth) {
            SidebarRail(isExpanded, root.width, root.collapsedWidth, animatedWidth)
        }
    MillenniumSidebar(
        modifier =
            modifier.layout { measurable, constraints ->
                val width = rail.width.roundToPx().coerceIn(constraints.minWidth, constraints.maxWidth)
                val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
            },
        collapsed = false,
        shape = RectangleShape,
        onCollapsedChange = { onExpandedChange(!isExpanded) },
    ) { content(rail) }
}

/**
 * Lays its content out as it is at the sidebar's full width and cuts off what doesn't fit, so text
 * neither wraps nor changes its ellipsis while the sidebar moves. Fades it on the way to the rail.
 */
private fun Modifier.onlyAtFullWidth(rail: SidebarRail): Modifier =
    this
        .graphicsLayer { alpha = rail.labelAlpha }
        .clipToBounds()
        .layout { measurable, constraints ->
            val missing = rail.missingWidth(this)
            val placeable =
                measurable.measure(constraints.copy(minWidth = 0, maxWidth = constraints.maxWidth + missing))
            layout(constraints.constrainWidth(placeable.width), placeable.height) { placeable.placeRelative(0, 0) }
        }

private fun Constraints.constrainWidth(width: Int) = width.coerceIn(minWidth, maxWidth)

/** [title] at the start and [toggle] at the end; [toggle] ends up centred in the rail. */
@Composable
internal fun RailHeader(
    rail: SidebarRail,
    title: @Composable () -> Unit,
    toggle: @Composable () -> Unit,
) {
    Box(Modifier.fillMaxWidth()) {
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .onlyAtFullWidth(rail)
                .then(if (rail.isExpanded) Modifier else Modifier.clearAndSetSemantics {}),
        ) { title() }
        Box(
            Modifier.align(Alignment.CenterEnd).layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                val spareInRail = constraints.maxWidth - rail.extraWidth.roundToPx() - placeable.width
                val inset = lerp(spareInRail / 2f, 0f, rail.progress).roundToInt().coerceAtLeast(0)
                layout(placeable.width + inset, placeable.height) { placeable.placeRelative(0, 0) }
            },
        ) { toggle() }
    }
}

/** Heading of a collapsible group; its chevron ends up centred in the rail. */
@Composable
internal fun RailGroupLabel(
    rail: SidebarRail,
    label: String,
) {
    val base =
        MillenniumTheme.sidebarTheme.group
            .resolve(MillenniumControlState.Default)
            .labelPadding
    val chevronSize =
        MillenniumTheme.iconTheme.states
            .resolve(MillenniumControlState.Default)
            .size
    val padding = remember(rail, base, chevronSize) { RailLabelPadding(rail, base, chevronSize) }
    MillenniumSidebarGroupLabel(
        modifier =
            Modifier.layout { measurable, constraints ->
                padding.rowWidth = constraints.maxWidth.toDp()
                val placeable = measurable.measure(constraints)
                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
            },
        labelPadding = padding,
    ) {
        Text(label, Modifier.onlyAtFullWidth(rail), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The theme's [base] padding, moving towards one that centres the chevron. Read while measuring. */
@Stable
private class RailLabelPadding(
    private val rail: SidebarRail,
    private val base: PaddingValues,
    private val chevronSize: Dp,
) : PaddingValues {
    /** Set by the row right before its padding is measured. */
    var rowWidth: Dp = 0.dp

    override fun calculateLeftPadding(layoutDirection: LayoutDirection) = if (layoutDirection == LayoutDirection.Ltr) start(layoutDirection) else end(layoutDirection)

    override fun calculateRightPadding(layoutDirection: LayoutDirection) = if (layoutDirection == LayoutDirection.Ltr) end(layoutDirection) else start(layoutDirection)

    override fun calculateTopPadding() = base.calculateTopPadding()

    override fun calculateBottomPadding() = base.calculateBottomPadding()

    private fun start(direction: LayoutDirection) = lerp(0.dp, base.calculateStartPadding(direction), rail.progress)

    private fun end(direction: LayoutDirection) =
        lerp(
            ((rowWidth - rail.extraWidth - chevronSize) / 2).coerceAtLeast(0.dp),
            base.calculateEndPadding(direction),
            rail.progress,
        )
}

/**
 * One destination. [status] (e.g. "Playing on Krtx") adds a dot and a second line.
 * The icon slides between its place beside the label and the middle of the rail.
 */
@Composable
internal fun RailItem(
    rail: SidebarRail,
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    selected: Boolean = false,
    status: String? = null,
) {
    val interaction = remember { RailItemInteraction() }
    val state = interaction.state(selected)
    val metrics = MillenniumTheme.sidebarTheme.item.resolve(state)
    MillenniumSidebarItem(
        onClick = onClick,
        modifier = Modifier.watch(interaction),
        selected = selected,
        contentDescription = if (status == null) label else "$label, $status",
        // The rail has no room for the bar beside the icon.
        selectedIndicatorWidth = if (rail.isExpanded) null else 0.dp,
    ) {
        val contentColor = LocalTextStyle.current.color
        Layout(
            modifier = Modifier.weight(1f),
            content = {
                Box {
                    AppIcon(
                        imageVector = icon,
                        modifier = Modifier.size(metrics.iconSize),
                        tint = if (status == null) itemIconTint(state, selected, contentColor) else contentColor,
                    )
                    if (status != null) LiveDot(Modifier.align(Alignment.TopEnd).offset(x = 3.dp, y = (-3).dp))
                }
                Column(Modifier.onlyAtFullWidth(rail)) {
                    Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (status != null) {
                        Text(
                            text = status,
                            style = AppTheme.typography.labelSmall,
                            color = contentColor.copy(alpha = 0.7f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            },
        ) { (iconMeasurable, labelMeasurable), constraints ->
            val loose = constraints.copy(minWidth = 0, minHeight = 0)
            val iconPlaceable = iconMeasurable.measure(loose)
            val labelStart = iconPlaceable.width + metrics.iconLabelSpacing.roundToPx()
            val labelPlaceable =
                labelMeasurable.measure(loose.copy(maxWidth = (constraints.maxWidth - labelStart).coerceAtLeast(0)))
            val height = maxOf(iconPlaceable.height, labelPlaceable.height, constraints.minHeight)
            layout(constraints.maxWidth, height) {
                val spareInRail = constraints.maxWidth - rail.extraWidth.roundToPx() - iconPlaceable.width
                val x = lerp(spareInRail / 2f, 0f, rail.progress).roundToInt()
                iconPlaceable.placeRelative(x, (height - iconPlaceable.height) / 2)
                labelPlaceable.placeRelative(x + labelStart, (height - labelPlaceable.height) / 2)
            }
        }
    }
}

/** The icon colour Millennium gives its own sidebar items, which its slot-based item doesn't pass on. */
@Composable
private fun itemIconTint(
    state: MillenniumControlState,
    selected: Boolean,
    contentColor: Color,
): Color {
    val item = MillenniumTheme.sidebarTheme.item
    val themed =
        item.resolve(state).iconTint
            ?: if (selected) item.resolve(MillenniumControlState.Selected).iconTint else null
    return themed ?: when {
        selected -> contentColor
        state == MillenniumControlState.Default -> MillenniumTheme.colors.muted
        else -> MillenniumTheme.colors.accent
    }
}

/** What the pointer and keyboard do to an item; Millennium keeps its own record of it private. */
@Stable
private class RailItemInteraction {
    val hover = MutableInteractionSource()
    var isPressed by mutableStateOf(false)
    var hasFocus by mutableStateOf(false)

    @Composable
    fun state(selected: Boolean): MillenniumControlState {
        val isHovered by hover.collectIsHoveredAsState()
        return when {
            isPressed -> MillenniumControlState.Pressed
            hasFocus && LocalInputModeManager.current.inputMode == InputMode.Keyboard -> MillenniumControlState.Focused
            isHovered -> MillenniumControlState.Hovered
            selected -> MillenniumControlState.Selected
            else -> MillenniumControlState.Default
        }
    }
}

private fun Modifier.watch(interaction: RailItemInteraction): Modifier =
    this
        .hoverable(interaction.hover)
        .onFocusEvent { interaction.hasFocus = it.hasFocus }
        .pointerInput(interaction) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                interaction.isPressed = true
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Final)
                        if (event.changes.none { it.pressed } || event.changes.any { it.isConsumed }) {
                            break
                        }
                    }
                } finally {
                    interaction.isPressed = false
                }
            }
        }
