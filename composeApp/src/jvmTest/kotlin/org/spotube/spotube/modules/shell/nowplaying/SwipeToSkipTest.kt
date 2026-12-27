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

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.use
import org.spotube.spotube.core.playback.PlayerEvent
import org.spotube.spotube.core.ui.theming.SpotubeTheme
import org.spotube.spotube.modules.settings.UserSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Drags the swipeable content with real pointer events, inside a vertical drag like the player sheet's. */
@OptIn(ExperimentalComposeUiApi::class)
class SwipeToSkipTest {
    private class Rig(
        enabled: Boolean = true,
        direction: LayoutDirection = LayoutDirection.Ltr,
        private val lastTrack: Boolean = false,
    ) {
        val events = mutableListOf<PlayerEvent>()
        var track by mutableIntStateOf(0)
        var isEnabled by mutableStateOf(enabled)
        var sheetDrag by mutableFloatStateOf(0f)
        var x = 0f
        private var time = 0L
        val scene =
            ImageComposeScene(400, 400) {
                SpotubeTheme(UserSettings()) {
                    CompositionLocalProvider(LocalLayoutDirection provides direction) {
                        Box(Modifier.fillMaxSize().draggable(rememberDraggableState { sheetDrag += it }, Orientation.Vertical)) {
                            SwipeToSkip(track, isEnabled, {
                                events += it
                                if (!lastTrack) track++
                            }, Modifier.fillMaxSize()) {
                                Box(Modifier.fillMaxSize().onGloballyPositioned { x = it.positionInWindow().x })
                            }
                        }
                    }
                }
            }

        fun frames(count: Int) =
            repeat(count) {
                scene.render(time * 1_000_000L).close()
                time += 16
            }

        fun drag(
            dx: Float,
            dy: Float = 0f,
            release: Boolean = true,
        ) {
            val start = Offset(200f, 200f)
            scene.sendPointerEvent(PointerEventType.Press, start, type = PointerType.Touch, timeMillis = time)
            frames(1)
            repeat(20) {
                val at = start + Offset(dx, dy) * ((it + 1) / 20f)
                scene.sendPointerEvent(PointerEventType.Move, at, type = PointerType.Touch, timeMillis = time)
                frames(1)
            }
            // Rest a moment, so distance and not speed decides.
            repeat(12) {
                scene.sendPointerEvent(PointerEventType.Move, start + Offset(dx, dy), type = PointerType.Touch, timeMillis = time)
                frames(1)
            }
            if (release) scene.sendPointerEvent(PointerEventType.Release, start + Offset(dx, dy), type = PointerType.Touch, timeMillis = time)
        }
    }

    private fun rig(
        rig: Rig,
        test: Rig.() -> Unit,
    ) = rig.scene.use {
        rig.frames(3)
        rig.test()
    }

    @Test
    fun followsTheFingerThenSkips() =
        rig(Rig()) {
            drag(-180f, release = false)
            assertTrue(x < -120f, "should follow the finger, is at $x")
            assertTrue(events.isEmpty())
            scene.sendPointerEvent(PointerEventType.Release, Offset(20f, 200f), type = PointerType.Touch, timeMillis = 2_000)
            frames(80)
            assertEquals(listOf<PlayerEvent>(PlayerEvent.Next), events)
            assertEquals(0f, x, 0.5f)
        }

    @Test
    fun springsBackBelowTheThreshold() =
        rig(Rig()) {
            drag(60f)
            frames(80)
            assertTrue(events.isEmpty())
            assertEquals(0f, x, 0.5f)
        }

    @Test
    fun rightGoesBackAndRtlMirrors() {
        rig(Rig()) {
            drag(180f)
            frames(80)
            assertEquals(listOf<PlayerEvent>(PlayerEvent.Previous), events)
        }
        rig(Rig(direction = LayoutDirection.Rtl)) {
            drag(180f)
            frames(80)
            assertEquals(listOf<PlayerEvent>(PlayerEvent.Next), events)
        }
    }

    @Test
    fun comesBackWhenThereIsNothingToSkipTo() =
        rig(Rig(lastTrack = true)) {
            drag(-180f)
            // The wait for the next track runs on real time.
            frames(20)
            Thread.sleep(1_000)
            frames(80)
            assertEquals(1, events.size)
            assertEquals(0f, x, 0.5f)
        }

    @Test
    fun aDragBegunWhileTheLastSwipeLeavesIsIgnored() =
        rig(Rig()) {
            drag(-180f)
            frames(3)
            drag(100f, release = false)
            // The first swipe finishes undisturbed, with the finger still down.
            frames(80)
            assertEquals(listOf<PlayerEvent>(PlayerEvent.Next), events)
            assertEquals(0f, x, 0.5f)
            scene.sendPointerEvent(PointerEventType.Release, Offset(300f, 200f), type = PointerType.Touch, timeMillis = 9_000)
            frames(80)
            assertEquals(1, events.size)
            // And the next one counts again.
            drag(-180f)
            frames(80)
            assertEquals(2, events.size)
        }

    @Test
    fun jamGuestsCannotSkip() =
        rig(Rig(enabled = false)) {
            drag(-180f)
            frames(80)
            assertTrue(events.isEmpty())
            assertEquals(0f, x, 0.5f)
        }

    @Test
    fun verticalDragsStillReachTheSheet() =
        rig(Rig()) {
            drag(0f, dy = 150f)
            frames(80)
            assertTrue(sheetDrag > 100f, "sheet only moved $sheetDrag")
            assertTrue(events.isEmpty())
        }
}
