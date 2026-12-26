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

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.ui.geometry.Offset
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FloatingScrollbarTest {
    @Test
    fun `returns null when content fits within viewport`() {
        assertNull(computeScrollbarThumb(viewportPx = 500f, contentExtentPx = 500f, scrollOffsetPx = 0f))
        assertNull(computeScrollbarThumb(viewportPx = 500f, contentExtentPx = 300f, scrollOffsetPx = 0f))
        assertNull(computeScrollbarThumb(viewportPx = 0f, contentExtentPx = 1000f, scrollOffsetPx = 0f))
    }

    @Test
    fun `computes accurate thumb offset at top middle and bottom`() {
        val top = computeScrollbarThumb(viewportPx = 200f, contentExtentPx = 1000f, scrollOffsetPx = 0f, trackPaddingPx = 0f, minThumbPx = 20f)
        assertNotNull(top)
        assertEquals(40f, top.lengthPx, 0.01f)
        assertEquals(0f, top.offsetPx, 0.01f)

        val mid = computeScrollbarThumb(viewportPx = 200f, contentExtentPx = 1000f, scrollOffsetPx = 400f, trackPaddingPx = 0f, minThumbPx = 20f)
        assertNotNull(mid)
        assertEquals(80f, mid.offsetPx, 0.01f)

        val bottom = computeScrollbarThumb(viewportPx = 200f, contentExtentPx = 1000f, scrollOffsetPx = 800f, trackPaddingPx = 0f, minThumbPx = 20f)
        assertNotNull(bottom)
        assertEquals(160f, bottom.offsetPx, 0.01f)
    }

    @Test
    fun `clamps thumb length to minThumbPx for huge lists`() {
        val huge =
            computeScrollbarThumb(
                viewportPx = 500f,
                contentExtentPx = 100_000f,
                scrollOffsetPx = 50_000f,
                trackPaddingPx = 10f,
                minThumbPx = 28f,
            )
        assertNotNull(huge)
        assertEquals(28f, huge.lengthPx, 0.01f)
        assertTrue(huge.offsetPx >= 10f && huge.offsetPx + huge.lengthPx <= 490f)
    }

    @Test
    fun `dragDeltaToScrollDelta maps full track drag to full maxScrollPx`() {
        val thumb =
            computeScrollbarThumb(
                viewportPx = 400f,
                contentExtentPx = 2400f,
                scrollOffsetPx = 0f,
                trackPaddingPx = 10f,
                minThumbPx = 24f,
            )!!
        val scrollableTrack = thumb.trackLengthPx - thumb.lengthPx
        val scrollDelta = dragDeltaToScrollDelta(scrollableTrack, thumb)
        assertTrue(abs(scrollDelta - thumb.maxScrollPx) < 0.01f)
    }

    @Test
    fun `isInScrollbarStrip checks edge hit zones for both orientations`() {
        assertTrue(isInScrollbarStrip(Offset(390f, 100f), width = 400f, height = 600f, stripPx = 16f, orientation = Orientation.Vertical))
        assertFalse(isInScrollbarStrip(Offset(200f, 100f), width = 400f, height = 600f, stripPx = 16f, orientation = Orientation.Vertical))

        assertTrue(isInScrollbarStrip(Offset(100f, 590f), width = 400f, height = 600f, stripPx = 16f, orientation = Orientation.Horizontal))
        assertFalse(isInScrollbarStrip(Offset(100f, 300f), width = 400f, height = 600f, stripPx = 16f, orientation = Orientation.Horizontal))
    }
}
