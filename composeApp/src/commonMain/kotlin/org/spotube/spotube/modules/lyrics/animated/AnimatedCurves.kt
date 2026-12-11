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

import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * Natural cubic spline through the given points (x ascending), clamped to the end values
 * outside them. Like the `cubic-spline` package Spicy Lyrics uses, it passes through every
 * point and may overshoot between them (that overshoot is part of the look).
 */
class NaturalSpline(points: List<Pair<Double, Double>>) {
    private val xs = points.map { it.first }.toDoubleArray()
    private val ys = points.map { it.second }.toDoubleArray()
    private val m = DoubleArray(xs.size) // second derivatives

    init {
        require(xs.size >= 2) { "a spline needs two points" }
        val n = xs.size
        if (n > 2) {
            // Tridiagonal system for the inner second derivatives (natural ends: m0 = mn = 0).
            val a = DoubleArray(n)
            val b = DoubleArray(n)
            val c = DoubleArray(n)
            val d = DoubleArray(n)
            for (i in 1 until n - 1) {
                val h0 = xs[i] - xs[i - 1]
                val h1 = xs[i + 1] - xs[i]
                a[i] = h0
                b[i] = 2 * (h0 + h1)
                c[i] = h1
                d[i] = 6 * ((ys[i + 1] - ys[i]) / h1 - (ys[i] - ys[i - 1]) / h0)
            }
            for (i in 2 until n - 1) {
                val w = a[i] / b[i - 1]
                b[i] -= w * c[i - 1]
                d[i] -= w * d[i - 1]
            }
            for (i in n - 2 downTo 1) {
                m[i] = (d[i] - c[i] * m[i + 1]) / b[i]
            }
        }
    }

    fun at(x: Double): Double {
        if (x <= xs.first()) return ys.first()
        if (x >= xs.last()) return ys.last()
        var i = 0
        while (x > xs[i + 1]) i++
        val h = xs[i + 1] - xs[i]
        val t0 = xs[i + 1] - x
        val t1 = x - xs[i]
        return m[i] * t0 * t0 * t0 / (6 * h) + m[i + 1] * t1 * t1 * t1 / (6 * h) +
            (ys[i] / h - m[i] * h / 6) * t0 + (ys[i + 1] / h - m[i + 1] * h / 6) * t1
    }
}

private fun spline(vararg points: Pair<Double, Double>) = NaturalSpline(points.toList())

/** Curves from Spicy Lyrics' "spring" renderer. Y values are in multiples of the font size. */
internal object AnimatedCurves {
    val wordScale = spline(0.0 to 0.95, 0.7 to 1.04, 1.0 to 1.0)
    val wordY = spline(0.0 to 0.01, 0.9 to -1.0 / 60, 1.0 to 0.0)
    val wordGlow = spline(0.0 to 0.0, 0.15 to 1.0, 0.6 to 1.0, 1.0 to 0.0)

    val letterScale = spline(0.0 to 0.95, 0.7 to 1.175, 1.0 to 1.0)
    val letterY = spline(0.0 to 0.01, 0.9 to -1.0 / 56, 1.0 to 0.0)

    val lineGlow = spline(0.0 to 0.0, 0.5 to 1.0, 1.0 to 0.0)

    val dotScale = spline(0.0 to 0.75, 0.7 to 1.05, 1.0 to 1.0)
    val dotY = spline(0.0 to 0.0, 0.9 to -0.12, 1.0 to 0.0)
    val dotGlow = spline(0.0 to 0.0, 0.6 to 1.0, 1.0 to 1.0)
    val dotOpacity = spline(0.0 to 0.35, 0.6 to 1.0, 1.0 to 1.0)
}

/**
 * How one word, syllable or letter looks at a moment.
 *
 * @property fill position of the lit edge, -0.2 (nothing lit) to 1.0 (all lit); the edge itself
 * is a soft ramp 0.2 of the width wide.
 * @property glow 0..1 strength of the halo.
 * @property liftEm vertical offset in multiples of the font size (negative = up).
 */
data class AnimatedVisual(
    val scale: Float,
    val liftEm: Float,
    val glow: Float,
    val fill: Float,
) {
    companion object {
        val NotSung = AnimatedVisual(scale = 0.95f, liftEm = 0.01f, glow = 0f, fill = -0.2f)
        val Sung = AnimatedVisual(scale = 1f, liftEm = 0f, glow = 0f, fill = 1f)
    }
}

/** Progress of [time] through [start]..[end], or null when outside it. */
internal fun progressOf(time: Long, start: Long, end: Long): Double? {
    if (time < start) return null
    if (time >= end) return null
    return (time - start).toDouble() / (end - start).coerceAtLeast(1)
}

/** Visual of a syllable/word at [time] (Animated "spring" renderer, without spring smoothing). */
fun wordVisual(time: Long, start: Long, end: Long): AnimatedVisual {
    if (time < start) return AnimatedVisual.NotSung
    val p = progressOf(time, start, end) ?: return AnimatedVisual.Sung
    return AnimatedVisual(
        scale = AnimatedCurves.wordScale.at(p).toFloat(),
        liftEm = AnimatedCurves.wordY.at(p).toFloat(),
        glow = AnimatedCurves.wordGlow.at(p).toFloat().coerceIn(0f, 1f),
        fill = (-0.2 + 1.2 * p).toFloat()
    )
}

/**
 * Visual of one emphasized letter. The halo follows the letter's progress to the end of the
 * whole syllable, so the held part keeps glowing; the letter lifts twice as far as a word.
 */
fun letterVisual(time: Long, letter: AnimatedLetter, wordEnd: Long): AnimatedVisual {
    if (time < letter.start) return AnimatedVisual(scale = 0.95f, liftEm = 0.02f, glow = 0f, fill = -0.2f)
    val glowProgress = progressOf(time, letter.start, maxOf(wordEnd, letter.end))
    val glow = glowProgress?.let { min(1.0, AnimatedCurves.wordGlow.at(it)).toFloat().coerceAtLeast(0f) } ?: 0f
    val p = progressOf(time, letter.start, letter.end)
        ?: return AnimatedVisual(
            scale = AnimatedCurves.letterScale.at(1.0).toFloat(),
            liftEm = 2 * AnimatedCurves.letterY.at(1.0).toFloat(),
            glow = glow,
            fill = 1f
        )
    return AnimatedVisual(
        scale = AnimatedCurves.letterScale.at(p).toFloat(),
        liftEm = 2 * AnimatedCurves.letterY.at(p).toFloat(),
        glow = glow,
        fill = (-0.2 + 1.2 * sin(p * PI / 2)).toFloat()
    )
}

/** Visual of a line-synced line (no word timing): a top-to-bottom sweep with a soft halo. */
fun lineVisual(time: Long, start: Long, end: Long): AnimatedVisual {
    if (time < start) return AnimatedVisual(scale = 1f, liftEm = 0f, glow = 0f, fill = -0.2f)
    val p = progressOf(time, start, end) ?: return AnimatedVisual(scale = 1f, liftEm = 0f, glow = 0f, fill = 1f)
    return AnimatedVisual(
        scale = 1f,
        liftEm = 0f,
        glow = AnimatedCurves.lineGlow.at(p).toFloat().coerceIn(0f, 1f),
        fill = (-0.2 + 1.2 * p).toFloat()
    )
}

/** Look of one interlude dot. */
data class DotVisual(val scale: Float, val liftEm: Float, val glow: Float, val alpha: Float)

fun dotVisual(time: Long, start: Long, end: Long): DotVisual {
    val p = when {
        time < start -> 0.0
        time >= end -> 1.0
        else -> (time - start).toDouble() / (end - start).coerceAtLeast(1)
    }
    return DotVisual(
        scale = AnimatedCurves.dotScale.at(p).toFloat(),
        liftEm = AnimatedCurves.dotY.at(p).toFloat(),
        glow = AnimatedCurves.dotGlow.at(p).toFloat().coerceIn(0f, 1f),
        alpha = AnimatedCurves.dotOpacity.at(p).toFloat().coerceIn(0f, 1f)
    )
}

/** Blur radius (dp) of a line [distance] lines away from the active one. */
fun lineBlurDp(distance: Int): Float = min(1.25f * distance, 6.83f)
