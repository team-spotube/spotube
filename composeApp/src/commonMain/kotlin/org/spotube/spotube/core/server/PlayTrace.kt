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

/**
 * Optional sink for the local stream proxy's diagnostics.
 *
 * The proxy runs on every platform and normally logs through the Kermit logger, which on Android
 * only reaches logcat. Play from the widget is diagnosed from a phone with no computer, so Android
 * points this at the on-device trace file. Null elsewhere: a no-op.
 */
object PlayTrace {
    var sink: ((String) -> Unit)? = null

    fun log(message: String) {
        sink?.invoke(message)
    }
}
