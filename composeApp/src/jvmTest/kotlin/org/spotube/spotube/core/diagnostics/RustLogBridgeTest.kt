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

import uniffi.compose_app.RustAudioEngine
import uniffi.compose_app.RustLogLevel
import uniffi.compose_app.startRustLogs
import uniffi.compose_app.waitForRustLogs
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

class RustLogBridgeTest {
    @Test
    fun engineErrorsArriveInKotlin() {
        startRustLogs()
        val missing = File(System.getProperty("java.io.tmpdir"), "spotube-missing-${System.nanoTime()}.wav")
        RustAudioEngine().use { engine ->
            engine.load(missing.path, "progressive", 0, true)
            val deadline = System.nanoTime() + 10_000_000_000
            var found = false
            while (!found && System.nanoTime() < deadline) {
                found = waitForRustLogs(500u).any {
                    it.level == RustLogLevel.ERROR && it.target == "audio-engine" && missing.name in it.message
                }
            }
            assertTrue(found, "the engine's playback error never arrived")
        }
    }
}
