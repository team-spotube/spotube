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

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.SYSTEM
import org.spotube.spotube.core.db.DatabaseKeys
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopShellStateTest {
    private val file = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "shell-${Random.nextLong()}.preferences_pb"

    @AfterTest
    fun cleanUp() = FileSystem.SYSTEM.delete(file)

    private fun TestScope.store(): DataStore<Preferences> = PreferenceDataStoreFactory.createWithPath(scope = backgroundScope, produceFile = { file })

    private fun TestScope.shell(docked: Boolean = true) = DesktopShellState(store(), backgroundScope).apply { onLayoutChanged(active = true, docked = docked) }

    @Test
    fun aTabButtonOpensSwitchesAndCloses() =
        runTest {
            val shell = shell()
            shell.togglePanel(SidePanelTab.Queue)
            assertTrue(shell.uiState.value.isShowing(SidePanelTab.Queue))
            shell.togglePanel(SidePanelTab.Lyrics)
            assertTrue(shell.uiState.value.isShowing(SidePanelTab.Lyrics))
            shell.togglePanel(SidePanelTab.Lyrics)
            assertFalse(shell.uiState.value.isPanelVisible)
        }

    @Test
    fun narrowingTheWindowDoesNotCoverThePage() =
        runTest {
            val shell = shell()
            shell.togglePanel(SidePanelTab.Queue)
            shell.onLayoutChanged(active = true, docked = false)
            assertFalse(shell.uiState.value.isPanelVisible)
            shell.togglePanel(SidePanelTab.Queue)
            assertTrue(shell.uiState.value.isPanelVisible)
            shell.onNavigated()
            assertFalse(shell.uiState.value.isPanelVisible)
            // Widening it again brings the docked panel back.
            shell.onLayoutChanged(active = true, docked = true)
            assertTrue(shell.uiState.value.isShowing(SidePanelTab.Queue))
        }

    @Test
    fun nowPlayingMakesWayForThePanelAndForPages() =
        runTest {
            val shell = shell()
            shell.togglePanel(SidePanelTab.Queue)
            shell.toggleNowPlaying()
            shell.togglePanel(SidePanelTab.Queue)
            assertFalse(shell.uiState.value.nowPlayingOpen)
            assertTrue(shell.uiState.value.isShowing(SidePanelTab.Queue))
            shell.toggleNowPlaying()
            shell.onNavigated()
            assertFalse(shell.uiState.value.nowPlayingOpen)
            assertTrue(shell.uiState.value.isPanelVisible)
        }

    @Test
    fun phonesHaveNoPanel() =
        runTest {
            val shell = DesktopShellState(store(), backgroundScope)
            assertFalse(shell.togglePanel(SidePanelTab.Lyrics))
            assertFalse(shell.toggleNowPlaying())
            assertFalse(shell.uiState.value.isPanelVisible)
        }

    @Test
    fun theMiniWindowOnlyOpensWhereThereIsOne() =
        runTest {
            val shell = shell()
            shell.toggleMiniPlayer()
            assertFalse(shell.miniPlayerOpen.value)
            shell.miniPlayerSupported = true
            shell.toggleMiniPlayer()
            assertTrue(shell.miniPlayerOpen.value)
        }

    @Test
    fun theLayoutSurvivesARestart() =
        runTest {
            val store = store()
            DesktopShellState(store, backgroundScope).apply {
                onLayoutChanged(active = true, docked = true)
                selectTab(SidePanelTab.Track)
                setPanelWidth(412f)
            }
            store.data.first { it[DatabaseKeys.DESKTOP_SHELL_LAYOUT_KEY]?.contains("412") == true }
            val restored = DesktopShellState(store, backgroundScope).uiState.first { it.layout.panelWidthDp != null }.layout
            assertEquals(DesktopShellLayout(panelOpen = true, panelTab = SidePanelTab.Track, panelWidthDp = 412f), restored)
        }
}
