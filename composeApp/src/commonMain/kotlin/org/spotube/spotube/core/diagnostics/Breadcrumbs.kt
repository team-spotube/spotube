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

import co.touchlab.kermit.Severity

/**
 * Short notes about what the user and the app did, on the same timeline as the log, so a report shows how it got to an
 * error. They are cheap and safe to call from any thread, but meant for things that happen now and then, not for
 * progress ticks.
 *
 * [details] are written as `key=value`. Pass ids and states, not what the user typed.
 */
object Breadcrumbs {
    fun screen(name: String) = add(BreadcrumbType.Screen, name)

    fun playback(event: String, vararg details: Pair<String, Any?>) = add(BreadcrumbType.Playback, event, *details)

    fun action(name: String, vararg details: Pair<String, Any?>) = add(BreadcrumbType.Action, name, *details)

    fun network(event: String, vararg details: Pair<String, Any?>) = add(BreadcrumbType.Network, event, *details)

    fun plugin(event: String, vararg details: Pair<String, Any?>) = add(BreadcrumbType.Plugin, event, *details)

    /** An error message the user saw. The snackbars do this, see `SnackbarMessage`. */
    fun error(message: String, throwable: Throwable? = null) = Diagnostics.quietly {
        it.record(Severity.Error, "", message, throwable, BreadcrumbType.Error)
    }

    private fun add(type: BreadcrumbType, event: String, vararg details: Pair<String, Any?>) = Diagnostics.quietly {
        val message = if (details.isEmpty()) event else
            details.joinToString(" ", prefix = "$event ") { (key, value) -> "$key=$value" }
        it.record(Severity.Info, "", message, breadcrumb = type)
    }
}
