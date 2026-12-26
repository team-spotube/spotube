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

/** A crash the system reports on a later launch, ready for [Diagnostics.recordCrash]. */
internal data class SystemCrash(
    val kind: CrashKind,
    val exceptionType: String,
    val message: String,
    val stackTrace: String,
    val threadName: String = "",
) {
    fun record(sessionId: String, timestampMs: Long): CrashReport? = Diagnostics.recordCrash(
        kind = kind,
        exceptionType = exceptionType,
        message = message,
        stackTrace = stackTrace,
        threadName = threadName,
        sessionId = sessionId,
        timestampMs = timestampMs)
}

/** Writes a native frame the way Android's tombstones do, which [CrashFingerprint] understands on every platform. */
internal fun nativeFrame(index: Int, address: String, module: String, symbol: String? = null): String =
    "#${index.toString().padStart(2, '0')} pc ${address.removePrefix("0x").padStart(16, '0')}  $module" +
        if (symbol.isNullOrEmpty()) "" else " ($symbol)"
