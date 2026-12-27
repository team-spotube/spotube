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

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import com.composeunstyled.currentWindowWidthBreakpoint
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.imageResource
import org.spotube.millennium.adaptive.WindowBreakpoints
import org.spotube.millennium.theme.MillenniumTheme
import org.spotube.spotube.core.ui.image.dominantColor
import org.spotube.spotube.core.ui.image.rememberArtworkColor
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.CollectionsSlots

/** WCAG AA for body text. */
private const val MIN_TEXT_CONTRAST = 4.5f
private const val SAMPLES_PER_SIDE = 32

internal fun contrast(
    a: Color,
    b: Color,
): Float {
    val first = a.luminance()
    val second = b.luminance()
    return (maxOf(first, second) + 0.05f) / (minOf(first, second) + 0.05f)
}

/**
 * How strongly [tint] may be mixed into [background], up to [strength], with [text] on top staying readable.
 * A theme whose text is already below AA on the plain background isn't made any worse than it is.
 */
internal fun readableTintStrength(
    tint: Color,
    background: Color,
    text: Color,
    strength: Float,
): Float {
    val opaqueText = text.compositeOver(background)
    val required = minOf(MIN_TEXT_CONTRAST, contrast(opaqueText, background))
    var mixed = strength.coerceIn(0f, 1f)
    repeat(24) {
        if (contrast(opaqueText, tint.copy(alpha = mixed).compositeOver(background)) >= required) return mixed
        mixed *= 0.85f
    }
    return 0f
}

/** The dominant colour of a bundled picture, which [rememberArtworkColor] can't load. */
@Composable
private fun rememberResourceColor(resource: DrawableResource): Color? {
    val bitmap: ImageBitmap = imageResource(resource)
    return remember(bitmap) {
        val pixels = bitmap.toPixelMap()
        val stepX = (pixels.width / SAMPLES_PER_SIDE).coerceAtLeast(1)
        val stepY = (pixels.height / SAMPLES_PER_SIDE).coerceAtLeast(1)
        val sample =
            buildList {
                for (y in 0 until pixels.height step stepY) {
                    for (x in 0 until pixels.width step stepX) add(pixels[x, y].toArgb())
                }
            }
        dominantColor(sample.toIntArray())
    }
}

/**
 * The artwork's colour washing down from the top of a collection page. It is painted behind the page and
 * moves with [listState]'s first item, so it needs no recomposition while scrolling.
 */
@Composable
fun Modifier.collectionBackdrop(
    artworkModel: Any?,
    listState: LazyListState,
    artworkResource: DrawableResource? = null,
): Modifier {
    val look = AppComponents.slot(CollectionsSlots.Backdrop)[AppState.Default]
    val colors = MillenniumTheme.colors
    val compact = currentWindowWidthBreakpoint() isBelow WindowBreakpoints.Medium
    val artwork by rememberArtworkColor(artworkModel)
    val resource = artworkResource?.let { rememberResourceColor(it) }
    val source = artwork ?: resource

    val target =
        if (source == null) {
            look.neutralColor
        } else {
            source.copy(alpha = readableTintStrength(source, colors.background, colors.muted, look.strength))
        }
    val tint by animateColorAsState(target, tween(look.fadeMillis))
    val height = if (compact) look.compactHeight else look.height

    return drawBehind {
        if (look.strength <= 0f || listState.firstVisibleItemIndex > 0) return@drawBehind
        val full = height.toPx()
        val top = -listState.firstVisibleItemScrollOffset.toFloat()
        val bottom = top + full
        if (bottom <= 0f) return@drawBehind
        drawRect(
            brush =
                Brush.verticalGradient(
                    0f to tint,
                    0.55f to tint.copy(alpha = tint.alpha * 0.55f),
                    1f to tint.copy(alpha = 0f),
                    startY = top,
                    endY = bottom,
                ),
            topLeft = Offset.Zero,
            size = Size(size.width, bottom),
        )
    }
}
