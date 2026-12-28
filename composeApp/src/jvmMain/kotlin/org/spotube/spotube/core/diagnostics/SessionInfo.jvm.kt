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

import java.io.File

internal actual fun platformSessionInfo(): PlatformSessionInfo {
    val osName = System.getProperty("os.name").orEmpty()
    val isLinux = osName.contains("linux", ignoreCase = true)
    val version = System.getProperty("os.version").orEmpty()
    val distribution = if (isLinux) linuxDistribution() else null
    return PlatformSessionInfo(
        os = if (distribution == null) "$osName $version" else "$distribution (Linux $version)",
        architecture = System.getProperty("os.arch"),
        installSource = runCatching { desktopInstallSource(osName) }.getOrNull(),
        extra = buildMap {
            if (isLinux) {
                listOfNotNull(System.getenv("XDG_CURRENT_DESKTOP"), System.getenv("XDG_SESSION_TYPE"))
                    .filter { it.isNotBlank() }.joinToString(", ").ifEmpty { null }?.let { put("desktop", it) }
            }
        },
        homeDirectories = listOfNotNull(System.getProperty("user.home")),
        userNames = listOfNotNull(System.getProperty("user.name"), System.getenv("COMPUTERNAME")))
}

internal actual fun blockingSleep(millis: Long) = Thread.sleep(millis)

/** Inside Flatpak `/etc/os-release` describes the runtime, and the real system's is mounted under `/run/host`. */
private fun linuxDistribution(): String? = listOf("/run/host/os-release", "/etc/os-release").firstNotNullOfOrNull { path ->
    runCatching { osReleaseName(File(path).readText()) }.getOrNull()
}

internal fun osReleaseName(osRelease: String): String? = osRelease.lineSequence()
    .firstOrNull { it.startsWith("PRETTY_NAME=") }
    ?.substringAfter('=')?.trim()?.trim('"', '\'')?.ifBlank { null }

private fun desktopInstallSource(osName: String): String {
    // Only set in the native image, which is all that is ever shipped
    if (System.getProperty("org.graalvm.nativeimage.imagecode") == null) return "development build"
    val executable = executablePath()
    return when {
        osName.contains("linux", ignoreCase = true) -> linuxInstallSource(executable, System.getenv(), ::File)
        osName.contains("mac", ignoreCase = true) -> {
            val casks = listOf("/opt/homebrew/Caskroom/spotube", "/usr/local/Caskroom/spotube")
            if (casks.any { File(it).isDirectory }) "Homebrew" else "dmg"
        }
        else -> "Windows installer"
    }
}

private fun executablePath(): String {
    val self = File("/proc/self/exe")
    if (self.exists()) runCatching { return self.canonicalPath }
    return ProcessHandle.current().info().command().orElse("")
}

/** [file] opens a path, so that tests can put another root in front of it. */
internal fun linuxInstallSource(executable: String, environment: Map<String, String>, file: (String) -> File): String {
    fun knowsSpotube(directory: String, suffix: String = "") =
        file(directory).list { _, name -> "spotube" in name.lowercase() && name.endsWith(suffix) }?.isNotEmpty() == true

    // A terminal running from an AppImage passes APPDIR on to whatever is started in it
    val appDir = environment["APPDIR"]?.trimEnd('/')?.ifEmpty { null }
    val isSystemWide = executable.startsWith("/opt/") || executable.startsWith("/usr/")
    return when {
        file("/.flatpak-info").exists() -> "Flatpak"
        appDir != null && executable.startsWith("$appDir/") -> "AppImage"
        !isSystemWide -> "portable"
        knowsSpotube("/var/lib/pacman/local") -> "AUR"
        knowsSpotube("/var/lib/dpkg/info", ".list") -> "deb"
        file("/usr/lib/sysimage/rpm").isDirectory || file("/var/lib/rpm").isDirectory -> "rpm"
        else -> "system-wide, unknown package"
    }
}
