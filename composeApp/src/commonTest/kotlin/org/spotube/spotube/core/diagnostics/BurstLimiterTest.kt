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

package org.spotube.spotube.core.diagnostics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class BurstLimiterTest {
    @Test
    fun aBurstIsCutAndCounted() {
        val time = TestTimeSource()
        val limiter = BurstLimiter(max = 2, window = 10.seconds, timeSource = time)
        assertEquals(0, limiter.admit())
        assertEquals(0, limiter.admit())
        repeat(5) { assertNull(limiter.admit()) }

        time += 9.seconds
        assertNull(limiter.admit())
        time += 1.seconds
        assertEquals(6, limiter.admit())
        assertEquals(0, limiter.admit())
        assertNull(limiter.admit())
    }
}
