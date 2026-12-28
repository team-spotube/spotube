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

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.use
import org.spotube.spotube.core.ui.theming.SpotubeTheme
import org.spotube.spotube.modules.settings.UserSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalComposeUiApi::class)
class TimelineClickTest {
    @Test
    fun aClickSeeksToWhereItWas() {
        val seeks = mutableListOf<Float>()
        ImageComposeScene(400, 100) {
            SpotubeTheme(UserSettings()) {
                LargePlayerTimelineContent(10.seconds, Duration.ZERO, 100.seconds, 100.seconds, isBuffering = false, enabled = true) { seeks += it }
            }
        }.use { scene ->
            repeat(3) { scene.render(it * 16_000_000L).close() }
            // No frame in between, as with a quick click.
            val at = Offset(300f, 12f)
            scene.sendPointerEvent(PointerEventType.Move, at)
            scene.sendPointerEvent(PointerEventType.Press, at)
            scene.sendPointerEvent(PointerEventType.Release, at)
            repeat(3) { scene.render((it + 3) * 16_000_000L).close() }
        }
        assertEquals(1, seeks.size)
        assertEquals(0.75f, seeks.single(), 0.05f)
    }
}
