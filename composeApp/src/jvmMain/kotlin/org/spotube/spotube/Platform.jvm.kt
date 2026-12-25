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

package org.spotube.spotube

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.net.URI
import java.util.concurrent.TimeUnit

class JVMPlatform : Platform {
    override val name: String = "Java ${System.getProperty("java.version")}"
    override val type: PlatformType = System.getProperty("os.name").let { osName ->
        when {
            osName.contains("win", ignoreCase = true) -> PlatformType.Windows
            osName.contains("mac", ignoreCase = true) -> PlatformType.MacOS
            osName.contains("nix", ignoreCase = true) || osName.contains(
                "nux",
                ignoreCase = true
            ) || osName.contains("aix", ignoreCase = true) -> PlatformType.Linux

            else -> PlatformType.Unknown
        }
    }
}

actual fun getPlatform(): Platform = JVMPlatform()

actual fun openUrlInBrowser(url: String) {
    // The app runs on a native (Tao) window, not an AWT frame, so java.awt.Desktop is not a
    // reliable way to hand a URL to the OS. Prefer the platform's own opener process and only
    // fall back to AWT when no opener is available on PATH.
    if (startSystemOpener(url) != null) return
    runCatching { Desktop.getDesktop().browse(URI(url)) }
}

actual suspend fun tryOpenUrlInBrowser(url: String): Boolean = withContext(Dispatchers.IO) {
    val opener = startSystemOpener(url)
    if (opener == null) runCatching { Desktop.getDesktop().browse(URI(url)) }.isSuccess else openerSucceeded(opener)
}

/** xdg-open and open fail within moments when nothing handles the link, but may run on as the browser itself. */
internal fun openerSucceeded(opener: Process): Boolean {
    // rundll32 has no meaningful exit code
    if (getPlatform().type == PlatformType.Windows) return true
    return !opener.waitFor(OPENER_TIMEOUT_SECONDS, TimeUnit.SECONDS) || opener.exitValue() == 0
}

private const val OPENER_TIMEOUT_SECONDS = 3L

private fun startSystemOpener(url: String): Process? {
    val osName = System.getProperty("os.name").lowercase()
    val command = when {
        osName.contains("win") -> listOf("rundll32", "url.dll,FileProtocolHandler", url)
        osName.contains("mac") -> listOf("open", url)
        osName.contains("nux") || osName.contains("nix") || osName.contains("aix") ->
            listOf("xdg-open", url)
        else -> return null
    }
    return runCatching { ProcessBuilder(command).start() }.getOrNull()
}