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

import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.time.Duration
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Lets [max] events through per [window], so that a loop somewhere can't fill the log. Safe to use from any thread. */
internal class BurstLimiter(
    private val max: Int,
    private val window: Duration,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    private data class State(val start: TimeMark?, val admitted: Int, val refused: Int)

    private val state = MutableStateFlow(State(null, 0, 0))

    /** Null if the event has to be dropped, otherwise how many were dropped since the last one that went through. */
    fun admit(): Int? {
        while (true) {
            val current = state.value
            val expired = current.start == null || current.start.elapsedNow() >= window
            val next = when {
                expired -> State(timeSource.markNow(), admitted = 1, refused = 0)
                current.admitted < max -> current.copy(admitted = current.admitted + 1)
                else -> current.copy(refused = current.refused + 1)
            }
            if (!state.compareAndSet(current, next)) continue
            return when {
                expired -> current.refused
                current.admitted < max -> 0
                else -> null
            }
        }
    }
}
