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

package org.spotube.spotube.core.ui.component

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.getPlatform
import org.spotube.spotube.isDesktop
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure geometry of a floating scrollbar thumb along one axis (in pixels).
 *
 * [offsetPx] is the thumb's leading edge within `[0, trackLengthPx - lengthPx]`.
 * [maxScrollPx] is the total scrollable range (`contentExtentPx - viewportPx`).
 */
internal data class ScrollbarThumbGeometry(
    val offsetPx: Float,
    val lengthPx: Float,
    val trackLengthPx: Float,
    val maxScrollPx: Float
)

/**
 * Computes the thumb position and length for a scrollbar, or returns `null` when the content
 * fits completely within the viewport and no scrollbar should be shown.
 */
internal fun computeScrollbarThumb(
    viewportPx: Float,
    contentExtentPx: Float,
    scrollOffsetPx: Float,
    trackPaddingPx: Float = 0f,
    minThumbPx: Float = 24f
): ScrollbarThumbGeometry? {
    if (viewportPx <= 0f || contentExtentPx <= viewportPx + 1f) return null
    val trackLength = (viewportPx - trackPaddingPx * 2f).coerceAtLeast(1f)
    val maxScroll = (contentExtentPx - viewportPx).coerceAtLeast(1f)
    val proportion = (viewportPx / contentExtentPx).coerceIn(0f, 1f)
    val thumbLength = (trackLength * proportion).coerceIn(min(minThumbPx, trackLength), trackLength)
    val scrollableTrack = (trackLength - thumbLength).coerceAtLeast(0f)
    val scrollFraction = (scrollOffsetPx / maxScroll).coerceIn(0f, 1f)
    val offset = trackPaddingPx + scrollFraction * scrollableTrack
    return ScrollbarThumbGeometry(
        offsetPx = offset,
        lengthPx = thumbLength,
        trackLengthPx = trackLength,
        maxScrollPx = maxScroll
    )
}

/**
 * Converts a pointer drag delta (in track pixels) into the corresponding content scroll delta.
 */
internal fun dragDeltaToScrollDelta(
    dragDeltaPx: Float,
    geometry: ScrollbarThumbGeometry
): Float {
    val scrollableTrack = (geometry.trackLengthPx - geometry.lengthPx)
    if (scrollableTrack <= 0.5f || geometry.maxScrollPx <= 0f) return 0f
    return dragDeltaPx * (geometry.maxScrollPx / scrollableTrack)
}

/**
 * Snapshot of a scrollable container's axis metrics, abstracted across [LazyListState],
 * [LazyGridState], and [ScrollState].
 */
internal interface ScrollbarMetricsAdapter {
    val isScrollInProgress: Boolean
    val canScroll: Boolean
    fun computeThumb(viewportPx: Float, trackPaddingPx: Float, minThumbPx: Float): ScrollbarThumbGeometry?
    suspend fun scrollByPx(deltaPx: Float)
}

private class LazyListScrollbarAdapter(
    private val state: LazyListState
) : ScrollbarMetricsAdapter {
    override val isScrollInProgress: Boolean get() = state.isScrollInProgress
    override val canScroll: Boolean get() = state.canScrollForward || state.canScrollBackward

    override fun computeThumb(viewportPx: Float, trackPaddingPx: Float, minThumbPx: Float): ScrollbarThumbGeometry? {
        val info = state.layoutInfo
        val totalItems = info.totalItemsCount
        val visible = info.visibleItemsInfo
        if (totalItems == 0 || visible.isEmpty()) return null
        if (!state.canScrollForward && !state.canScrollBackward) return null

        val avgItemSize = visible.sumOf { it.size }.toFloat() / visible.size
        if (avgItemSize <= 0f) return null
        val spacing = info.mainAxisItemSpacing.toFloat()
        val itemStep = avgItemSize + spacing
        val contentExtent = info.beforeContentPadding +
            info.afterContentPadding +
            totalItems * itemStep - spacing
        val first = visible.first()
        val scrollOffset = info.beforeContentPadding +
            first.index * itemStep - first.offset

        return computeScrollbarThumb(
            viewportPx = viewportPx,
            contentExtentPx = max(contentExtent, viewportPx + 1f),
            scrollOffsetPx = scrollOffset.coerceAtLeast(0f),
            trackPaddingPx = trackPaddingPx,
            minThumbPx = minThumbPx
        )
    }

    override suspend fun scrollByPx(deltaPx: Float) {
        state.scrollBy(deltaPx)
    }
}

private class LazyGridScrollbarAdapter(
    private val state: LazyGridState
) : ScrollbarMetricsAdapter {
    override val isScrollInProgress: Boolean get() = state.isScrollInProgress
    override val canScroll: Boolean get() = state.canScrollForward || state.canScrollBackward

    override fun computeThumb(viewportPx: Float, trackPaddingPx: Float, minThumbPx: Float): ScrollbarThumbGeometry? {
        val info = state.layoutInfo
        val totalItems = info.totalItemsCount
        val visible = info.visibleItemsInfo
        if (totalItems == 0 || visible.isEmpty()) return null
        if (!state.canScrollForward && !state.canScrollBackward) return null

        val isVertical = info.orientation == Orientation.Vertical
        val lanes = visible.map { if (isVertical) it.column else it.row }.distinct().size.coerceAtLeast(1)
        val totalLines = (totalItems + lanes - 1) / lanes
        val avgLineSize = visible.sumOf { if (isVertical) it.size.height else it.size.width }.toFloat() / visible.size
        if (avgLineSize <= 0f) return null
        val spacing = info.mainAxisItemSpacing.toFloat()
        val lineStep = avgLineSize + spacing
        val contentExtent = info.beforeContentPadding +
            info.afterContentPadding +
            totalLines * lineStep - spacing
        val first = visible.first()
        val firstLine = first.index / lanes
        val firstOffset = if (isVertical) first.offset.y else first.offset.x
        val scrollOffset = info.beforeContentPadding + firstLine * lineStep - firstOffset

        return computeScrollbarThumb(
            viewportPx = viewportPx,
            contentExtentPx = max(contentExtent, viewportPx + 1f),
            scrollOffsetPx = scrollOffset.coerceAtLeast(0f),
            trackPaddingPx = trackPaddingPx,
            minThumbPx = minThumbPx
        )
    }

    override suspend fun scrollByPx(deltaPx: Float) {
        state.scrollBy(deltaPx)
    }
}

private class ClassicScrollScrollbarAdapter(
    private val state: ScrollState
) : ScrollbarMetricsAdapter {
    override val isScrollInProgress: Boolean get() = state.isScrollInProgress
    override val canScroll: Boolean get() = state.maxValue > 0

    override fun computeThumb(viewportPx: Float, trackPaddingPx: Float, minThumbPx: Float): ScrollbarThumbGeometry? {
        val maxVal = state.maxValue
        if (maxVal <= 0 || maxVal == Int.MAX_VALUE) return null
        val contentExtent = viewportPx + maxVal.toFloat()
        return computeScrollbarThumb(
            viewportPx = viewportPx,
            contentExtentPx = contentExtent,
            scrollOffsetPx = state.value.toFloat(),
            trackPaddingPx = trackPaddingPx,
            minThumbPx = minThumbPx
        )
    }

    override suspend fun scrollByPx(deltaPx: Float) {
        val target = (state.value + deltaPx.roundToInt()).coerceIn(0, state.maxValue)
        state.scrollTo(target)
    }
}

// ---------- Public Modifier API ----------

fun Modifier.verticalScrollbar(
    state: LazyListState,
    padding: Dp = 4.dp
): Modifier = floatingScrollbar(
    adapterFactory = { LazyListScrollbarAdapter(state) },
    orientation = Orientation.Vertical,
    edgePadding = padding
)

fun Modifier.horizontalScrollbar(
    state: LazyListState,
    padding: Dp = 4.dp
): Modifier = floatingScrollbar(
    adapterFactory = { LazyListScrollbarAdapter(state) },
    orientation = Orientation.Horizontal,
    edgePadding = padding
)

fun Modifier.verticalScrollbar(
    state: LazyGridState,
    padding: Dp = 4.dp
): Modifier = floatingScrollbar(
    adapterFactory = { LazyGridScrollbarAdapter(state) },
    orientation = Orientation.Vertical,
    edgePadding = padding
)

fun Modifier.horizontalScrollbar(
    state: LazyGridState,
    padding: Dp = 4.dp
): Modifier = floatingScrollbar(
    adapterFactory = { LazyGridScrollbarAdapter(state) },
    orientation = Orientation.Horizontal,
    edgePadding = padding
)

fun Modifier.verticalScrollbar(
    state: ScrollState,
    padding: Dp = 4.dp
): Modifier = floatingScrollbar(
    adapterFactory = { ClassicScrollScrollbarAdapter(state) },
    orientation = Orientation.Vertical,
    edgePadding = padding
)

fun Modifier.horizontalScrollbar(
    state: ScrollState,
    padding: Dp = 4.dp
): Modifier = floatingScrollbar(
    adapterFactory = { ClassicScrollScrollbarAdapter(state) },
    orientation = Orientation.Horizontal,
    edgePadding = padding
)

private const val SCROLLBAR_IDLE_HIDE_DELAY_MS = 1_200L

/**
 * Floating, auto-disappearing scrollbar modifier.
 *
 * - **Desktop:** Interactive — reveals on scroll or pointer hover near the scrollbar edge, widens
 *   slightly on hover/drag, supports thumb dragging and track click-to-jump. Only intercepts
 *   pointer events inside the narrow scrollbar hit strip.
 * - **Mobile:** Pure visual indicator — thin floating pill that appears while scrolling and fades
 *   out on idle, with zero pointer interception so touch scrolling/swiping is untouched.
 */
private fun Modifier.floatingScrollbar(
    adapterFactory: () -> ScrollbarMetricsAdapter,
    orientation: Orientation,
    edgePadding: Dp
): Modifier = composed {
    val adapter = remember(adapterFactory) { adapterFactory() }
    val isDesktop = remember { getPlatform().isDesktop() }
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val colors = AppTheme.colors

    var isHovered by remember { mutableStateOf(false) }
    var isDragging by remember { mutableStateOf(false) }
    var isVisible by remember { mutableStateOf(false) }

    val active = adapter.isScrollInProgress || (isDesktop && (isHovered || isDragging))
    LaunchedEffect(active, adapter.canScroll) {
        if (!adapter.canScroll) {
            isVisible = false
            return@LaunchedEffect
        }
        if (active) {
            isVisible = true
        } else {
            delay(SCROLLBAR_IDLE_HIDE_DELAY_MS)
            isVisible = false
        }
    }

    val visibilityAlpha by animateFloatAsState(
        targetValue = if (isVisible && adapter.canScroll) 1f else 0f,
        animationSpec = tween(durationMillis = if (isVisible) 120 else 350),
        label = "scrollbarAlpha"
    )

    val thumbThickness by animateDpAsState(
        targetValue = when {
            !isDesktop -> 3.5.dp
            isDragging || isHovered -> 8.dp
            else -> 6.dp
        },
        animationSpec = tween(durationMillis = 150),
        label = "scrollbarThickness"
    )

    val baseThumbAlpha = when {
        !isDesktop -> 0.32f
        isDragging -> 0.62f
        isHovered -> 0.48f
        else -> 0.30f
    }

    val hitStripPx = with(density) { 16.dp.toPx() }
    val trackPaddingPx = with(density) { 6.dp.toPx() }
    val minThumbPx = with(density) { 28.dp.toPx() }
    val edgePaddingPx = with(density) { edgePadding.toPx() }

    val interactionModifier = if (isDesktop) {
        Modifier
            .pointerInput(adapter, orientation, hitStripPx) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        val pos = event.changes.firstOrNull()?.position
                        when (event.type) {
                            PointerEventType.Enter, PointerEventType.Move -> {
                                isHovered = pos != null && adapter.canScroll && isInScrollbarStrip(
                                    pos = pos,
                                    width = size.width.toFloat(),
                                    height = size.height.toFloat(),
                                    stripPx = hitStripPx,
                                    orientation = orientation
                                )
                            }

                            PointerEventType.Exit -> {
                                isHovered = false
                            }

                            else -> Unit
                        }
                    }
                }
            }
            .pointerInput(adapter, orientation, hitStripPx) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val viewportPx = if (orientation == Orientation.Vertical) size.height.toFloat() else size.width.toFloat()
                    if (!adapter.canScroll || !isInScrollbarStrip(
                            pos = down.position,
                            width = size.width.toFloat(),
                            height = size.height.toFloat(),
                            stripPx = hitStripPx,
                            orientation = orientation
                        )
                    ) {
                        return@awaitEachGesture
                    }

                    val initialThumb = adapter.computeThumb(viewportPx, trackPaddingPx, minThumbPx)
                        ?: return@awaitEachGesture

                    down.consume()
                    isDragging = true
                    try {
                        val pointerAxis = if (orientation == Orientation.Vertical) down.position.y else down.position.x
                        // If clicked on the track outside the thumb, jump smoothly toward the click.
                        if (pointerAxis < initialThumb.offsetPx || pointerAxis > initialThumb.offsetPx + initialThumb.lengthPx) {
                            val targetCenter = pointerAxis - initialThumb.lengthPx / 2f
                            val trackDelta = targetCenter - initialThumb.offsetPx
                            val scrollDelta = dragDeltaToScrollDelta(trackDelta, initialThumb)
                            scope.launch { adapter.scrollByPx(scrollDelta) }
                        }

                        drag(down.id) { change ->
                            val dragDelta = if (orientation == Orientation.Vertical) {
                                change.position.y - change.previousPosition.y
                            } else {
                                change.position.x - change.previousPosition.x
                            }
                            if (dragDelta != 0f) {
                                change.consume()
                                val currentThumb = adapter.computeThumb(viewportPx, trackPaddingPx, minThumbPx)
                                    ?: initialThumb
                                val scrollDelta = dragDeltaToScrollDelta(dragDelta, currentThumb)
                                scope.launch { adapter.scrollByPx(scrollDelta) }
                            }
                        }
                    } finally {
                        isDragging = false
                    }
                }
            }
    } else {
        // Mobile: non-interactive visual indicator only — zero touch interception.
        Modifier
    }

    this
        .then(interactionModifier)
        .drawWithContent {
            drawContent()
            val alpha = visibilityAlpha * baseThumbAlpha
            if (alpha <= 0.005f) return@drawWithContent

            val viewportPx = if (orientation == Orientation.Vertical) size.height else size.width
            val thumb = adapter.computeThumb(viewportPx, trackPaddingPx, minThumbPx) ?: return@drawWithContent
            val thicknessPx = thumbThickness.toPx()
            val cornerRadius = CornerRadius(thicknessPx / 2f, thicknessPx / 2f)
            val color = colors.onSurface.copy(alpha = alpha)

            if (orientation == Orientation.Vertical) {
                drawRoundRect(
                    color = color,
                    topLeft = Offset(
                        x = size.width - thicknessPx - edgePaddingPx,
                        y = thumb.offsetPx
                    ),
                    size = Size(width = thicknessPx, height = thumb.lengthPx),
                    cornerRadius = cornerRadius
                )
            } else {
                drawRoundRect(
                    color = color,
                    topLeft = Offset(
                        x = thumb.offsetPx,
                        y = size.height - thicknessPx - edgePaddingPx
                    ),
                    size = Size(width = thumb.lengthPx, height = thicknessPx),
                    cornerRadius = cornerRadius
                )
            }
        }
}

internal fun isInScrollbarStrip(
    pos: Offset,
    width: Float,
    height: Float,
    stripPx: Float,
    orientation: Orientation
): Boolean = when (orientation) {
    Orientation.Vertical -> pos.x >= (width - stripPx).coerceAtLeast(0f) && pos.x <= width
    Orientation.Horizontal -> pos.y >= (height - stripPx).coerceAtLeast(0f) && pos.y <= height
}
