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
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.spotube.spotube.core.db.DatabaseKeys
import kotlin.time.Duration.Companion.milliseconds

@Serializable
enum class SidePanelTab { Queue, Lyrics, Track }

/** The part of the shell's layout that survives a restart. */
@Serializable
data class DesktopShellLayout(
    val panelOpen: Boolean = false,
    val panelTab: SidePanelTab = SidePanelTab.Queue,
    /** Null until the user drags the panel's edge: the theme's width applies. */
    val panelWidthDp: Float? = null,
    val sidebarExpanded: Boolean = true,
)

data class DesktopShellUiState(
    val layout: DesktopShellLayout = DesktopShellLayout(),
    /** False while the window is too narrow to dock the panel; it then floats over the page. */
    val panelDocked: Boolean = true,
    /** Whether the floating panel is up. Kept apart from the docked one, so a window made narrow isn't covered by it. */
    val panelFloating: Boolean = false,
    /** The Track tab shows the alternative sources instead of the track. */
    val choosingSource: Boolean = false,
    val nowPlayingOpen: Boolean = false,
) {
    val isPanelVisible: Boolean get() = if (panelDocked) layout.panelOpen else panelFloating

    fun isShowing(tab: SidePanelTab): Boolean = isPanelVisible && layout.panelTab == tab
}

/**
 * What is open around the page on sidebar layouts, and the mini window (Koin single: the shell, the player bar,
 * the keyboard shortcuts and the desktop window all act on it).
 */
@OptIn(FlowPreview::class)
class DesktopShellState(
    private val store: DataStore<Preferences>,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private val json = Json { ignoreUnknownKeys = true }

    private val _uiState = MutableStateFlow(DesktopShellUiState())
    val uiState: StateFlow<DesktopShellUiState> = _uiState.asStateFlow()

    private val _miniPlayerOpen = MutableStateFlow(false)
    val miniPlayerOpen: StateFlow<Boolean> = _miniPlayerOpen.asStateFlow()

    /** Set by the desktop window code; there is no mini window elsewhere. */
    var miniPlayerSupported: Boolean = false

    /** False on phones and narrow windows, which use sheets and have nothing of this on screen. */
    private var active = false

    init {
        scope.launch {
            val saved =
                runCatching {
                    store.data
                        .first()[DatabaseKeys.DESKTOP_SHELL_LAYOUT_KEY]
                        ?.let { json.decodeFromString<DesktopShellLayout>(it) }
                }.getOrNull()
            // Anything the user touched before the file was read wins.
            if (saved != null) {
                _uiState.update { if (it.layout == DesktopShellLayout()) it.copy(layout = saved) else it }
            }
            var written = saved ?: DesktopShellLayout()
            _uiState.map { it.layout }.distinctUntilChanged().debounce(SAVE_DEBOUNCE).collect { layout ->
                if (layout != written) {
                    save(layout)
                    written = layout
                }
            }
        }
    }

    private suspend fun save(layout: DesktopShellLayout) {
        runCatching {
            store.edit { it[DatabaseKeys.DESKTOP_SHELL_LAYOUT_KEY] = json.encodeToString(layout) }
        }
    }

    /** Reported by the shell. [active] is whether it draws the sidebar layout at all. */
    fun onLayoutChanged(
        active: Boolean,
        docked: Boolean,
    ) {
        this.active = active
        _uiState.update {
            when {
                !active -> it.copy(panelFloating = false, nowPlayingOpen = false)
                docked == it.panelDocked -> it
                else -> it.copy(panelDocked = docked, panelFloating = false)
            }
        }
    }

    /** Opens [tab], or closes the panel when it is already showing. False when this layout has no panel. */
    fun togglePanel(tab: SidePanelTab): Boolean {
        if (!active) return false
        _uiState.update { state ->
            // Over Now Playing the panel can't be seen, so its button brings the panel into view instead of closing it.
            if (state.isShowing(tab) && !state.nowPlayingOpen) {
                state.withPanel(open = false)
            } else {
                state.copy(nowPlayingOpen = false, choosingSource = false).withPanel(open = true, tab = tab)
            }
        }
        return true
    }

    fun selectTab(tab: SidePanelTab) = _uiState.update { it.copy(choosingSource = false).withPanel(open = true, tab = tab) }

    fun closePanel() = _uiState.update { it.withPanel(open = false) }

    /** Shows the current track's alternative sources in the Track tab. */
    fun chooseSource() =
        _uiState.update {
            it.copy(choosingSource = true, nowPlayingOpen = false).withPanel(open = true, tab = SidePanelTab.Track)
        }

    fun stopChoosingSource() = _uiState.update { it.copy(choosingSource = false) }

    fun setPanelWidth(widthDp: Float?) = _uiState.update { it.copy(layout = it.layout.copy(panelWidthDp = widthDp)) }

    fun setSidebarExpanded(expanded: Boolean) = _uiState.update { it.copy(layout = it.layout.copy(sidebarExpanded = expanded)) }

    fun toggleNowPlaying(): Boolean {
        if (!active) return false
        _uiState.update { it.copy(nowPlayingOpen = !it.nowPlayingOpen, panelFloating = false) }
        return true
    }

    fun closeNowPlaying() = _uiState.update { it.copy(nowPlayingOpen = false) }

    /** The user went to another page: whatever lies over it has to make way. */
    fun onNavigated() = _uiState.update { it.copy(nowPlayingOpen = false, panelFloating = false) }

    fun toggleMiniPlayer() {
        if (miniPlayerSupported) _miniPlayerOpen.update { !it }
    }

    fun closeMiniPlayer() {
        _miniPlayerOpen.value = false
    }

    private fun DesktopShellUiState.withPanel(
        open: Boolean,
        tab: SidePanelTab = layout.panelTab,
    ): DesktopShellUiState =
        if (panelDocked) {
            copy(layout = layout.copy(panelOpen = open, panelTab = tab))
        } else {
            copy(layout = layout.copy(panelTab = tab), panelFloating = open)
        }

    private companion object {
        val SAVE_DEBOUNCE = 400.milliseconds
    }
}
