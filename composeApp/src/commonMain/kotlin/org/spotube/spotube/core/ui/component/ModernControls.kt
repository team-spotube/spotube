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

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.composables.MillenniumBarsLoader
import org.spotube.millennium.theme.MillenniumTheme
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxPause
import org.spotube.spotube.resources.iconsax.IconsaxPlay
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.player_pause_content_description
import spotube.composeapp.generated.resources.player_play_content_description
import kotlin.math.roundToInt

enum class ModernCircleButtonStyle {
    /** High-contrast solid circular button (e.g. primary Play/Pause). */
    Primary,

    /** Accent-filled circular button for primary actions like Add/Paste. */
    Accent,

    /** Subtle translucent surface pill with hairline border (e.g. Add to Queue on artwork). */
    Tonal,

    /** Borderless subtle hover-wash icon button. */
    Quiet,
}

/**
 * Clean, flat modern circular action button replacing retro glossy gel orbs across the app.
 */
@Composable
fun ModernCircleActionButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: ModernCircleButtonStyle = ModernCircleButtonStyle.Primary,
    size: Dp = 36.dp,
    enabled: Boolean = true,
    loading: Boolean = false,
    content: @Composable (tint: Color) -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isPressed by interactionSource.collectIsPressedAsState()
    val active = enabled && !loading
    val scale by animateFloatAsState(
        targetValue = when {
            !active -> 1f
            isPressed -> 0.93f
            isHovered -> 1.07f
            else -> 1f
        },
        animationSpec = tween(120),
        label = "modern-circle-scale"
    )

    val colors = MillenniumTheme.colors
    val backgroundColor = when (style) {
        ModernCircleButtonStyle.Primary -> AppTheme.colors.onSurface
        ModernCircleButtonStyle.Accent -> AppTheme.colors.primary
        ModernCircleButtonStyle.Tonal -> if (isHovered && active) colors.raised else colors.surface.copy(alpha = 0.88f)
        ModernCircleButtonStyle.Quiet -> if (isHovered && active) AppTheme.colors.onSurface.copy(alpha = 0.10f) else Color.Transparent
    }
    val foregroundColor = when (style) {
        ModernCircleButtonStyle.Primary -> AppTheme.colors.background
        ModernCircleButtonStyle.Accent -> AppTheme.colors.onPrimary
        ModernCircleButtonStyle.Tonal -> AppTheme.colors.onSurface
        ModernCircleButtonStyle.Quiet -> AppTheme.colors.onSurface
    }
    val borderColor = when (style) {
        ModernCircleButtonStyle.Tonal -> colors.border.copy(alpha = if (isHovered && active) 0.9f else 0.55f)
        else -> Color.Transparent
    }
    val elevation = when {
        !active -> 0.dp
        style == ModernCircleButtonStyle.Primary || style == ModernCircleButtonStyle.Accent -> if (isHovered) 6.dp else 2.dp
        style == ModernCircleButtonStyle.Tonal -> if (isHovered) 4.dp else 1.dp
        else -> 0.dp
    }

    Box(
        modifier = modifier
            .size(size)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                alpha = if (enabled) 1f else 0.42f
            }
            .then(if (elevation > 0.dp) Modifier.shadow(elevation = elevation, shape = CircleShape, clip = false) else Modifier)
            .clip(CircleShape)
            .background(backgroundColor)
            .then(if (borderColor != Color.Transparent) Modifier.border(1.dp, borderColor, CircleShape) else Modifier)
            .hoverable(interactionSource, enabled = active)
            .then(if (active) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = active,
                role = Role.Button,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        if (loading) {
            MillenniumBarsLoader(size = (size * 0.48f).coerceIn(14.dp, 24.dp))
        } else {
            content(foregroundColor)
        }
    }
}

/**
 * Convenience overload for an icon-only [ModernCircleActionButton].
 */
@Composable
fun ModernCircleIconButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: ModernCircleButtonStyle = ModernCircleButtonStyle.Tonal,
    size: Dp = 36.dp,
    iconSize: Dp = (size * 0.48f).coerceIn(14.dp, 24.dp),
    tintOverride: Color? = null,
    enabled: Boolean = true,
    loading: Boolean = false,
) {
    ModernCircleActionButton(
        onClick = onClick,
        modifier = modifier,
        style = style,
        size = size,
        enabled = enabled,
        loading = loading
    ) { defaultTint ->
        AppIcon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tintOverride ?: defaultTint,
            modifier = Modifier.size(iconSize)
        )
    }
}

/**
 * Modern high-contrast circular Play/Pause button with smooth icon morph and tactile spring scale.
 */
@Composable
fun ModernPlayButton(
    isPlaying: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    iconSize: Dp = (size * 0.5f).coerceIn(16.dp, 30.dp),
    enabled: Boolean = true,
    loading: Boolean = false,
) {
    ModernCircleActionButton(
        onClick = onClick,
        modifier = modifier,
        style = ModernCircleButtonStyle.Primary,
        size = size,
        enabled = enabled,
        loading = loading
    ) { fgColor ->
        AnimatedContent(
            targetState = isPlaying,
            transitionSpec = {
                (fadeIn(tween(140)) + scaleIn(initialScale = 0.8f, animationSpec = tween(140))) togetherWith
                    (fadeOut(tween(110)) + scaleOut(targetScale = 0.8f, animationSpec = tween(110)))
            },
            label = "modern-play-pause"
        ) { showPause ->
            AppIcon(
                imageVector = if (showPause) Iconsax.IconsaxPause else Iconsax.IconsaxPlay,
                contentDescription = stringResource(
                    if (showPause) Res.string.player_pause_content_description
                    else Res.string.player_play_content_description
                ),
                tint = fgColor,
                modifier = Modifier.size(iconSize)
            )
        }
    }
}

private const val SLIDER_SHIMMER_DURATION_MILLIS = 1200

@Composable
private fun rememberSliderShimmerState(label: String): State<Float> {
    val transition = rememberInfiniteTransition(label = label)
    return transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = SLIDER_SHIMMER_DURATION_MILLIS, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "sliderShimmer"
    )
}

/**
 * Sleek flat modern slider supporting arbitrary [valueRange], discrete [steps], buffered progress,
 * buffering shimmer, and optional hover-revealed or always-visible circular thumb.
 */
@Composable
fun ModernSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    onValueChangeFinished: () -> Unit = {},
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    bufferedProgress: Float = 0f,
    isBuffering: Boolean = false,
    alwaysShowThumb: Boolean = true,
    accentRest: Boolean = false,
) {
    val span = (valueRange.endInclusive - valueRange.start).takeIf { it > 0f } ?: 1f
    val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)
    val buffered = bufferedProgress.coerceIn(0f, 1f)

    fun snapValue(rawFraction: Float): Float {
        val clamped = rawFraction.coerceIn(0f, 1f)
        val snappedFraction = if (steps > 0) {
            val segments = steps + 1
            (clamped * segments).roundToInt().toFloat() / segments.toFloat()
        } else {
            clamped
        }
        return (valueRange.start + snappedFraction * span).coerceIn(valueRange.start, valueRange.endInclusive)
    }

    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    var isDragging by remember { mutableStateOf(false) }
    val isActive = enabled && (isHovered || isDragging)

    val latestOnValueChange by rememberUpdatedState(onValueChange)
    val latestOnValueChangeFinished by rememberUpdatedState(onValueChangeFinished)
    val latestEnabled by rememberUpdatedState(enabled)

    val barHeight by animateDpAsState(
        targetValue = if (isActive) 5.dp else 4.dp,
        animationSpec = tween(140),
        label = "modern-slider-height"
    )
    val thumbScale by animateFloatAsState(
        targetValue = when {
            !enabled && !alwaysShowThumb -> 0f
            !enabled -> 0.85f
            isDragging -> 1.15f
            isHovered || alwaysShowThumb -> 1f
            else -> 0f
        },
        animationSpec = tween(150),
        label = "modern-slider-thumb"
    )
    val activeFillColor by animateColorAsState(
        targetValue = when {
            !enabled -> AppTheme.colors.onSurfaceVariant.copy(alpha = 0.4f)
            isActive || accentRest -> AppTheme.colors.primary
            else -> AppTheme.colors.onSurface
        },
        animationSpec = tween(150),
        label = "modern-slider-color"
    )
    val trackColor = AppTheme.colors.onSurface.copy(alpha = if (enabled) 0.14f else 0.08f)
    val bufferedColor = AppTheme.colors.onSurface.copy(alpha = 0.24f)
    val thumbColor = if (enabled) AppTheme.colors.onSurface else AppTheme.colors.onSurfaceVariant
    val thumbShadow = Color.Black.copy(alpha = 0.32f)
    val shimmerState = if (isBuffering) rememberSliderShimmerState("modernSliderShimmer") else null

    Box(
        modifier = modifier
            .height(24.dp)
            .hoverable(interactionSource = interactionSource, enabled = enabled)
            .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
            .semantics {
                contentDescription = label
                progressBarRangeInfo = ProgressBarRangeInfo(value.coerceIn(valueRange.start, valueRange.endInclusive), valueRange, steps)
                if (enabled) {
                    setProgress { target ->
                        val f = ((target - valueRange.start) / span).coerceIn(0f, 1f)
                        latestOnValueChange(snapValue(f))
                        latestOnValueChangeFinished()
                        true
                    }
                }
            }
            .pointerInput(enabled, valueRange, steps) {
                if (!enabled) return@pointerInput
                detectTapGestures { offset ->
                    val pad = 7.dp.toPx()
                    val trackWidth = (size.width - pad * 2f).coerceAtLeast(1f)
                    latestOnValueChange(snapValue((offset.x - pad) / trackWidth))
                    latestOnValueChangeFinished()
                }
            }
            .pointerInput(enabled, valueRange, steps) {
                if (!enabled) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        isDragging = true
                        val pad = 7.dp.toPx()
                        val trackWidth = (size.width - pad * 2f).coerceAtLeast(1f)
                        latestOnValueChange(snapValue((offset.x - pad) / trackWidth))
                    },
                    onDragEnd = {
                        isDragging = false
                        latestOnValueChangeFinished()
                    },
                    onDragCancel = {
                        isDragging = false
                        latestOnValueChangeFinished()
                    },
                    onHorizontalDrag = { change, _ ->
                        if (!latestEnabled) return@detectHorizontalDragGestures
                        change.consume()
                        val pad = 7.dp.toPx()
                        val trackWidth = (size.width - pad * 2f).coerceAtLeast(1f)
                        latestOnValueChange(snapValue((change.position.x - pad) / trackWidth))
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxWidth().height(24.dp)) {
            val horizontalPad = 7.dp.toPx()
            val trackLeft = horizontalPad
            val trackRight = size.width - horizontalPad
            val trackWidth = trackRight - trackLeft
            if (trackWidth <= 0f || size.height <= 0f) return@Canvas

            val heightPx = barHeight.toPx()
            val centerY = size.height / 2f
            val barTop = centerY - heightPx / 2f
            val corner = CornerRadius(heightPx / 2f, heightPx / 2f)

            drawRoundRect(
                color = trackColor,
                topLeft = Offset(trackLeft, barTop),
                size = Size(trackWidth, heightPx),
                cornerRadius = corner
            )

            if (buffered > fraction && buffered > 0f) {
                drawRoundRect(
                    color = bufferedColor,
                    topLeft = Offset(trackLeft, barTop),
                    size = Size(trackWidth * buffered, heightPx),
                    cornerRadius = corner
                )
            }

            if (fraction > 0f) {
                drawRoundRect(
                    color = activeFillColor,
                    topLeft = Offset(trackLeft, barTop),
                    size = Size(trackWidth * fraction, heightPx),
                    cornerRadius = corner
                )
            }

            if (isBuffering) {
                val shimmer = shimmerState?.value ?: 0f
                val bandWidth = trackWidth * 0.35f
                val travel = trackWidth + bandWidth
                val bandStart = trackLeft - bandWidth + travel * shimmer
                val bandEnd = bandStart + bandWidth
                val sweep = Brush.horizontalGradient(
                    colors = listOf(
                        Color.Transparent,
                        activeFillColor.copy(alpha = 0.45f),
                        Color.Transparent
                    ),
                    startX = bandStart,
                    endX = bandEnd
                )
                clipRect(
                    left = trackLeft,
                    top = barTop,
                    right = trackRight,
                    bottom = barTop + heightPx
                ) {
                    drawRoundRect(
                        brush = sweep,
                        topLeft = Offset(trackLeft, barTop),
                        size = Size(trackWidth, heightPx),
                        cornerRadius = corner
                    )
                }
            }

            if (thumbScale > 0.02f) {
                val thumbX = trackLeft + trackWidth * fraction
                val radius = 6.dp.toPx() * thumbScale
                drawCircle(
                    color = thumbShadow,
                    radius = radius + 1.dp.toPx(),
                    center = Offset(thumbX, centerY + 0.75.dp.toPx())
                )
                drawCircle(
                    color = thumbColor,
                    radius = radius,
                    center = Offset(thumbX, centerY)
                )
            }
        }
    }
}
