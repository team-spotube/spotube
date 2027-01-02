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

package org.spotube.spotube.modules.shell.nowplaying

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource
import org.spotube.spotube.core.playback.PlayerEvent
import org.spotube.spotube.core.ui.misc.LocalReducedMotion
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.NowPlayingSlots
import org.spotube.spotube.core.ui.theming.engine.NowPlayingSwipeProps
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.player_next_content_description
import spotube.composeapp.generated.resources.player_previous_content_description
import kotlin.math.abs
import kotlin.math.sign

/** A flick this fast skips however short it was. */
private val FLICK_VELOCITY = 700.dp

/** How long the content waits outside for the next track before it comes back. */
private const val TRACK_CHANGE_TIMEOUT_MS = 800L

/**
 * What letting go does: -1 when the content leaves to the left, 1 to the right, 0 when it springs back.
 * A flick against the direction dragged means the user changed their mind.
 */
internal fun swipeExit(
    offset: Float,
    velocity: Float,
    width: Int,
    thresholdFraction: Float,
    flickVelocity: Float,
): Int {
    if (width <= 0 || offset == 0f) return 0
    val direction = sign(offset)
    if (abs(velocity) >= flickVelocity) return if (sign(velocity) == direction) direction.toInt() else 0
    return if (abs(offset) >= width * thresholdFraction) direction.toInt() else 0
}

/** One track of a swipe: [slot] is 0 for the current one, -1 for the one to its left and 1 to its right. */
internal class SwipePage<T>(
    val item: T,
    val trackKey: Any?,
    val slot: Int,
    /** [trackKey], unless another page already has it. */
    val key: Any?,
)

/**
 * A sideways swipe between tracks, shared by every [SwipePager] showing a part of them, so the parts move as one.
 * Positions are shares of a pager's width: -1 is a whole page to the left.
 */
@Stable
internal class SwipeToSkipState<T>(
    private val scope: CoroutineScope,
) {
    var pages by mutableStateOf(emptyList<SwipePage<T>>())
    var enabled by mutableStateOf(false)
    var rtl = false
    var reducedMotion = false
    var flickVelocity = 0f
    var look by mutableStateOf<NowPlayingSwipeProps?>(null)
    var onEvent: (PlayerEvent) -> Unit = {}

    /** A new track brings its own position, so it takes over its neighbour's place in the very same frame. */
    var position by mutableStateOf(Animatable(0f))
        private set

    /** Where the content moved: -1 left, 1 right, 0 at rest. */
    val direction by derivedStateOf { sign(position.value).toInt() }

    private var trackKey: Any? = null

    /** Counts the tracks that became the current one. */
    private var arrivals by mutableIntStateOf(0)

    // Where the next track starts from: 0, unless it couldn't be shown beside the one that left.
    private var enterFrom = 0f
    private var settling: Job? = null

    // From letting go until the skip is sent a new touch must not cancel it.
    private var leaving = false

    // A swipe already brought the next track in, so its arrival isn't animated again. Touches wait for it meanwhile.
    private var awaitingSkip = false

    // Whether the content follows the current drag. One that began while leaving is ignored to its end.
    private var following = false

    fun show(
        pages: List<SwipePage<T>>,
        key: Any?,
        skippedBack: Boolean,
    ) {
        val before = this.pages
        this.pages = pages
        // Going back early in a crossfade leads to the track still shown, and a track may follow itself.
        val sameTrackAgain = awaitingSkip && enterFrom == 0f && before.neighbourKeys() != pages.neighbourKeys()
        if (key == trackKey && !sameTrackAgain) return
        val start =
            when {
                awaitingSkip -> {
                    enterFrom
                }

                following || reducedMotion -> {
                    0f
                }

                else -> {
                    val slot = slotOfNewTrack(before, key, skippedBack)
                    // The last track may still be on its way in: go on from where it is.
                    if (slot == 0) 0f else (slot + position.value).coerceIn(-2f, 2f)
                }
            }
        trackKey = key
        position = Animatable(start)
        awaitingSkip = false
        arrivals++
    }

    private fun List<SwipePage<T>>.neighbourKeys() = filter { it.slot != 0 }.map { it.slot to it.trackKey }

    /** The side a track skipped to by a button, or by the last one ending, slides in from; 0 when it wasn't next to it. */
    private fun slotOfNewTrack(
        before: List<SwipePage<T>>,
        key: Any?,
        skippedBack: Boolean,
    ): Int {
        val previousSlot = if (rtl) 1 else -1

        // In a looping queue of two, the other track is on both sides.
        fun List<SwipePage<T>>.slotOf(
            track: Any?,
            preferred: Int,
        ): Int? {
            val slots = filter { it.slot != 0 && it.trackKey == track }.map { it.slot }
            return slots.firstOrNull { it == preferred } ?: slots.firstOrNull()
        }
        val side = if (skippedBack) previousSlot else -previousSlot
        return before.slotOf(key, side)
            // A crossfade shows the last track on while the neighbours are already the new one's.
            ?: pages.slotOf(trackKey, -side)?.let { -it }
            ?: 0
    }

    suspend fun dragStarted() {
        following = !leaving && !awaitingSkip
        if (!following) return
        settling?.cancel()
        // Caught before the new track was even in sight.
        if (abs(position.value) >= 1f) position.snapTo(0f)
    }

    fun drag(
        delta: Float,
        width: Int,
    ) {
        if (following && width > 0) scope.launch { position.snapTo((position.value + delta / width).coerceIn(-1f, 1f)) }
    }

    fun dragStopped(
        velocity: Float,
        width: Int,
    ) {
        if (!following) return
        following = false
        settling?.cancel()
        settling = scope.launch { settle(velocity, width) }
    }

    private suspend fun settle(
        velocity: Float,
        width: Int,
    ) {
        val look = look ?: return
        val position = position
        val exit = swipeExit(position.value * width, velocity, width, look.thresholdFraction, flickVelocity)
        if (exit == 0) {
            position.animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow), initialVelocity = if (width > 0) velocity / width else 0f)
            return
        }
        val before = arrivals
        leaving = true
        try {
            position.animateTo(exit.toFloat(), tween(look.exitMillis))
            enterFrom = if (reducedMotion || pages.any { it.slot == -exit }) 0f else -exit.toFloat()
            awaitingSkip = true
            onEvent(if ((exit < 0) != rtl) PlayerEvent.Next else PlayerEvent.Previous)
        } finally {
            leaving = false
        }
        val changed = withTimeoutOrNull(TRACK_CHANGE_TIMEOUT_MS) { snapshotFlow { arrivals }.first { it != before } } != null
        if (changed) return
        // Nothing to skip to: the same track comes back the way it left.
        awaitingSkip = false
        position.animateTo(0f, tween(look.enterMillis))
    }
}

/**
 * Skips tracks when a [SwipePager] is swiped sideways: [current] follows the finger with [previous] or [next] right
 * beside it, and letting go far enough brings that one in. Without a neighbour the content leaves alone, and the new
 * track comes in from the other side once the [key] of [current] changed. Skips made any other way slide
 * the same way. Takes no drags unless [enabled].
 */
@Composable
internal fun <T : Any> rememberSwipeToSkip(
    current: T?,
    previous: T?,
    next: T?,
    key: (T) -> Any?,
    enabled: Boolean,
    onEvent: (PlayerEvent) -> Unit,
    skippedBack: Boolean = false,
): SwipeToSkipState<T?> {
    val scope = rememberCoroutineScope()
    val state = remember { SwipeToSkipState<T?>(scope) }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val nextSlot = if (rtl) -1 else 1
    val trackKey = current?.let(key)
    state.enabled = enabled
    state.rtl = rtl
    state.reducedMotion = LocalReducedMotion.current
    state.flickVelocity = with(LocalDensity.current) { FLICK_VELOCITY.toPx() }
    state.look = AppComponents.slot(NowPlayingSlots.Swipe)[AppState.Default]
    state.onEvent = onEvent
    val pages =
        remember(current, previous, next, nextSlot) {
            val used = mutableSetOf(trackKey)
            val pages = mutableListOf(SwipePage(current, trackKey, 0, trackKey))
            for ((item, slot) in listOf(next to nextSlot, previous to -nextSlot)) {
                if (item == null) continue
                val itemKey = key(item)
                pages += SwipePage(item, itemKey, slot, if (used.add(itemKey)) itemKey else itemKey to slot)
            }
            pages.toList()
        }
    state.show(pages, trackKey, skippedBack)
    LaunchedEffect(state.position) {
        val position = state.position
        if (position.value != 0f) position.animateTo(0f, tween(state.look?.enterMillis ?: 0))
    }
    return state
}

/**
 * Shows one part of the tracks of [swipe] and takes its drags. Only horizontal ones, so a sheet around it still drags.
 * [spacing] separates the tracks. Given a loose width, it is as wide as the track it shows.
 * The neighbours stay composed but unplaced, so their covers are loaded in time.
 */
@Composable
internal fun <T> SwipePager(
    swipe: SwipeToSkipState<T>,
    modifier: Modifier = Modifier,
    spacing: Dp = 0.dp,
    /** Offers the skips as accessibility actions; enough on one of several pagers. */
    accessibilityActions: Boolean = true,
    content: @Composable BoxScope.(T) -> Unit,
) {
    val nextLabel = stringResource(Res.string.player_next_content_description)
    val previousLabel = stringResource(Res.string.player_previous_content_description)
    val pageWidth = remember { intArrayOf(0) }
    Layout(
        content = {
            for (page in swipe.pages) {
                // Keyed by track: a neighbour becomes the current page as it is, without loading its cover again.
                key(page.key) {
                    Box(if (page.slot == 0) Modifier else Modifier.clearAndSetSemantics { }) { content(page.item) }
                }
            }
        },
        modifier =
            modifier
                .then(
                    if (!swipe.enabled || !accessibilityActions) {
                        Modifier
                    } else {
                        Modifier.semantics {
                            customActions =
                                listOf(
                                    CustomAccessibilityAction(nextLabel) {
                                        swipe.onEvent(PlayerEvent.Next)
                                        true
                                    },
                                    CustomAccessibilityAction(previousLabel) {
                                        swipe.onEvent(PlayerEvent.Previous)
                                        true
                                    },
                                )
                        }
                    },
                ).draggable(
                    state = rememberDraggableState { swipe.drag(it, pageWidth[0]) },
                    orientation = Orientation.Horizontal,
                    enabled = swipe.enabled,
                    onDragStarted = { swipe.dragStarted() },
                    onDragStopped = { swipe.dragStopped(it, pageWidth[0]) },
                ),
    ) { measurables, constraints ->
        val pages = swipe.pages
        val placeables = measurables.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
        val current = placeables.first()
        val beside = placeables.getOrNull(pages.indexOfFirst { it.slot != 0 && it.slot == -swipe.direction })

        // A neighbour of another size grows or shrinks the pager on the way instead of all at once.
        fun between(
            from: Int,
            to: Int?,
        ) = if (to == null || to == from) from else lerp(from, to, abs(swipe.position.value).coerceAtMost(1f))
        val width = if (constraints.hasFixedWidth) constraints.maxWidth else between(current.width, beside?.width)
        val height = between(current.height, beside?.height)
        val travel = spacing.roundToPx() + if (constraints.hasFixedWidth) width else maxOf(current.width, beside?.width ?: 0)
        pageWidth[0] = travel
        layout(width, height.coerceIn(constraints.minHeight, constraints.maxHeight)) {
            placeables.forEachIndexed { index, placeable ->
                val slot = pages[index].slot
                if (slot != 0 && slot != -swipe.direction) return@forEachIndexed
                placeable.placeRelativeWithLayer(0, 0) {
                    val distance = swipe.position.value + slot
                    translationX = distance * travel
                    // Squared, so both tracks stay readable while they pass each other.
                    alpha = 1f - (distance * distance).coerceAtMost(1f) * (1f - (swipe.look?.edgeAlpha ?: 0f))
                }
            }
        }
    }
}
