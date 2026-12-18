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

// vlcj-bundler 0.2.1 strips VLC down to a fixed plugin allowlist that omits the equalizer
// audio filter (`libequalizer_plugin`), so libVLC's equalizer calls silently no-op on bundled
// builds (Windows, macOS). Fetch the matching VLC 3.0.23 equalizer plugin into a separate
// output directory merged into `appResourcesRootDir` until vlcj-bundler includes it upstream.

package org.spotube.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.util.zip.ZipInputStream

@DisableCachingByDefault(because = "Downloads from the network")
abstract class DownloadVlcEqualizerPluginTask : DefaultTask() {
    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:Input
    abstract val vlcVersion: Property<String>

    init {
        group = "dependencies"
        description = "Extracts VLC's equalizer audio filter plugin missing from vlcj-bundler 0.2.1."
        vlcVersion.convention("3.0.23")
    }

    @TaskAction
    fun run() {
        val version = vlcVersion.get()
        val os = System.getProperty("os.name").lowercase()
        val arch = System.getProperty("os.arch").lowercase()
        val root = outputDir.get().asFile

        when {
            os.contains("win") -> {
                val isArm64 = arch.contains("aarch64") || arch.contains("arm64")
                val platformDir = if (isArm64) "windows-arm64" else "windows-x64"
                val winVariant = if (isArm64) "winarm64" else "win64"
                val target = File(root, "$platformDir/plugins/audio_filter/libequalizer_plugin.dll")
                if (target.isFile && target.length() > 0L) return

                val url = "https://download.videolan.org/pub/videolan/vlc/$version/$winVariant/vlc-$version-$winVariant.zip"
                logger.lifecycle("Downloading VLC $version equalizer plugin from $url")
                extractFromZip(url, "plugins/audio_filter/libequalizer_plugin.dll", target)
            }
            os.contains("mac") -> {
                val target = File(root, "macos/plugins/libequalizer_plugin.dylib")
                if (target.isFile && target.length() > 0L) return

                val url = "https://download.videolan.org/pub/videolan/vlc/$version/macosx/vlc-$version-universal.dmg"
                logger.lifecycle("Downloading VLC $version equalizer plugin from $url")
                extractFromMacDmg(url, target)
            }
            else -> {
                root.mkdirs()
            }
        }
    }

    private fun extractFromZip(url: String, entrySuffix: String, destination: File) {
        openFollowingRedirects(url).use { stream ->
            ZipInputStream(stream).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val normalized = entry.name.replace('\\', '/')
                    if (!entry.isDirectory && normalized.endsWith("/$entrySuffix")) {
                        destination.parentFile.mkdirs()
                        val tmp = File(destination.parentFile, "${destination.name}.tmp")
                        tmp.outputStream().use { out -> zis.copyTo(out) }
                        if (!tmp.renameTo(destination)) {
                            tmp.copyTo(destination, overwrite = true)
                            tmp.delete()
                        }
                        return
                    }
                }
            }
        }
        throw GradleException("Could not find $entrySuffix in $url")
    }

    private fun extractFromMacDmg(url: String, destination: File) {
        val dmg = File(temporaryDir, "vlc-equalizer.dmg")
        val mountPoint = File(temporaryDir, "vlc-mount")
        mountPoint.mkdirs()
        try {
            openFollowingRedirects(url).use { input ->
                dmg.outputStream().use { output -> input.copyTo(output) }
            }
            exec("hdiutil", "attach", "-nobrowse", "-readonly", "-mountpoint", mountPoint.absolutePath, dmg.absolutePath)
            val source = File(mountPoint, "VLC.app/Contents/MacOS/plugins/libequalizer_plugin.dylib")
            if (!source.isFile) {
                throw GradleException("libequalizer_plugin.dylib not found in mounted DMG at ${source.absolutePath}")
            }
            destination.parentFile.mkdirs()
            source.copyTo(destination, overwrite = true)
            exec(
                "install_name_tool",
                "-change",
                "@rpath/libvlccore.dylib",
                "@loader_path/../lib/libvlccore.dylib",
                destination.absolutePath,
            )
        } finally {
            runCatching { exec("hdiutil", "detach", mountPoint.absolutePath, "-force") }
            dmg.delete()
        }
    }

    private fun openFollowingRedirects(initialUrl: String): InputStream {
        var current = initialUrl
        repeat(10) {
            val conn = URI(current).toURL().openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 30_000
            conn.readTimeout = 60_000
            val code = conn.responseCode
            if (code in setOf(301, 302, 303, 307, 308)) {
                val location = conn.getHeaderField("Location")
                    ?: throw GradleException("Redirect ($code) without Location from $current")
                conn.disconnect()
                current = URI(current).resolve(location).toString()
            } else if (code in 200..299) {
                return conn.inputStream
            } else {
                conn.disconnect()
                throw GradleException("Failed to download $current: HTTP $code")
            }
        }
        throw GradleException("Too many redirects while downloading $initialUrl")
    }

    private fun exec(vararg command: String) {
        val process = ProcessBuilder(*command).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        val exitCode = process.waitFor()
        if (exitCode != 0) {
            throw GradleException("Command failed ($exitCode): ${command.joinToString(" ")}\n$output")
        }
    }
}
