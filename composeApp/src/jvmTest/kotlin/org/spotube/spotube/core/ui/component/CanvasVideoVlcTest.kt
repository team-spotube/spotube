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

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.use
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Plays a real video through [CanvasVideo] with libVLC and renders a frame to
 * `build/canvas-video/frame.png`. Opt-in: run with `CANVAS_TEST_VIDEO=<path to a video>`.
 */
class CanvasVideoVlcTest {
    @Test
    fun playsAndDrawsFrames() {
        val video = System.getenv("CANVAS_TEST_VIDEO") ?: return
        val out = File("build/canvas-video/frame.png").apply { parentFile.mkdirs() }
        // A portrait video in a wide box must be cropped to cover it.
        ImageComposeScene(540, 360) {
            CanvasVideo("file://" + File(video).absolutePath, Modifier.fillMaxSize())
        }.use { scene ->
            var t = 0L
            repeat(150) {
                scene.render(t)
                t += 33_000_000L
                Thread.sleep(33)
            }
            val image = scene.render(t)
            out.writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
            val bitmap = Bitmap.makeFromImage(image)
            var painted = 0
            for (x in 0 until bitmap.width step 7) for (y in 0 until bitmap.height step 7) {
                if (bitmap.getColor(x, y) != 0) painted++
            }
            assertTrue(painted > 100, "no video frame was drawn ($painted painted samples)")
        }
    }
}
