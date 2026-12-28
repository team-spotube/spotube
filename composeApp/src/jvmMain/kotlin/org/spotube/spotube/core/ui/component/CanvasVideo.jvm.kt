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

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import uniffi.compose_app.RustCanvasVideoPlayer
import kotlin.math.max
import kotlin.math.roundToInt

@Composable
actual fun CanvasVideo(
    url: String,
    modifier: Modifier,
) {
    val player = remember(url) { RustCanvasVideoPlayer(url) }
    var frame by remember(url) { mutableStateOf<ImageBitmap?>(null) }

    DisposableEffect(player) {
        onDispose {
            player.release()
            player.close()
        }
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(player, lifecycle) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> player.setPaused(false)
                    Lifecycle.Event.ON_STOP -> player.setPaused(true)
                    else -> Unit
                }
            }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(player) {
        var lastSequence = 0uL
        while (true) {
            withFrameNanos { }
            val next = player.nextFrame(lastSequence) ?: continue
            lastSequence = next.sequence
            val w = next.width.toInt()
            val h = next.height.toInt()
            if (w > 0 && h > 0 && next.bgra.size == w * h * 4) {
                val info = ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.OPAQUE)
                frame = Image.makeRaster(info, next.bgra, w * 4).toComposeImageBitmap()
            }
        }
    }

    val videoAlpha by animateFloatAsState(
        targetValue = if (frame != null) 1f else 0f,
        animationSpec = tween(durationMillis = 300),
    )

    Canvas(modifier.clipToBounds().alpha(videoAlpha)) {
        val image = frame ?: return@Canvas
        val scale = max(size.width / image.width, size.height / image.height)
        val dst = IntSize((image.width * scale).roundToInt(), (image.height * scale).roundToInt())
        val offset =
            IntOffset(
                ((size.width - dst.width) / 2f).roundToInt(),
                ((size.height - dst.height) / 2f).roundToInt(),
            )
        clipRect(0f, 0f, size.width, size.height) {
            drawImage(image, dstOffset = offset, dstSize = dst)
        }
    }
}
