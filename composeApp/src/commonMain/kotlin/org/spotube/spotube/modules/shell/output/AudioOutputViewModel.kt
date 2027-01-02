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

package org.spotube.spotube.modules.shell.output

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.spotube.spotube.core.audioplayer.output.AudioOutput
import org.spotube.spotube.core.audioplayer.output.AudioOutputKind
import org.spotube.spotube.core.audioplayer.output.AudioOutputService

/** One row of the output picker. [name] is blank when the platform has no name for it (the composable labels it by [kind]). */
data class AudioOutputItem(
    val id: String,
    val name: String,
    val kind: AudioOutputKind,
    /** The "follow the system" entry (desktop, Android). */
    val isSystemDefault: Boolean,
    val selected: Boolean,
)

data class AudioOutputUiState(
    val items: List<AudioOutputItem> = emptyList(),
    /** Where audio goes right now, for the button's icon. */
    val currentKind: AudioOutputKind? = null,
    val currentName: String? = null,
    /** iOS: show Apple's route picker instead of [items]. */
    val usesSystemPicker: Boolean = false,
    /** Whether there is anything to pick (hide the button otherwise). */
    val available: Boolean = false,
    val isMenuOpen: Boolean = false,
)

class AudioOutputViewModel(
    private val service: AudioOutputService,
) : ViewModel() {
    private val menuOpen = MutableStateFlow(false)

    val uiState: StateFlow<AudioOutputUiState> =
        combine(
            service.outputs,
            service.current,
            service.selectedId,
            menuOpen,
        ) { outputs, current, selectedId, open ->
            // Nothing picked in the app: the system default entry, or else the routed device.
            val selected = selectedId ?: outputs.firstOrNull { it.id == AudioOutput.SYSTEM_DEFAULT_ID }?.id ?: current?.id
            val items =
                outputs.map { output ->
                    AudioOutputItem(
                        id = output.id,
                        name = output.name,
                        kind = output.kind,
                        isSystemDefault = output.id == AudioOutput.SYSTEM_DEFAULT_ID,
                        selected = output.id == selected,
                    )
                }
            AudioOutputUiState(
                items = items,
                currentKind = current?.kind,
                currentName = current?.name,
                usesSystemPicker = service.usesSystemPicker,
                // One real device (plus "System default") leaves nothing to choose.
                available = service.usesSystemPicker || items.count { !it.isSystemDefault } > 1,
                isMenuOpen = open && !service.usesSystemPicker,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AudioOutputUiState(usesSystemPicker = service.usesSystemPicker))

    fun setMenuOpen(open: Boolean) {
        menuOpen.value = open
    }

    fun select(id: String) {
        menuOpen.value = false
        viewModelScope.launch { service.select(id) }
    }
}
