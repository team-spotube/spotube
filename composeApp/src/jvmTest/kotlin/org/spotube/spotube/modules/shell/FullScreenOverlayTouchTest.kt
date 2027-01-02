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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import org.spotube.spotube.core.ui.theming.SpotubeTheme
import org.spotube.spotube.modules.settings.Theme
import org.spotube.spotube.modules.settings.UserSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The full-screen lyrics overlay must stay usable by touch, where a finger always moves a little. */
@OptIn(ExperimentalComposeUiApi::class)
class FullScreenOverlayTouchTest {
    private var behindTaps = 0
    private var buttonTaps = 0
    private val list = LazyListState()

    private fun withOverlay(gesture: ImageComposeScene.(frame: () -> Long) -> Unit) {
        ImageComposeScene(400, 800) {
            SpotubeTheme(UserSettings(theme = Theme.DARK)) {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize().clickable { behindTaps++ })
                    FullScreenOverlay {
                        Column(Modifier.fillMaxSize()) {
                            Box(Modifier.fillMaxWidth().height(100.dp).clickable { buttonTaps++ })
                            Box(Modifier.fillMaxWidth().height(100.dp))
                            LazyColumn(state = list, modifier = Modifier.fillMaxSize()) {
                                items(50) { Box(Modifier.fillMaxWidth().height(80.dp)) }
                            }
                        }
                    }
                }
            }
        }.use { scene ->
            var now = 0L
            val frame = {
                scene.render(now * 1_000_000L)
                now += 16L
                now
            }
            repeat(5) { frame() }
            scene.gesture(frame)
            repeat(30) { frame() }
        }
    }

    private fun ImageComposeScene.touch(
        frame: () -> Long,
        points: List<Offset>,
    ) {
        sendPointerEvent(PointerEventType.Press, points.first(), type = PointerType.Touch, timeMillis = frame())
        points.drop(1).forEach {
            sendPointerEvent(PointerEventType.Move, it, type = PointerType.Touch, timeMillis = frame())
        }
        sendPointerEvent(PointerEventType.Release, points.last(), type = PointerType.Touch, timeMillis = frame())
    }

    @Test
    fun tapWithAMovingFingerReachesTheContent() {
        withOverlay { frame -> touch(frame, listOf(Offset(200f, 50f), Offset(201f, 51f), Offset(202f, 51f))) }
        assertEquals(1, buttonTaps)
        assertEquals(0, behindTaps)
    }

    @Test
    fun dragScrollsTheContent() {
        withOverlay { frame -> touch(frame, List(80) { Offset(200f, 700f - it * 5f) }) }
        assertTrue(list.firstVisibleItemIndex > 0, "the list did not scroll")
    }

    @Test
    fun pressesOnEmptySpaceDoNotReachWhatIsBehind() {
        withOverlay { frame -> touch(frame, listOf(Offset(200f, 150f), Offset(200f, 150f))) }
        assertEquals(0, behindTaps)
    }
}
