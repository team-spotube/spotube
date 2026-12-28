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

package org.spotube.spotube.core.zipline

import app.cash.zipline.EngineApi
import app.cash.zipline.Zipline
import co.touchlab.kermit.Severity
import kotlinx.coroutines.Dispatchers
import okio.ByteString.Companion.encodeUtf8
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PluginConsoleTest {
    private class Line(val severity: Severity, val tag: String, val message: String)

    private val lines = mutableListOf<Line>()
    private val console = PluginConsole("My\nPlugin") { severity, tag, message, _ -> lines += Line(severity, tag, message) }

    /** Makes the call a plugin's `console.warn` makes; fails when a Zipline update changes how that works. */
    @OptIn(EngineApi::class)
    @Test
    fun seesWhatPluginsPrint() {
        val function = "fun log(kotlin.String, kotlin.String, kotlin.Throwable?): kotlin.Unit"
            .encodeUtf8().sha256().base64().take(8)
        Zipline.create(Dispatchers.Unconfined, eventListener = console).use { zipline ->
            zipline.quickJs.evaluate(
                """
                app_cash_zipline_outboundChannel.call(JSON.stringify(
                  {service: "zipline/host", function: "$function", args: ["warn", "hello from JS", null]}));
                """.trimIndent())
        }
        val line = lines.single()
        assertEquals("hello from JS", line.message)
        assertEquals(Severity.Warn, line.severity)
        assertEquals("Plugin/MyPlugin", line.tag)
    }

    @Test
    fun readsTheLevelOfThePluginLogger() {
        console.onMessage("log", "ERROR [YouTube] no streams")
        console.onMessage("log", "plain")
        assertEquals(listOf(Severity.Error to "[YouTube] no streams", Severity.Debug to "plain"),
            lines.map { it.severity to it.message })
    }

    @Test
    fun aFloodIsCutButErrorsStillGetThrough() {
        repeat(1_000) { console.onMessage("log", "spam $it") }
        console.onMessage("error", "x".repeat(100_000))
        assertEquals(41, lines.size)
        assertEquals(Severity.Error, lines.last().severity)
        assertTrue(lines.last().message.length < 2_100)
    }
}
