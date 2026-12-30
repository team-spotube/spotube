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

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.spotube.spotube.core.ui.theming.AppTheme

/**
 * Compact 3-bar equalizer indicator for the currently playing track or collection.
 * Only starts its infinite transition while [isPlaying] is true; pauses into a calm resting state
 * when playback is paused.
 */
@Composable
fun PlayingEqualizerBars(
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    color: Color = AppTheme.colors.primary,
    size: Dp = 14.dp,
) {
    val bar1: Float
    val bar2: Float
    val bar3: Float

    if (isPlaying) {
        val transition = rememberInfiniteTransition(label = "playing-eq")
        bar1 = transition.animateFloat(
            initialValue = 0.25f,
            targetValue = 0.92f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 480, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "eq-bar-1"
        ).value
        bar2 = transition.animateFloat(
            initialValue = 0.88f,
            targetValue = 0.28f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 390, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "eq-bar-2"
        ).value
        bar3 = transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 540, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "eq-bar-3"
        ).value
    } else {
        bar1 = 0.34f
        bar2 = 0.56f
        bar3 = 0.30f
    }

    Canvas(modifier = modifier.size(size)) {
        val gap = this.size.width * 0.16f
        val barWidth = (this.size.width - gap * 2f) / 3f
        val radius = CornerRadius(barWidth / 2f, barWidth / 2f)
        val heights = floatArrayOf(bar1, bar2, bar3)
        for (i in 0..2) {
            val h = (this.size.height * heights[i]).coerceAtLeast(barWidth)
            val left = i * (barWidth + gap)
            drawRoundRect(
                color = color,
                topLeft = Offset(left, this.size.height - h),
                size = Size(barWidth, h),
                cornerRadius = radius
            )
        }
    }
}
