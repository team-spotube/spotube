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

package org.spotube.spotube.core.share

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.Path
import uniffi.compose_app.clipboardSetText
import java.awt.GraphicsEnvironment
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File
import java.util.concurrent.TimeUnit

class JvmShareService : ShareService {
    private val logger = Logger.withTag("JvmShareService")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun share(url: String, title: String) {
        scope.launch {
            val copiedViaRust = runCatching { clipboardSetText(url) }.getOrDefault(false)
            if (copiedViaRust) return@launch

            if (!GraphicsEnvironment.isHeadless()) {
                val copiedViaAwt = runCatching {
                    Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(url), null)
                    true
                }.getOrDefault(false)
                if (copiedViaAwt) return@launch
            }

            // Fallback when native clipboard fails (e.g. headless display server): invoke OS CLI tools.
            val os = System.getProperty("os.name").orEmpty().lowercase()
            val commands: List<List<String>> = when {
                os.contains("mac") -> listOf(listOf("pbcopy"))
                os.contains("win") -> listOf(listOf("clip"))
                else -> listOf(
                    listOf("wl-copy"),
                    listOf("xclip", "-selection", "clipboard"),
                    listOf("xsel", "--clipboard", "--input")
                )
            }
            for (cmd in commands) {
                val ok = runCatching {
                    val process = ProcessBuilder(cmd)
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                        .redirectError(ProcessBuilder.Redirect.DISCARD)
                        .start()
                    process.outputStream.use { it.write(url.toByteArray(Charsets.UTF_8)) }
                    process.waitFor(2, TimeUnit.SECONDS) && process.exitValue() == 0
                }.getOrDefault(false)
                if (ok) return@launch
            }
            logger.w { "Unable to copy share URL to clipboard on this desktop environment" }
        }
    }

    /** Desktop has no share sheet: the file manager is where a file can be attached to a message or an issue from. */
    override suspend fun shareFile(file: Path, title: String, mimeType: String): ShareFileResult =
        withContext(Dispatchers.IO) {
            val target = file.toFile().absoluteFile
            if (target.isFile && showInFolder(target)) {
                ShareFileResult.ShownInFolder
            } else {
                logger.w { "Could not show the file in a file manager" }
                ShareFileResult.Failed
            }
        }

    // Not java.awt.Desktop: the app runs on a native window with AWT headless
    private fun showInFolder(file: File): Boolean {
        val os = System.getProperty("os.name").orEmpty().lowercase()
        return when {
            os.contains("mac") -> run("open", "-R", file.path)
            // Explorer exits with 1 even when it worked, so only a failed start counts
            os.contains("win") -> runCatching {
                // Two arguments: explorer doesn't understand "/select,<path>" when it is quoted as a whole
                ProcessBuilder("explorer.exe", "/select,", file.path).start()
            }.isSuccess
            else -> run(
                "dbus-send", "--session", "--print-reply", "--reply-timeout=3000",
                "--dest=org.freedesktop.FileManager1", "/org/freedesktop/FileManager1",
                "org.freedesktop.FileManager1.ShowItems",
                // dbus-send splits arrays at commas
                "array:string:${file.toURI().toASCIIString().replace(",", "%2C")}", "string:"
            ) || run("xdg-open", file.parent)
        }
    }

    /** True unless the command can't start or fails. One still running after a few seconds is taken to work. */
    private fun run(vararg command: String): Boolean = runCatching {
        val process = ProcessBuilder(*command)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
        !process.waitFor(5, TimeUnit.SECONDS) || process.exitValue() == 0
    }.getOrDefault(false)
}
