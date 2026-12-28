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

import org.spotube.spotube.AppBuildInfo

/** Well-known keys of [LogSession.info] and [CrashReport.info]. */
object SessionInfoKeys {
    const val APP = "app"
    const val CHANNEL = "channel"
    const val OS = "os"
    const val ARCHITECTURE = "architecture"
    const val DEVICE = "device"
    const val INSTALL_SOURCE = "install source"
    const val PLUGINS = "plugins"
    const val SETTINGS = "settings"

    internal const val STATE = "state"
    internal const val EXIT = "exit"
}

/**
 * What only the platform knows about this install. Null fields are left out of the session header.
 *
 * @property channel overrides the build's own stable/nightly flag.
 * @property extra more header lines, e.g. the desktop environment.
 * @property homeDirectories only given to [LogRedactor], never written.
 * @property userNames only given to [LogRedactor], never written. Any name of the user or their device fits here.
 */
data class PlatformSessionInfo(
    val os: String,
    val architecture: String? = null,
    val device: String? = null,
    val installSource: String? = null,
    val channel: String? = null,
    val extra: Map<String, String> = emptyMap(),
    val homeDirectories: List<String> = emptyList(),
    val userNames: List<String> = emptyList(),
)

/** Called once by [Diagnostics.install], before Koin starts, so it must be quick and depend on nothing. */
internal expect fun platformSessionInfo(): PlatformSessionInfo

/** Blocks the calling thread. Only for the crash path, which can't suspend. */
internal expect fun blockingSleep(millis: Long)

internal fun sessionHeader(platform: PlatformSessionInfo): Map<String, String> = buildMap {
    put(SessionInfoKeys.APP, "${AppBuildInfo.VERSION} (${AppBuildInfo.BUILD_NUMBER})")
    put(SessionInfoKeys.CHANNEL, platform.channel ?: if (AppBuildInfo.IS_NIGHTLY) "nightly" else "stable")
    put(SessionInfoKeys.OS, platform.os)
    platform.architecture?.let { put(SessionInfoKeys.ARCHITECTURE, it) }
    platform.device?.let { put(SessionInfoKeys.DEVICE, it) }
    platform.installSource?.let { put(SessionInfoKeys.INSTALL_SOURCE, it) }
    putAll(platform.extra)
}
