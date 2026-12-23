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
import uniffi.compose_app.clipboardSetText
import java.awt.GraphicsEnvironment
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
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
}
