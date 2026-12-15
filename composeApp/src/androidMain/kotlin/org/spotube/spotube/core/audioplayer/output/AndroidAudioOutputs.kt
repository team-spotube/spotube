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

import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.seconds

/**
 * Android output routing: the connected media outputs from [AudioManager], and the user's pick
 * passed to every ExoPlayer through [applyPreferred] (`setPreferredAudioDevice`). Null preferred
 * means the system routes (the "Automatic" entry).
 */
internal class AndroidAudioOutputs(
    private val audioManager: AudioManager,
    private val scope: CoroutineScope,
    private val applyPreferred: (AudioDeviceInfo?) -> Unit) : AudioOutputControl {
    private val _outputs = MutableStateFlow<List<AudioOutput>>(emptyList())
    private val _current = MutableStateFlow<AudioOutput?>(null)
    private val _selectedId = MutableStateFlow<String?>(null)

    override val outputs: StateFlow<List<AudioOutput>> = _outputs.asStateFlow()
    override val current: StateFlow<AudioOutput?> = _current.asStateFlow()
    override val selectedId: StateFlow<String?> = _selectedId.asStateFlow()

    /** The device the user picked, while it is connected. Main thread. */
    var preferredDevice: AudioDeviceInfo? = null
        private set

    private val mediaAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    @Volatile
    private var closed = false

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = refresh()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = refresh()
    }

    private val pollJob: Job

    init {
        audioManager.registerAudioDeviceCallback(deviceCallback, Handler(Looper.getMainLooper()))
        // The system's output switcher can move media without adding or removing a device.
        pollJob = scope.launch(Dispatchers.Main) {
            while (isActive) {
                refresh()
                delay(3.seconds)
            }
        }
    }

    override suspend fun select(id: String?) = withContext(Dispatchers.Main) {
        _selectedId.value = id?.takeIf { it != AudioOutput.SYSTEM_DEFAULT_ID }
        refresh()
    }

    /** Stops watching devices; the player it routes is being released. */
    fun close() {
        closed = true
        pollJob.cancel()
        audioManager.unregisterAudioDeviceCallback(deviceCallback)
    }

    /** Re-reads the devices; also re-points a reconnected pick (a new AudioDeviceInfo) at the players. */
    fun refresh() {
        if (closed) return
        val devices = mediaOutputs()
        val list = devices.map { it.second }
        _outputs.value = listOf(AudioOutput(AudioOutput.SYSTEM_DEFAULT_ID, "", AudioOutputKind.OTHER)) + list
        val wanted = _selectedId.value?.let { id -> devices.firstOrNull { it.second.id == id }?.first }
        if (wanted?.id != preferredDevice?.id) {
            preferredDevice = wanted
            applyPreferred(wanted)
        }
        _current.value = wanted?.let { device -> devices.first { it.first == device }.second } ?: routedOutput(devices)
    }

    /** Where the system sends media now. */
    private fun routedOutput(devices: List<Pair<AudioDeviceInfo, AudioOutput>>): AudioOutput? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val routed = runCatching { audioManager.getAudioDevicesForAttributes(mediaAttributes) }.getOrNull().orEmpty()
            routed.firstNotNullOfOrNull { attr ->
                devices.firstOrNull { (info, _) -> info.type == attr.type && (attr.address.isEmpty() || info.address == attr.address) }?.second
            }?.let { return it }
        }
        // Older Android: the usual priority (headphones of any kind over the loudspeaker).
        return devices.minByOrNull { ROUTING_PRIORITY.indexOf(it.second.kind).let { index -> if (index < 0) Int.MAX_VALUE else index } }?.second
    }

    /** One entry per physical output (Android lists several per Bluetooth/USB device). */
    private fun mediaOutputs(): List<Pair<AudioDeviceInfo, AudioOutput>> =
        audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .mapNotNull { info -> kindOf(info.type)?.let { kind -> info to AudioOutput(idOf(info, kind), info.productName?.toString().orEmpty(), kind) } }
            .distinctBy { it.second.id }

    private fun idOf(info: AudioDeviceInfo, kind: AudioOutputKind): String {
        // The address identifies a Bluetooth/USB device across reconnects; built-ins have none.
        val identity = info.address.takeIf { it.isNotBlank() } ?: info.productName?.toString().orEmpty()
        return "android:${kind.name.lowercase()}:${info.type}:$identity"
    }

    private fun kindOf(type: Int): AudioOutputKind? = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> AudioOutputKind.SPEAKER
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_AUX_LINE -> AudioOutputKind.WIRED
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_HEARING_AID,
        TYPE_BLE_HEADSET, TYPE_BLE_SPEAKER -> AudioOutputKind.BLUETOOTH
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_ACCESSORY, AudioDeviceInfo.TYPE_DOCK -> AudioOutputKind.USB
        AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC, TYPE_HDMI_EARC,
        AudioDeviceInfo.TYPE_LINE_DIGITAL -> AudioOutputKind.HDMI
        else -> null // earpiece, telephony, buses, FM...: not for music
    }

    private companion object {
        // Constants newer than minSdk 28, by value.
        const val TYPE_BLE_HEADSET = 26
        const val TYPE_BLE_SPEAKER = 27
        const val TYPE_HDMI_EARC = 29

        val ROUTING_PRIORITY = listOf(
            AudioOutputKind.BLUETOOTH, AudioOutputKind.USB, AudioOutputKind.WIRED,
            AudioOutputKind.HDMI, AudioOutputKind.SPEAKER)
    }
}
