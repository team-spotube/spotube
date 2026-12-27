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

package org.spotube.spotube.modules.shell.desktop

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.core.ui.theming.SpotubeTheme
import org.spotube.spotube.modules.settings.UserSettings
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The shell's panel, driven with a real pointer: sidebar 200, player 100, the rest page and panel. */
class DesktopShellScaffoldTest {
    private class Clicks {
        var page = 0
        var panel = 0
    }

    private class Driver(
        val scene: ImageComposeScene,
        val shell: DesktopShellState,
        val clicks: Clicks,
    ) {
        private var time = 0L

        fun settle() =
            repeat(40) {
                scene.render(time).close()
                time += 16_000_000L
                Thread.sleep(2)
            }

        fun click(at: Offset) {
            scene.sendPointerEvent(PointerEventType.Move, at)
            scene.sendPointerEvent(PointerEventType.Press, at)
            // A real hand moves a little between pressing and releasing.
            scene.sendPointerEvent(PointerEventType.Move, at + Offset(1f, 0f))
            scene.sendPointerEvent(PointerEventType.Release, at + Offset(1f, 0f))
            settle()
        }

        fun drag(
            from: Offset,
            to: Offset,
        ) {
            scene.sendPointerEvent(PointerEventType.Move, from)
            scene.sendPointerEvent(PointerEventType.Press, from)
            for (i in 1..10) scene.sendPointerEvent(PointerEventType.Move, from + (to - from) * (i / 10f))
            scene.sendPointerEvent(PointerEventType.Release, to)
            settle()
        }
    }

    private fun shellTest(
        width: Int,
        block: Driver.() -> Unit,
    ) {
        val scope = CoroutineScope(Dispatchers.Default + Job())
        val dir = Files.createTempDirectory("shell").toFile()
        val shell = DesktopShellState(PreferenceDataStoreFactory.create(scope = scope) { File(dir, "s.preferences_pb") }, scope)
        val clicks = Clicks()
        try {
            ImageComposeScene(width, 700) {
                SpotubeTheme(UserSettings()) {
                    val state by shell.uiState.collectAsState()
                    DesktopShellScaffold(
                        state,
                        shell,
                        Routes.Home,
                        sidebar = { Box(Modifier.width(200.dp).fillMaxHeight()) },
                        player = { Box(Modifier.fillMaxWidth().height(100.dp)) },
                        nowPlaying = {},
                        windowControls = {},
                        panel = { Box(Modifier.fillMaxSize().clickable { clicks.panel++ }) },
                        page = { Box(Modifier.fillMaxSize().clickable { clicks.page++ }) },
                    )
                }
            }.use { scene ->
                Driver(scene, shell, clicks).apply { settle() }.block()
            }
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun dockedPanelSharesTheRowWithThePage() =
        shellTest(1400) {
            assertTrue(shell.togglePanel(SidePanelTab.Queue))
            settle()
            assertTrue(shell.uiState.value.panelDocked)
            click(Offset(400f, 300f))
            click(Offset(1300f, 400f))
            assertEquals(1 to 1, clicks.page to clicks.panel)
            assertTrue(shell.uiState.value.isPanelVisible)
        }

    @Test
    fun draggingTheEdgeResizesWithinTheLimits() =
        shellTest(1400) {
            shell.togglePanel(SidePanelTab.Queue)
            settle()
            val edge = Offset(1400f - 360f + 4f, 300f)
            drag(edge, edge - Offset(80f, 0f))
            val wider = assertNotNull(shell.uiState.value.layout.panelWidthDp)
            assertTrue(wider in 415f..441f, "$wider")
            drag(Offset(1400f - wider + 4f, 300f), Offset(300f, 300f))
            assertEquals(520f, shell.uiState.value.layout.panelWidthDp)
        }

    @Test
    fun narrowWindowsFloatThePanelAndAClickOutsideClosesIt() =
        shellTest(900) {
            shell.togglePanel(SidePanelTab.Queue)
            settle()
            assertFalse(shell.uiState.value.panelDocked)
            click(Offset(800f, 400f))
            assertEquals(1, clicks.panel)
            click(Offset(300f, 300f))
            assertEquals(0, clicks.page)
            assertFalse(shell.uiState.value.isPanelVisible)
        }

    @Test
    fun nowPlayingCoversThePage() =
        shellTest(1400) {
            shell.toggleNowPlaying()
            settle()
            click(Offset(400f, 300f))
            assertEquals(0, clicks.page)
            shell.closeNowPlaying()
            settle()
            click(Offset(400f, 300f))
            assertEquals(1, clicks.page)
        }
}
