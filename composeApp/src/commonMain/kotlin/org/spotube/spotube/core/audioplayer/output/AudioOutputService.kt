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

package org.spotube.spotube.core.audioplayer.output

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.diagnostics.Breadcrumbs
import org.spotube.spotube.modules.settings.UserSettingsStore

/**
 * The output the user picks in the app (Koin, created at start): passed to the player and saved as
 * `UserSettings.audioOutputId`, then picked again after a restart (or when the device comes back)
 * as soon as the player lists it.
 */
class AudioOutputService(
    audioPlayer: AudioPlayerInterface,
    private val settings: UserSettingsStore,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)) {
    private val control: AudioOutputControl? = audioPlayer.outputControl

    val outputs: StateFlow<List<AudioOutput>> = control?.outputs ?: MutableStateFlow(emptyList())
    val current: StateFlow<AudioOutput?> = control?.current ?: MutableStateFlow(null)
    val selectedId: StateFlow<String?> = control?.selectedId ?: MutableStateFlow(null)
    val usesSystemPicker: Boolean = control?.usesSystemPicker == true

    init {
        if (control != null) {
            // Only the kind: names like "Sam's headphones" are personal
            scope.launch {
                control.current.filterNotNull().distinctUntilChangedBy { it.id }
                    .collect { Breadcrumbs.playback("Audio output", "kind" to it.kind) }
            }
            scope.launch {
                combine(settings.userSettings.map { it.audioOutputId }.distinctUntilChanged(), control.outputs) { saved, outputs ->
                    saved?.takeIf { id -> outputs.any { it.id == id } }
                }.distinctUntilChanged().collect { available ->
                    if (available != null && control.selectedId.value != available) control.select(available)
                }
            }
        }
    }

    /** Plays through [id] from now on (null or [AudioOutput.SYSTEM_DEFAULT_ID]: the system's choice). */
    suspend fun select(id: String?) {
        val control = control ?: return
        val chosen = id?.takeIf { it != AudioOutput.SYSTEM_DEFAULT_ID }
        control.select(chosen)
        val current = settings.userSettings.value
        if (current.audioOutputId != chosen) settings.updateSettings(current.copy(audioOutputId = chosen))
    }
}
