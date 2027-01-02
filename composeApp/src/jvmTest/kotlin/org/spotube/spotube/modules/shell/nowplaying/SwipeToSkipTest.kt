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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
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
import androidx.compose.ui.unit.dp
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
        private val previews: Boolean = true,
        private val skip: (Rig.(PlayerEvent) -> Unit)? = null,
    ) {
        val events = mutableListOf<PlayerEvent>()
        var track by mutableIntStateOf(0)
        var isEnabled by mutableStateOf(enabled)
        var sheetDrag by mutableFloatStateOf(0f)

        /** The tracks beside the current one, when not simply the numbers around it. */
        var beside by mutableStateOf<Pair<Int?, Int?>?>(null)
        var skippedBack by mutableStateOf(false)
        var rotated by mutableStateOf(false)
        var x = 0f
        var titleX = 0f
        val besideX = mutableMapOf<Int, Float>()
        private var time = 0L
        val scene =
            ImageComposeScene(400, 400) {
                SpotubeTheme(UserSettings()) {
                    CompositionLocalProvider(LocalLayoutDirection provides direction) {
                        Box(Modifier.fillMaxSize().draggable(rememberDraggableState { sheetDrag += it }, Orientation.Vertical)) {
                            val showsNext = previews && !lastTrack
                            val swipe =
                                rememberSwipeToSkip(
                                    current = track,
                                    previous = if (beside != null) beside?.first else (track - 1).takeIf { previews },
                                    next = if (beside != null) beside?.second else (track + 1).takeIf { showsNext },
                                    key = { it },
                                    enabled = isEnabled,
                                    skippedBack = skippedBack,
                                    onEvent = {
                                        events += it
                                        if (skip != null) {
                                            skip(it)
                                        } else if (!lastTrack) {
                                            track += if (it == PlayerEvent.Next) 1 else -1
                                        }
                                    },
                                )
                            key(rotated) {
                                SwipePager(swipe, Modifier.fillMaxSize()) { item ->
                                    Box(
                                        Modifier.fillMaxSize().onGloballyPositioned {
                                            besideX[item!!] = it.positionInWindow().x
                                            if (item == track) x = it.positionInWindow().x
                                        },
                                    )
                                }
                            }
                            // Half as wide, like a title beside a button.
                            SwipePager(swipe, Modifier.width(200.dp), accessibilityActions = false) { item ->
                                Box(Modifier.size(50.dp, 20.dp).onGloballyPositioned { if (item == track) titleX = it.positionInWindow().x })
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
    fun theNextTrackSlidesInBesideTheCurrentOne() =
        rig(Rig()) {
            drag(-180f, release = false)
            assertEquals(x + 400f, besideX.getValue(1), 1f)
            assertEquals(x / 2, titleX, 1f, "parts of the same track move together")
            scene.sendPointerEvent(PointerEventType.Release, Offset(20f, 200f), type = PointerType.Touch, timeMillis = 2_000)
            var last = besideX.getValue(1)
            repeat(80) {
                frames(1)
                val now = besideX.getValue(1)
                assertTrue(now <= last + 0.5f, "the next track jumped back from $last to $now")
                last = now
            }
            assertEquals(1, track)
            assertEquals(0f, last, 0.5f)
        }

    @Test
    fun thePreviousTrackSlidesInFromTheLeft() =
        rig(Rig()) {
            drag(180f, release = false)
            assertEquals(x - 400f, besideX.getValue(-1), 1f)
        }

    @Test
    fun skippingWithAButtonSlidesToo() =
        rig(Rig()) {
            track = 1
            Snapshot.sendApplyNotifications()
            frames(6)
            assertTrue(x > 1f && x < 399f, "should be on its way in, is at $x")
            assertEquals(x - 400f, besideX.getValue(0), 1f)
            frames(40)
            assertEquals(0f, x, 0.5f)
            track = 0
            Snapshot.sendApplyNotifications()
            frames(6)
            assertTrue(x < -1f && x > -399f, "should come from the left, is at $x")
            frames(40)
            assertEquals(0f, x, 0.5f)
            track = 7
            Snapshot.sendApplyNotifications()
            frames(3)
            assertEquals(0f, x, 0.5f, "a track from elsewhere in the queue just appears")
            assertTrue(events.isEmpty())
        }

    private fun Rig.change(block: Rig.() -> Unit) {
        block()
        Snapshot.sendApplyNotifications()
    }

    @Test
    fun skippingAgainGoesOnFromWhereTheTrackIs() =
        rig(Rig()) {
            change { track = 1 }
            frames(5)
            val before = besideX.getValue(1)
            assertTrue(before > 20f, "should still be on its way in, is at $before")
            change { track = 2 }
            frames(1)
            assertTrue(besideX.getValue(1) in before - 120f..before + 1f, "jumped from $before to ${besideX.getValue(1)}")
            frames(60)
            assertEquals(0f, x, 0.5f)
        }

    @Test
    fun inALoopOfTwoThePreviousTrackComesFromTheLeft() =
        rig(Rig()) {
            change { beside = 1 to 1 }
            frames(3)
            change {
                skippedBack = true
                track = 1
                beside = 0 to 0
            }
            frames(4)
            assertTrue(x < -1f, "should come from the left, is at $x")
            frames(60)
            change {
                skippedBack = false
                track = 0
                beside = 1 to 1
            }
            frames(4)
            assertTrue(x > 1f, "should come from the right, is at $x")
        }

    /** Early in a crossfade the last track is still shown, and it is also the previous one. */
    @Test
    fun goingBackToTheTrackStillShownSettlesAtOnce() =
        rig(Rig(skip = { beside = -1 to 1 })) {
            change { beside = 0 to 2 }
            frames(3)
            drag(180f)
            frames(30)
            assertEquals(listOf<PlayerEvent>(PlayerEvent.Previous), events)
            assertEquals(0f, x, 0.5f)
        }

    @Test
    fun touchingAgainAfterAVainSwipeForgetsIt() =
        rig(Rig(lastTrack = true)) {
            drag(-180f)
            frames(15)
            drag(-30f)
            Thread.sleep(1_000)
            frames(80)
            assertEquals(0f, x, 0.5f)
            change { track = -1 }
            frames(4)
            assertTrue(x < -1f, "should come from the left, is at $x")
        }

    @Test
    fun rotatingWhileDraggingNeverStaysHalfway() {
        // Far enough to skip, and not.
        for (dx in listOf(-180f, -60f)) {
            rig(Rig()) {
                drag(dx, release = false)
                change { rotated = true }
                frames(80)
                assertEquals(0f, x, 0.5f)
            }
        }
    }

    @Test
    fun anUnknownNextTrackStillComesIn() =
        rig(Rig(previews = false)) {
            drag(-180f)
            frames(80)
            assertEquals(1, track)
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
