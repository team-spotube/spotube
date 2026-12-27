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

/** What went wrong, as far as we can tell. "Login needed" is shown by [LoginRequiredDisplay] instead. */
internal enum class ErrorKind { Offline, Connection, Other }

/** Fragments of the messages the platforms' network stacks use when a request never arrived. */
private val ConnectionErrors =
    listOf(
        "unknownhost",
        "unable to resolve host",
        "failed to connect",
        "connectexception",
        "connection refused",
        "connection reset",
        "network is unreachable",
        "socketexception",
        "sockettimeout",
        "timed out",
        "timeout",
        "nsurlerrordomain",
    )

internal fun errorKind(
    message: String,
    isOnline: Boolean,
): ErrorKind =
    when {
        !isOnline -> ErrorKind.Offline
        ConnectionErrors.any { message.contains(it, ignoreCase = true) } -> ErrorKind.Connection
        else -> ErrorKind.Other
    }
