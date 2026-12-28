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

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import org.spotube.millennium.composables.MillenniumSlider
import org.spotube.millennium.theme.MillenniumTheme
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.NowPlayingSlots

@Composable
private fun rememberBufferingShimmerState(
    label: String,
    millis: Int,
): State<Float> {
    val transition = rememberInfiniteTransition(label = label)
    return transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec =
            infiniteRepeatable(
                animation = tween(durationMillis = millis, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
        label = "bufferingShimmer",
    )
}

/**
 * A seek bar with a YouTube-style buffered track and indeterminate buffering shimmer.
 *
 * [MillenniumSlider] paints an opaque track, so the buffered segment and shimmer are drawn as a
 * non-pointer-consuming overlay on top of its unfilled portion. The geometry mirrors the default
 * Millennium slider (12dp thumb inset, 44dp touch target) so the overlay lines up with the track.
 */
@Composable
fun PlayerSeekBar(
    value: Float,
    bufferedProgress: Float,
    isBuffering: Boolean,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    enabled: Boolean,
    label: String,
    modifier: Modifier = Modifier,
) {
    val played = value.coerceIn(0f, 1f)
    val buffered = bufferedProgress.coerceIn(0f, 1f)
    val look = AppComponents.slot(NowPlayingSlots.SeekBar)[AppState.Default]
    val halfThumb = MillenniumTheme.sliderTheme.states.default.thumbSize / 2
    val shimmerState = if (isBuffering) rememberBufferingShimmerState("playerSeekShimmer", look.shimmerMillis) else null

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        MillenniumSlider(
            value = value,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            enabled = enabled,
            label = label,
            modifier = Modifier.fillMaxWidth(),
        )
        Canvas(modifier = Modifier.matchParentSize()) {
            val trackInset = halfThumb.toPx()
            val barHeight = look.overlayHeight.toPx()
            val trackLeft = trackInset
            val trackRight = size.width - trackInset
            val trackWidth = trackRight - trackLeft
            if (trackWidth <= 0f || size.height <= 0f) return@Canvas

            val centerY = size.height / 2f
            val barTop = centerY - barHeight / 2f
            val cornerRadius = CornerRadius(barHeight / 2f, barHeight / 2f)
            val playedX = trackLeft + trackWidth * played
            val bufferedX = trackLeft + trackWidth * buffered
            // Start past the thumb so the overlay never paints over it.
            val overlayStartX = (playedX + trackInset).coerceAtMost(trackRight)

            if (bufferedX > overlayStartX) {
                drawRoundRect(
                    color = look.bufferedColor,
                    topLeft = Offset(overlayStartX, barTop),
                    size = Size(bufferedX - overlayStartX, barHeight),
                    cornerRadius = cornerRadius,
                )
            }

            if (isBuffering && overlayStartX < trackRight) {
                val shimmer = shimmerState?.value ?: 0f
                val bandWidth = trackWidth * 0.35f
                val travel = trackWidth + bandWidth
                val bandStart = trackLeft - bandWidth + travel * shimmer
                val bandEnd = bandStart + bandWidth
                val sweep =
                    Brush.horizontalGradient(
                        colors =
                            listOf(
                                Color.Transparent,
                                look.shimmerColor,
                                Color.Transparent,
                            ),
                        startX = bandStart,
                        endX = bandEnd,
                    )
                clipRect(
                    left = overlayStartX,
                    top = barTop,
                    right = trackRight,
                    bottom = barTop + barHeight,
                ) {
                    drawRoundRect(
                        brush = sweep,
                        topLeft = Offset(trackLeft, barTop),
                        size = Size(trackWidth, barHeight),
                        cornerRadius = cornerRadius,
                    )
                }
            }
        }
    }
}

/**
 * A slim YouTube-style progress bar for the compact floating player: background track, buffered
 * fill, played fill, plus an indeterminate shimmer sweep while buffering.
 */
@Composable
fun PlayerLinearProgressBar(
    progress: Float,
    bufferedProgress: Float,
    isBuffering: Boolean,
    modifier: Modifier = Modifier,
) {
    val played = progress.coerceIn(0f, 1f)
    val buffered = bufferedProgress.coerceIn(0f, 1f)
    val look = AppComponents.slot(NowPlayingSlots.ProgressLine)[AppState.Default]
    val shimmerState = if (isBuffering) rememberBufferingShimmerState("playerLinearShimmer", look.shimmerMillis) else null

    Canvas(modifier = modifier) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        val cornerRadius = CornerRadius(size.height / 2f, size.height / 2f)
        drawRoundRect(
            color = look.trackColor,
            size = size,
            cornerRadius = cornerRadius,
        )
        if (buffered > 0f) {
            drawRoundRect(
                color = look.bufferedColor,
                size = Size(size.width * buffered, size.height),
                cornerRadius = cornerRadius,
            )
        }
        if (played > 0f) {
            drawRoundRect(
                color = look.playedColor,
                size = Size(size.width * played, size.height),
                cornerRadius = cornerRadius,
            )
        }
        if (isBuffering) {
            val shimmer = shimmerState?.value ?: 0f
            val bandWidth = size.width * 0.35f
            val travel = size.width + bandWidth
            val bandStart = -bandWidth + travel * shimmer
            val bandEnd = bandStart + bandWidth
            val sweep =
                Brush.horizontalGradient(
                    colors =
                        listOf(
                            Color.Transparent,
                            look.shimmerColor,
                            Color.Transparent,
                        ),
                    startX = bandStart,
                    endX = bandEnd,
                )
            drawRoundRect(
                brush = sweep,
                size = size,
                cornerRadius = cornerRadius,
            )
        }
    }
}
