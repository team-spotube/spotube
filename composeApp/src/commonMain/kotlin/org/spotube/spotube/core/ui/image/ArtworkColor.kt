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

package org.spotube.spotube.core.ui.image

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.Color
import coil3.Image
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Scale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val SAMPLE_SIZE = 32
private const val HUE_BUCKETS = 24
private const val MIN_SATURATION = 0.18f
private const val MIN_VALUE = 0.12f

/** Share of the picture that must be colourful before it counts as having a colour at all. */
private const val MIN_COLOURFUL_SHARE = 0.04f

/** ARGB pixels of a small decoded image. */
internal expect fun Image.argbPixels(): IntArray

/** Asks for a bitmap whose pixels can be read (Android decodes into GPU memory by default). */
internal expect fun ImageRequest.Builder.readablePixels(): ImageRequest.Builder

/**
 * The artwork's own colour, for tinting what surrounds it; null while loading and for artwork without one
 * (black and white covers), where callers fall back to the theme's colours. It is the raw colour: blend it
 * with a theme colour and check text contrast before drawing on it.
 *
 * The previous artwork's colour stays until the new one is known, so animating it never flashes through null.
 */
@Composable
fun rememberArtworkColor(model: Any?): State<Color?> {
    val context = LocalPlatformContext.current
    return produceState<Color?>(null, model) {
        value =
            if (model == null) {
                null
            } else {
                val request =
                    ImageRequest
                        .Builder(context)
                        .data(model)
                        .size(SAMPLE_SIZE)
                        .scale(Scale.FILL)
                        .readablePixels()
                        .build()
                val image = (SingletonImageLoader.get(context).execute(request) as? SuccessResult)?.image
                image?.let { withContext(Dispatchers.Default) { runCatching { dominantColor(it.argbPixels()) }.getOrNull() } }
            }
    }
}

/**
 * The hue covering most of the picture, weighted towards vivid pixels, averaged over its bucket. Null when
 * hardly anything in it is colourful.
 */
internal fun dominantColor(pixels: IntArray): Color? {
    if (pixels.isEmpty()) return null
    val weight = FloatArray(HUE_BUCKETS)
    val red = FloatArray(HUE_BUCKETS)
    val green = FloatArray(HUE_BUCKETS)
    val blue = FloatArray(HUE_BUCKETS)
    var colourful = 0
    for (pixel in pixels) {
        val r = (pixel shr 16 and 0xFF) / 255f
        val g = (pixel shr 8 and 0xFF) / 255f
        val b = (pixel and 0xFF) / 255f
        val max = maxOf(r, g, b)
        val delta = max - minOf(r, g, b)
        val saturation = if (max == 0f) 0f else delta / max
        if (saturation < MIN_SATURATION || max < MIN_VALUE) continue
        colourful++
        val sector =
            when (max) {
                r -> ((g - b) / delta + 6f) % 6f
                g -> (b - r) / delta + 2f
                else -> (r - g) / delta + 4f
            }
        val bucket = (sector / 6f * HUE_BUCKETS).toInt().coerceIn(0, HUE_BUCKETS - 1)
        val w = saturation * max
        weight[bucket] += w
        red[bucket] += r * w
        green[bucket] += g * w
        blue[bucket] += b * w
    }
    if (colourful < pixels.size * MIN_COLOURFUL_SHARE) return null
    val best = weight.indices.maxBy { weight[it] }
    val total = weight[best]
    return Color(red[best] / total, green[best] / total, blue[best] / total)
}
