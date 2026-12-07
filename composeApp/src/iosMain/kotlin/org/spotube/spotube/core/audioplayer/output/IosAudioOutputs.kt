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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionPortAirPlay
import platform.AVFAudio.AVAudioSessionPortBluetoothA2DP
import platform.AVFAudio.AVAudioSessionPortBluetoothHFP
import platform.AVFAudio.AVAudioSessionPortBluetoothLE
import platform.AVFAudio.AVAudioSessionPortBuiltInSpeaker
import platform.AVFAudio.AVAudioSessionPortCarAudio
import platform.AVFAudio.AVAudioSessionPortDescription
import platform.AVFAudio.AVAudioSessionPortHDMI
import platform.AVFAudio.AVAudioSessionPortHeadphones
import platform.AVFAudio.AVAudioSessionPortLineOut
import platform.AVFAudio.AVAudioSessionPortUSBAudio
import platform.AVFAudio.currentRoute
import kotlin.time.Duration.Companion.seconds

/**
 * iOS output routing. Apps can't pick an output themselves: the player shows Apple's route picker
 * ([usesSystemPicker]), and this only reports where audio goes (`AVAudioSession.currentRoute`),
 * which the equalizer's per-output profiles follow.
 */
internal class IosAudioOutputs(scope: CoroutineScope) : AudioOutputControl {
    private val _current = MutableStateFlow<AudioOutput?>(null)

    override val outputs: StateFlow<List<AudioOutput>> = MutableStateFlow(emptyList())
    override val current: StateFlow<AudioOutput?> = _current.asStateFlow()
    override val selectedId: StateFlow<String?> = MutableStateFlow(null)
    override val usesSystemPicker: Boolean get() = true

    init {
        // Route changes are rare and a few seconds late is fine for an equalizer profile.
        scope.launch(Dispatchers.Main) {
            while (isActive) {
                _current.value = routedOutput()
                delay(2.seconds)
            }
        }
    }

    override suspend fun select(id: String?) = Unit

    private fun routedOutput(): AudioOutput? {
        val port = AVAudioSession.sharedInstance().currentRoute.outputs.firstOrNull() as? AVAudioSessionPortDescription
            ?: return null
        val type = port.portType
        val kind = when (type) {
            AVAudioSessionPortBuiltInSpeaker -> AudioOutputKind.SPEAKER
            AVAudioSessionPortHeadphones, AVAudioSessionPortLineOut -> AudioOutputKind.WIRED
            AVAudioSessionPortBluetoothA2DP, AVAudioSessionPortBluetoothLE, AVAudioSessionPortBluetoothHFP -> AudioOutputKind.BLUETOOTH
            AVAudioSessionPortUSBAudio, AVAudioSessionPortCarAudio -> AudioOutputKind.USB
            AVAudioSessionPortHDMI -> AudioOutputKind.HDMI
            AVAudioSessionPortAirPlay -> AudioOutputKind.AIRPLAY
            else -> AudioOutputKind.OTHER
        }
        // The UID identifies the device (a Bluetooth address, the AirPlay receiver) across reconnects.
        return AudioOutput("ios:${port.UID}", port.portName, kind)
    }
}
