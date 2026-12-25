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

/**
 * Records uncaught exceptions, then lets the previous handler end the process (or not) as before.
 *
 * @param endsApp whether an uncaught exception on this thread takes the app down.
 */
internal fun recordUncaughtExceptions(endsApp: (Thread) -> Boolean) {
    val previous = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
        try {
            Diagnostics.recordCrash(throwable, thread.name, fatal = endsApp(thread))
        } finally {
            if (previous != null) {
                previous.uncaughtException(thread, throwable)
            } else {
                // What the JVM does when there is no default handler
                System.err.print("Exception in thread \"${thread.name}\" ")
                throwable.printStackTrace()
            }
        }
    }
}
