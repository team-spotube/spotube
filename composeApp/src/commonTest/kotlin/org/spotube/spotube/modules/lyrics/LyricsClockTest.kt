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

package org.spotube.spotube.modules.lyrics

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LyricsClockTest {
    /** Plays [seconds] of real time at [fps] against a player that reports the true time. */
    private fun run(
        fps: Int,
        seconds: Int,
        lag: Double = 0.0,
    ): Pair<Double, Double> {
        val dt = 1000.0 / fps
        var real = 10_000.0
        var shown = real
        var maxStep = 0.0
        repeat(fps * seconds) {
            real += dt
            val before = shown
            shown = stepLyricsClock(shown, dt, 1f, real - lag)
            maxStep = maxOf(maxStep, shown - before)
        }
        return shown - real to maxStep
    }

    @Test
    fun keepsUpAtSlowFrameRates() {
        for (fps in listOf(60, 30, 10, 5, 3)) {
            val (drift, maxStep) = run(fps, 20)
            assertTrue(abs(drift) < 5.0, "fps=$fps drift=$drift")
            assertTrue(maxStep < 1000.0 / fps + 5.0, "fps=$fps step=$maxStep")
        }
    }

    @Test
    fun smoothsReportJitterWithoutJumping() {
        // The player reports 150 ms behind: the clock settles near it, never jumps back or ahead.
        val (drift, maxStep) = run(60, 10, lag = 150.0)
        assertTrue(abs(drift + 150.0) < 5.0, "drift=$drift")
        assertTrue(maxStep < 20.0, "step=$maxStep")
    }

    @Test
    fun snapsOnSeek() {
        assertEquals(50_000.0, stepLyricsClock(10_000.0, 16.0, 1f, 50_000.0))
    }

    @Test
    fun speedScalesTheAdvance() {
        assertEquals(10_100.0, stepLyricsClock(10_000.0, 50.0, 2f, 10_100.0), 0.001)
    }
}
