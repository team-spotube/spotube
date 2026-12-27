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

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import org.jetbrains.compose.resources.stringResource
import org.spotube.spotube.core.ui.misc.LocalReducedMotion
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.CollectionsSlots
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.track_row_paused
import spotube.composeapp.generated.resources.track_row_playing
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

private val RestingHeights = floatArrayOf(0.55f, 1f, 0.75f)
private val PausedHeights = floatArrayOf(0.35f, 0.6f, 0.45f)

/** Level bars for "this is what is playing". They move only while it plays and motion is allowed. */
@Composable
fun PlayingIndicator(
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
) {
    val look = AppComponents.slot(CollectionsSlots.PlayingIndicator)[AppState.Default]
    val moving = isPlaying && !LocalReducedMotion.current
    val phase = if (moving) rememberPhase(look.periodMillis) else null
    val description = stringResource(if (isPlaying) Res.string.track_row_playing else Res.string.track_row_paused)
    val tint = if (color.isSpecified) color else look.color

    Canvas(
        modifier
            .size(look.barWidth * look.bars + look.gap * (look.bars - 1), look.height)
            .semantics { contentDescription = description },
    ) {
        val barWidth = look.barWidth.toPx()
        val step = barWidth + look.gap.toPx()
        repeat(look.bars) { bar ->
            val level =
                when {
                    // Read in the draw phase, so a moving indicator never recomposes its row.
                    phase != null -> 0.25f + 0.75f * abs(sin(PI * (phase.value + bar * 0.37f))).toFloat()

                    isPlaying -> RestingHeights[bar % RestingHeights.size]

                    else -> PausedHeights[bar % PausedHeights.size]
                }
            val height = size.height * level
            drawRoundRect(
                color = tint,
                topLeft = Offset(bar * step, size.height - height),
                size = Size(barWidth, height),
                cornerRadius = CornerRadius(barWidth / 2f),
            )
        }
    }
}

@Composable
private fun rememberPhase(periodMillis: Int): State<Float> =
    rememberInfiniteTransition().animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(periodMillis, easing = LinearEasing), RepeatMode.Restart),
    )
