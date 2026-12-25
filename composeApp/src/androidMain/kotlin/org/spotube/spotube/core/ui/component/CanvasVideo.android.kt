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

import android.graphics.SurfaceTexture
import android.view.TextureView
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import kotlin.math.max

actual val CanvasVideoSupported: Boolean = true

/**
 * ExoPlayer into a [TextureView]. The view stretches the video to its size, so it is scaled up
 * around its centre until it covers the box (center-crop); the parent clips the overflow.
 */
@Composable
actual fun CanvasVideo(url: String, modifier: Modifier) {
    val context = LocalContext.current
    val player = remember(url) {
        ExoPlayer.Builder(context.applicationContext).build().apply {
            volume = 0f
            repeatMode = Player.REPEAT_MODE_ALL
            // A canvas must never take audio focus or keep the device awake by itself.
            setHandleAudioBecomingNoisy(false)
            setMediaItem(MediaItem.fromUri(url))
            playWhenReady = true
            prepare()
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }

    // Not decoding while the app is in the background.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(player, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> player.play()
                Lifecycle.Event.ON_STOP -> player.pause()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    AndroidView(
        modifier = modifier.clipToBounds(),
        factory = { ctx ->
            val texture = TextureView(ctx).apply {
                // Invisible until the first frame, so the cover behind it shows while loading.
                alpha = 0f
                isOpaque = false
            }
            fun fit() {
                val parent = texture.parent as? ViewGroup ?: return
                val video = player.videoSize
                if (video.width <= 0 || video.height <= 0 || parent.width <= 0 || parent.height <= 0) return
                val videoAspect = video.width.toFloat() * video.pixelWidthHeightRatio / video.height
                val boxAspect = parent.width.toFloat() / parent.height
                // The texture is as large as the parent, so the video is stretched to the box.
                // `ratio` undoes that, and growing the shorter axis to 1 makes it cover the box.
                val ratio = videoAspect / boxAspect
                texture.scaleX = max(ratio, 1f)
                texture.scaleY = max(1f / ratio, 1f)
            }
            player.addListener(object : Player.Listener {
                override fun onVideoSizeChanged(videoSize: VideoSize) = fit()
                override fun onRenderedFirstFrame() {
                    fit()
                    texture.animate().alpha(1f).setDuration(300).start()
                }
            })
            texture.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fit() }
            texture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(s: SurfaceTexture, w: Int, h: Int) = Unit
                override fun onSurfaceTextureSizeChanged(s: SurfaceTexture, w: Int, h: Int) = Unit
                override fun onSurfaceTextureDestroyed(s: SurfaceTexture): Boolean = true
                override fun onSurfaceTextureUpdated(s: SurfaceTexture) = Unit
            }
            player.setVideoTextureView(texture)
            FrameLayout(ctx).apply {
                clipChildren = true
                addView(texture, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
        }
    )
}
