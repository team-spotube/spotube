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

package org.spotube.spotube.modules.diagnostics.logs

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.use
import co.touchlab.kermit.Severity
import org.spotube.spotube.core.diagnostics.LogEntry
import org.spotube.spotube.core.ui.theming.SpotubeTheme
import org.spotube.spotube.modules.settings.UserSettings
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LogListTest {
    private var state by mutableStateOf(LogViewerUiState())
    private var time = 0L

    private fun add(count: Int) {
        val start = state.rows.size
        state = state.copy(rows = state.rows + List(count) {
            LogRow((start + it).toLong(), LogEntry(0, Severity.Info, "T", "entry ${start + it}"))
        })
    }

    private fun ImageComposeScene.settle(): ByteArray {
        repeat(30) { render(time++ * 16_000_000L) }
        return render(time++ * 16_000_000L).peekPixels()!!.buffer.bytes
    }

    private fun ImageComposeScene.wheel(delta: Float) {
        sendPointerEvent(PointerEventType.Scroll, Offset(200f, 200f), scrollDelta = Offset(0f, delta))
        settle()
    }

    @Test
    fun followsUntilTheUserScrollsUpAndThenStaysPut() {
        ImageComposeScene(400, 400) {
            SpotubeTheme(UserSettings(), theme = null) {
                LogList(state, onToggle = {}, onCopy = {}, onFollowingChange = { state = state.copy(isFollowing = it) })
            }
        }.use { scene ->
            add(100)
            val first = scene.settle()
            assertTrue(state.isFollowing)
            add(100)
            assertFalse(first.contentEquals(scene.settle()), "the list should follow new entries")
            assertTrue(state.isFollowing)

            scene.wheel(-3f)
            assertFalse(state.isFollowing, "scrolling up should stop following")
            Thread.sleep(1500) // The scrollbar fades out
            val reading = scene.settle()
            add(100)
            // Leaves out the edge, where the scrollbar thumb may move
            assertContentEquals(reading.leftPart(), scene.settle().leftPart(), "new entries must not move what is being read")
            assertFalse(state.isFollowing)

            repeat(200) { scene.wheel(20f) }
            assertTrue(state.isFollowing, "reaching the end should follow again")
        }
    }

    /** 4 bytes per pixel, rows of 400. */
    private fun ByteArray.leftPart(): ByteArray = filterIndexed { index, _ -> index / 4 % 400 < 380 }.toByteArray()
}
