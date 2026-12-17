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

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.spotube.spotube.core.generated.VLCBundleLoaderGenerated
import uk.co.caprica.vlcj.factory.MediaPlayerFactory
import uk.co.caprica.vlcj.factory.discovery.NativeDiscovery
import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormat
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormatCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.RenderCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.format.RV32BufferFormat
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.roundToInt

actual val CanvasVideoSupported: Boolean = true

/**
 * The music player's VLC instance runs with `--no-video`, so canvases get their own: no audio,
 * frames go to a callback surface and are drawn by Compose.
 */
private val canvasFactory: MediaPlayerFactory by lazy {
    VLCBundleLoaderGenerated.getVerifiedPath()
    MediaPlayerFactory(null as NativeDiscovery?, "--no-audio", "--no-osd", "--no-snapshot-preview", "--quiet")
}

@Composable
actual fun CanvasVideo(url: String, modifier: Modifier) {
    var frame by remember(url) { mutableStateOf<ImageBitmap?>(null) }

    DisposableEffect(url) {
        val player = canvasFactory.mediaPlayers().newEmbeddedMediaPlayer()
        var pixels = ByteArray(0)
        var info: ImageInfo? = null
        val format = object : BufferFormatCallback {
            override fun getBufferFormat(sourceWidth: Int, sourceHeight: Int): BufferFormat {
                info = ImageInfo(sourceWidth, sourceHeight, ColorType.BGRA_8888, ColorAlphaType.PREMUL)
                return RV32BufferFormat(sourceWidth, sourceHeight)
            }

            override fun newFormatSize(bufferWidth: Int, bufferHeight: Int, displayWidth: Int, displayHeight: Int) = Unit
            override fun allocatedBuffers(buffers: Array<ByteBuffer>) = Unit
        }
        val render = object : RenderCallback {
            override fun lock(mediaPlayer: MediaPlayer) = Unit

            override fun display(
                mediaPlayer: MediaPlayer,
                nativeBuffers: Array<ByteBuffer>,
                bufferFormat: BufferFormat,
                displayWidth: Int,
                displayHeight: Int
            ) {
                val imageInfo = info ?: return
                val source = nativeBuffers[0]
                // Rows can be padded: copy pitch * lines bytes and let Skia skip the padding.
                val pitch = bufferFormat.pitches[0]
                val size = pitch * bufferFormat.lines[0]
                if (pixels.size != size) pixels = ByteArray(size)
                if (source.remaining() < size) return
                source.get(pixels, 0, size)
                source.rewind()
                frame = Image.makeRaster(imageInfo, pixels.copyOf(), pitch).toComposeImageBitmap()
            }

            override fun unlock(mediaPlayer: MediaPlayer) = Unit
        }
        player.videoSurface().set(canvasFactory.videoSurfaces().newVideoSurface(format, render, true))
        player.controls().setRepeat(true)
        player.media().play(url)

        onDispose {
            // Releasing waits for libVLC's threads; never block the UI thread on it.
            Thread {
                runCatching { player.controls().stop() }
                runCatching { player.release() }
            }.apply { isDaemon = true; name = "canvas-video-release" }.start()
        }
    }

    Canvas(modifier.clipToBounds()) {
        val image = frame ?: return@Canvas
        val scale = max(size.width / image.width, size.height / image.height)
        val dst = IntSize((image.width * scale).roundToInt(), (image.height * scale).roundToInt())
        val offset = IntOffset(((size.width - dst.width) / 2).roundToInt(), ((size.height - dst.height) / 2).roundToInt())
        clipRect(0f, 0f, size.width, size.height) {
            drawImage(image, dstOffset = offset, dstSize = dst)
        }
    }
}
