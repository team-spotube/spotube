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
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import org.spotube.millennium.theme.MillenniumTheme
import org.spotube.spotube.core.ui.theming.isLightAppearance

/**
 * Renders a soft, blurred artwork-reactive ambient backdrop that smoothly crossfades when [model]
 * changes and blends into [baseColor] so foreground text and controls always stay legible in both
 * light and dark themes.
 *
 * On platforms where [BlurEffect] is unavailable (Android < 12), the low opacity and multi-stop
 * scrim still produce a smooth tinted wash without hurting readability.
 */
@Composable
fun AmbientArtworkBackdrop(
    model: Any?,
    modifier: Modifier = Modifier,
    baseColor: Color = MillenniumTheme.colors.background,
    blurRadius: Dp = 56.dp,
    intensity: Float = 1f,
    topScrimAlpha: Float? = null,
    midScrimAlpha: Float? = null,
    bottomScrimAlpha: Float = 1f,
) {
    val isLight = isLightAppearance()
    val effectiveTop = topScrimAlpha ?: if (isLight) 0.72f else 0.56f
    val effectiveMid = midScrimAlpha ?: if (isLight) 0.88f else 0.78f
    val imageAlpha = (if (isLight) 0.42f else 0.55f) * intensity.coerceIn(0f, 1.5f)
    val accentGlow = MillenniumTheme.colors.accent.copy(alpha = (if (isLight) 0.08f else 0.14f) * intensity)

    Box(modifier = modifier.clipToBounds()) {
        // Subtle accent halo fallback even when no artwork is loaded.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to accentGlow,
                        0.65f to Color.Transparent,
                        1f to Color.Transparent
                    )
                )
        )

        AnimatedContent(
            targetState = model,
            transitionSpec = { fadeIn(tween(420)) togetherWith fadeOut(tween(420)) },
            label = "ambient-artwork-backdrop"
        ) { targetModel ->
            if (targetModel != null && (targetModel !is String || targetModel.isNotBlank())) {
                AsyncImage(
                    model = targetModel,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            alpha = imageAlpha
                            scaleX = 1.35f
                            scaleY = 1.35f
                            val radiusPx = blurRadius.toPx()
                            if (radiusPx > 0f) {
                                renderEffect = BlurEffect(radiusPx, radiusPx, TileMode.Clamp)
                            }
                        }
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to baseColor.copy(alpha = effectiveTop),
                        0.55f to baseColor.copy(alpha = effectiveMid),
                        1f to baseColor.copy(alpha = bottomScrimAlpha)
                    )
                )
        )
    }
}
