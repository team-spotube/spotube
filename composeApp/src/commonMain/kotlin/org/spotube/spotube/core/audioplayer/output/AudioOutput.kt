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

import kotlinx.coroutines.flow.StateFlow

/** What kind of device an [AudioOutput] is, for its icon. */
enum class AudioOutputKind { SPEAKER, WIRED, BLUETOOTH, USB, HDMI, AIRPLAY, OTHER }

/**
 * A place the player can send audio to.
 *
 * [id] is stable for the same device across reconnects and app restarts (a PulseAudio sink name,
 * Android's device type plus its name/address, an iOS port UID): equalizer profiles and the saved
 * output choice are keyed by it. [SYSTEM_DEFAULT_ID] stands for "wherever the system sends it".
 */
data class AudioOutput(
    val id: String,
    val name: String,
    val kind: AudioOutputKind) {
    companion object {
        const val SYSTEM_DEFAULT_ID = "system-default"
    }
}

/** A player's output routing. Every player that can play a crossfade tail sends it the same way. */
interface AudioOutputControl {
    /**
     * Outputs the user can pick from, the system default first where there is one. Empty where
     * the platform doesn't let apps choose (iOS: [usesSystemPicker]).
     */
    val outputs: StateFlow<List<AudioOutput>>

    /** Where audio goes right now (also when the system routed it), or null while unknown. */
    val current: StateFlow<AudioOutput?>

    /** The output the user picked in the app; null follows the system. */
    val selectedId: StateFlow<String?>

    /** True on iOS: only the system route picker can change the output. */
    val usesSystemPicker: Boolean get() = false

    /** Sends audio to [id] (one of [outputs]), or back to the system's choice for null. */
    suspend fun select(id: String?)
}
