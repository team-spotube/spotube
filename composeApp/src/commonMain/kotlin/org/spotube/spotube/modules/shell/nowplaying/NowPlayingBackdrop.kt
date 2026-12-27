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

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import org.spotube.millennium.theme.MillenniumTheme
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.NowPlayingSlots

private const val TONE_STEPS = 20

/** WCAG contrast ratio of two opaque colours. */
internal fun contrastRatio(
    a: Color,
    b: Color,
): Float {
    val first = a.luminance() + 0.05f
    val second = b.luminance() + 0.05f
    return maxOf(first, second) / minOf(first, second)
}

/**
 * [artwork] toned towards white or black, no more than needed for every one of [texts] to reach [minContrast]
 * once the colour covers [background] at [strength]. The hue stays the artwork's.
 */
internal fun readableTint(
    artwork: Color,
    background: Color,
    texts: List<Color>,
    strength: Float,
    minContrast: Float,
): Color {
    val pole = if (background.luminance() > 0.5f) Color.White else Color.Black
    var tint = artwork
    for (step in 0..TONE_STEPS) {
        tint = lerp(artwork, pole, step.toFloat() / TONE_STEPS)
        val shown = mix(background, tint, strength)
        if (texts.all { contrastRatio(it, shown) >= minContrast }) return tint
    }
    return tint
}

/** What drawing [over] at [alpha] on [base] gives (blending happens in sRGB, unlike [lerp]). */
private fun mix(
    base: Color,
    over: Color,
    alpha: Float,
) = Color(
    red = base.red + (over.red - base.red) * alpha,
    green = base.green + (over.green - base.green) * alpha,
    blue = base.blue + (over.blue - base.blue) * alpha,
)

/** The colour to wash a surface with for [artwork], animated between tracks; transparent without one. */
@Composable
internal fun animatedArtworkTint(
    artwork: Color?,
    surface: Color,
    texts: List<Color>,
    strength: Float,
    minContrast: Float,
    millis: Int,
): Color {
    val tint =
        remember(artwork, surface, texts, strength, minContrast) {
            artwork
                ?.takeIf { strength > 0f }
                ?.let { readableTint(it, surface, texts, strength, minContrast).copy(alpha = strength) }
                ?: surface.copy(alpha = 0f)
        }
    val shown by animateColorAsState(tint, tween(millis), label = "artworkTint")
    return shown
}

/**
 * Washes the top of a Now Playing view in the artwork's colour, fading into the background under it. It moves up by
 * [scrolled] pixels, so what stands below the wash stays below it. [mutedOnWash] when muted text stands on it as well:
 * that leaves less room for the colour.
 */
@Composable
internal fun Modifier.artworkBackdrop(
    artwork: Color?,
    mutedOnWash: Boolean = false,
    scrolled: () -> Int = { 0 },
): Modifier {
    val colors = MillenniumTheme.colors
    val look = AppComponents.slot(NowPlayingSlots.Backdrop)[AppState.Default]
    val tint =
        animatedArtworkTint(artwork, colors.background, if (mutedOnWash) listOf(colors.text, colors.muted) else listOf(colors.text), look.tintStrength, look.minContrast, look.colorMillis)
    return drawBehind {
        translate(top = -scrolled().toFloat()) {
            drawRect(Brush.verticalGradient(0f to tint, look.fadeStop to tint.copy(alpha = 0f)))
        }
    }
}
