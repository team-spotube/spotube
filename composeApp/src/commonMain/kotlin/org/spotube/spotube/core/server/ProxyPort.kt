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

package org.spotube.spotube.core.server

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The port the playback proxy really listens on. It differs from the configured one when that is
 * taken by another program, so track urls must be built from this and never from the settings.
 *
 * Written by [ProxyServer] only. It has no dependencies because the queue needs it, and the server
 * needs the queue.
 */
class ProxyPort {
    sealed interface State {
        /** The server is starting or moving; its port will be known soon. */
        data object Starting : State

        data class Bound(
            val port: Int,
        ) : State

        /** No port could be bound. Stays so until the server is started again. */
        data object Failed : State
    }

    private val mutableState = MutableStateFlow<State>(State.Starting)
    val state: StateFlow<State> = mutableState.asStateFlow()

    internal fun update(state: State) {
        mutableState.value = state
    }

    /**
     * Waits for a starting server. Null when it could not start, or takes longer than [timeout]:
     * callers go on without it, so that playback reports an error instead of hanging.
     */
    suspend fun await(timeout: Duration = START_TIMEOUT): Int? = (withTimeoutOrNull(timeout) { state.first { it != State.Starting } } as? State.Bound)?.port

    private companion object {
        /** Covers stopping the old server and both attempts of [startServerWithPortFallback]. */
        val START_TIMEOUT = 15.seconds
    }
}
