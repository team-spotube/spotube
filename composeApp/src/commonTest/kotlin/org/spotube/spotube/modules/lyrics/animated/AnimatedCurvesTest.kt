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

package org.spotube.spotube.modules.lyrics.animated

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AnimatedCurvesTest {

    private fun near(expected: Double, actual: Double, eps: Double = 1e-9) =
        assertTrue(abs(expected - actual) < eps, "expected $expected, was $actual")

    @Test
    fun splinePassesThroughItsPointsAndClamps() {
        val s = NaturalSpline(listOf(0.0 to 0.95, 0.7 to 1.04, 1.0 to 1.0))
        near(0.95, s.at(0.0))
        near(1.04, s.at(0.7))
        near(1.0, s.at(1.0))
        near(0.95, s.at(-1.0))
        near(1.0, s.at(2.0))
    }

    @Test
    fun glowSplineOvershootsLikeTheOriginal() {
        // Spicy Lyrics' glow curve peaks around 1.4 between its two 1.0 points.
        val peak = (0..100).maxOf { AnimatedCurves.wordGlow.at(it / 100.0) }
        assertTrue(peak in 1.3..1.5, "peak was $peak")
    }

    @Test
    fun wordVisualStates() {
        assertEquals(AnimatedVisual.NotSung, wordVisual(time = 0, start = 100, end = 200))
        assertEquals(AnimatedVisual.Sung, wordVisual(time = 200, start = 100, end = 200))
        val mid = wordVisual(time = 150, start = 100, end = 200)
        near(0.4, mid.fill.toDouble(), 1e-6) // -0.2 + 1.2 * 0.5
        assertTrue(mid.glow in 0f..1f)
        assertTrue(mid.liftEm < 0f) // lifted
    }

    @Test
    fun wordStartsWhereNotSungEnds() {
        // No jump when a word becomes active.
        val start = wordVisual(time = 100, start = 100, end = 1_100)
        near(AnimatedVisual.NotSung.scale.toDouble(), start.scale.toDouble(), 1e-6)
        near(AnimatedVisual.NotSung.fill.toDouble(), start.fill.toDouble(), 1e-6)
    }

    @Test
    fun interludeDotsBrighten() {
        val before = dotVisual(time = 0, start = 100, end = 200)
        val after = dotVisual(time = 300, start = 100, end = 200)
        near(0.35, before.alpha.toDouble(), 1e-6)
        near(1.0, after.alpha.toDouble(), 1e-6)
    }

    @Test
    fun blurGrowsWithDistanceAndCaps() {
        assertEquals(0f, lineBlurDp(0))
        assertEquals(2.5f, lineBlurDp(2))
        assertEquals(6.83f, lineBlurDp(40))
    }
}
