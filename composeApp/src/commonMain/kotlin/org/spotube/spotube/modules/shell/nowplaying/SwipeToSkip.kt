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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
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

/**
 * Content that skips tracks when swiped sideways: it follows the finger, leaves when let go far enough, and comes in
 * from the other side once [trackKey] changed. Only horizontal drags are taken, so a sheet around it still drags.
 * Does nothing unless [enabled]; the same skips are offered as accessibility actions.
 */
@Composable
internal fun SwipeToSkip(
    trackKey: Any?,
    enabled: Boolean,
    onEvent: (PlayerEvent) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val look = AppComponents.slot(NowPlayingSlots.Swipe)[AppState.Default]
    val reducedMotion = LocalReducedMotion.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val flickVelocity = with(LocalDensity.current) { FLICK_VELOCITY.toPx() }
    val scope = rememberCoroutineScope()
    val currentKey by rememberUpdatedState(trackKey)
    val currentOnEvent by rememberUpdatedState(onEvent)
    val offset = remember { Animatable(0f) }
    var width by remember { mutableIntStateOf(0) }
    var settling by remember { mutableStateOf<Job?>(null) }
    // From letting go until the skip is sent a new touch must not cancel it.
    var leaving by remember { mutableStateOf(false) }
    // Whether the content follows the current drag. One that began while leaving is ignored to its end.
    var following by remember { mutableStateOf(false) }

    suspend fun settle(velocity: Float) {
        val exit = swipeExit(offset.value, velocity, width, look.thresholdFraction, flickVelocity)
        if (exit == 0) {
            offset.animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow), initialVelocity = velocity)
            return
        }
        val before = currentKey
        leaving = true
        try {
            offset.animateTo(exit * width.toFloat(), tween(look.exitMillis))
            currentOnEvent(if ((exit < 0) != rtl) PlayerEvent.Next else PlayerEvent.Previous)
        } finally {
            leaving = false
        }
        val changed = withTimeoutOrNull(TRACK_CHANGE_TIMEOUT_MS) { snapshotFlow { currentKey }.first { it != before } } != null
        // Nothing to skip to: the same track comes back the way it left.
        if (changed) offset.snapTo(if (reducedMotion) 0f else -exit * width.toFloat())
        offset.animateTo(0f, tween(look.enterMillis))
    }

    val nextLabel = stringResource(Res.string.player_next_content_description)
    val previousLabel = stringResource(Res.string.player_previous_content_description)
    Box(
        modifier =
            modifier
                .onSizeChanged { width = it.width }
                .then(
                    if (!enabled) {
                        Modifier
                    } else {
                        Modifier
                            .semantics {
                                customActions =
                                    listOf(
                                        CustomAccessibilityAction(nextLabel) {
                                            currentOnEvent(PlayerEvent.Next)
                                            true
                                        },
                                        CustomAccessibilityAction(previousLabel) {
                                            currentOnEvent(PlayerEvent.Previous)
                                            true
                                        },
                                    )
                            }
                    },
                ).draggable(
                    state =
                        rememberDraggableState { delta ->
                            if (following) scope.launch { offset.snapTo((offset.value + delta).coerceIn(-width.toFloat(), width.toFloat())) }
                        },
                    orientation = Orientation.Horizontal,
                    enabled = enabled,
                    onDragStarted = {
                        following = !leaving
                        if (following) {
                            settling?.cancel()
                            // Caught while the next track was still on its way in.
                            if (abs(offset.value) >= width) offset.snapTo(0f)
                        }
                    },
                    onDragStopped = { velocity ->
                        if (following) {
                            following = false
                            settling?.cancel()
                            settling = scope.launch { settle(velocity) }
                        }
                    },
                ),
    ) {
        Box(
            modifier =
                Modifier.graphicsLayer {
                    translationX = offset.value
                    val gone = if (size.width > 0f) (abs(offset.value) / size.width).coerceIn(0f, 1f) else 0f
                    alpha = 1f - gone * (1f - look.edgeAlpha)
                },
            content = content,
        )
    }
}
