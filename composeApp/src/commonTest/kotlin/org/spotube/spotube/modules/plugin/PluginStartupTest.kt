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

package org.spotube.spotube.modules.plugin

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.spotube.spotube.core.zipline.PluginService
import org.spotube.spotube.core.zipline.PluginServiceScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PluginStartupTest {
    private class Fake(
        private val onStart: suspend () -> Unit,
    ) : PluginService {
        var stopped = false
        override val pluginId = "fake"
        override val loggedInFlow = MutableStateFlow(false)

        override suspend fun start() = onStart()

        override suspend fun stop() {
            stopped = true
        }

        override suspend fun <T> use(block: suspend PluginServiceScope.() -> T): T = error("unused")
    }

    @Test
    fun retriesAFailedAndAHungStart() =
        runTest {
            val made = mutableListOf<Fake>()
            val started =
                startWithRetry(
                    create = {
                        val attempt = made.size
                        Fake {
                            if (attempt == 0) error("boom")
                            if (attempt == 1) awaitCancellation()
                        }.also { made += it }
                    },
                    onFailure = { _, _ -> },
                )

            assertEquals(made[2], started)
            assertEquals(listOf(true, true, false), made.map { it.stopped })
        }

    @Test
    fun givesUpAfterFourAttempts() =
        runTest {
            val made = mutableListOf<Fake>()
            val started =
                startWithRetry(
                    create = { Fake { error("boom") }.also { made += it } },
                    onFailure = { _, _ -> },
                )

            assertNull(started)
            assertEquals(4, made.size)
            assertTrue(made.all { it.stopped })
        }
}
