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

package org.spotube.spotube.modules.equalizer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.spotube.spotube.core.audioplayer.equalizer.EQUALIZER_BAND_FREQUENCIES
import org.spotube.spotube.core.audioplayer.equalizer.EQUALIZER_CUSTOM_PRESET_ID
import org.spotube.spotube.core.audioplayer.equalizer.EQUALIZER_GAIN_RANGE
import org.spotube.spotube.core.audioplayer.equalizer.EqualizerPreset
import org.spotube.spotube.core.audioplayer.equalizer.EqualizerService
import org.spotube.spotube.core.audioplayer.equalizer.EQUALIZER_MAX_SAVED_PRESETS
import org.spotube.spotube.core.audioplayer.equalizer.EQUALIZER_PRESET_NAME_MAX_LENGTH
import org.spotube.spotube.core.audioplayer.equalizer.EqualizerSettings
import org.spotube.spotube.core.audioplayer.equalizer.SAVED_EQUALIZER_PRESET_ID_PREFIX
import org.spotube.spotube.core.audioplayer.equalizer.withNewSavedPreset
import org.spotube.spotube.core.audioplayer.equalizer.withSavedPreset
import org.spotube.spotube.core.audioplayer.equalizer.withoutSavedPreset
import org.spotube.spotube.core.audioplayer.equalizer.normalized
import org.spotube.spotube.core.audioplayer.equalizer.withBandGain
import org.spotube.spotube.core.audioplayer.equalizer.withPreamp
import org.spotube.spotube.core.audioplayer.equalizer.withPreset
import org.spotube.spotube.core.audioplayer.equalizer.forOutput
import org.spotube.spotube.core.audioplayer.equalizer.withOutputEdits
import org.spotube.spotube.core.audioplayer.equalizer.withPerOutput
import org.spotube.spotube.core.audioplayer.output.AudioOutputKind
import org.spotube.spotube.core.audioplayer.output.AudioOutputService
import org.spotube.spotube.modules.settings.SettingsRepository
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds

data class EqualizerBandUi(
    val index: Int,
    /** The number shown under the slider: "31", "125", "1", "16"... (see [kilohertz]). */
    val frequency: String,
    /** Whether [frequency] is in kHz rather than Hz. */
    val kilohertz: Boolean,
    val gainDb: Float,
    /** Signed gain with one decimal, e.g. "+3.5", "0.0". */
    val gainLabel: String)

data class SavedPresetUi(val id: String, val name: String)

data class EqualizerUiState(
    val enabled: Boolean = false,
    val presets: List<EqualizerPreset> = EqualizerPreset.entries,
    /** The selected built-in preset; null for a saved preset or a hand-edited curve. */
    val selectedPreset: EqualizerPreset? = EqualizerPreset.Flat,
    val savedPresets: List<SavedPresetUi> = emptyList(),
    /** The selected saved preset, if one is. */
    val selectedSavedPreset: SavedPresetUi? = null,
    /** Whether the "name your preset" dialog is open. */
    val isNamingPreset: Boolean = false,
    val newPresetName: String = "",
    val presetNameMaxLength: Int = EQUALIZER_PRESET_NAME_MAX_LENGTH,
    val canConfirmNewPreset: Boolean = false,
    /** False once [EQUALIZER_MAX_SAVED_PRESETS] presets are saved. */
    val canSaveMorePresets: Boolean = true,
    /** The bands were edited by hand and match no preset (built-in or saved). */
    val hasUnsavedCurve: Boolean = false,
    /** Only a hand-edited curve can be saved: built-in and saved presets already are. */
    val showSavePresetButton: Boolean = false,
    val preampDb: Float = 0f,
    val preampLabel: String = formatGainDb(0f),
    val bands: List<EqualizerBandUi> = EqualizerSettings().toBandsUi(),
    val gainRange: ClosedFloatingPointRange<Float> = EQUALIZER_GAIN_RANGE,
    /** Slider steps for [gainRange] in [EQUALIZER_GAIN_STEP_DB] increments. */
    val gainSteps: Int = EQUALIZER_GAIN_SLIDER_STEPS,
    val canReset: Boolean = false,
    /** Whether the per-output switch can be shown (there is a known output to keep a profile for). */
    val perOutputAvailable: Boolean = false,
    val perOutput: Boolean = false,
    /** The output being edited while [perOutput] is on; blank when it has no name (label it by [outputKind]). */
    val outputName: String = "",
    val outputKind: AudioOutputKind? = null)

/** Slider resolution in dB. */
const val EQUALIZER_GAIN_STEP_DB = 0.5f

private val EQUALIZER_GAIN_SLIDER_STEPS =
    ((EQUALIZER_GAIN_RANGE.endInclusive - EQUALIZER_GAIN_RANGE.start) / EQUALIZER_GAIN_STEP_DB).roundToInt() - 1

/**
 * Edits `UserSettings.equalizer`. Every edit is heard at once through [EqualizerService.preview];
 * saving is debounced, so the settings store isn't rewritten for every frame of a drag.
 */
@OptIn(FlowPreview::class)
class EqualizerViewModel(
    private val settingsRepository: SettingsRepository,
    private val equalizerService: EqualizerService,
    private val outputService: AudioOutputService) : ViewModel() {
    /** Unsaved edits; null once there are none pending. */
    private val draft = MutableStateFlow<EqualizerSettings?>(null)

    /** The name typed for a new preset; null while not naming one. Never persisted. */
    private val newPresetName = MutableStateFlow<String?>(null)

    val uiState: StateFlow<EqualizerUiState> = combine(
        settingsRepository.userSettings, draft, newPresetName, outputService.current
    ) { settings, pending, naming, output ->
        val equalizer = (pending ?: settings.equalizer).normalized()
        val state = equalizer.forOutput(output?.id).toUiState()
        state.copy(
            perOutputAvailable = output != null,
            perOutput = equalizer.perOutput,
            outputName = output?.name.orEmpty(),
            outputKind = output?.kind,
            isNamingPreset = naming != null,
            showSavePresetButton = state.hasUnsavedCurve,
            newPresetName = naming.orEmpty(),
            canConfirmNewPreset = !naming.isNullOrBlank() && state.canSaveMorePresets)
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        settingsRepository.userSettings.value.equalizer.normalized().forOutput(outputService.current.value?.id).toUiState())

    init {
        viewModelScope.launch {
            draft.filterNotNull().debounce(SAVE_DEBOUNCE).collect { save(it) }
        }
    }

    fun setEnabled(enabled: Boolean) = edit { copy(enabled = enabled) }

    fun selectPreset(preset: EqualizerPreset) = edit { withPreset(preset).copy(enabled = true) }

    fun setBandGain(index: Int, gainDb: Float) = edit { withBandGain(index, gainDb.snapToStep()) }

    fun setPreamp(preampDb: Float) = edit { withPreamp(preampDb.snapToStep()) }

    fun reset() = edit { withPreset(EqualizerPreset.Flat).withPreamp(0f) }

    fun selectSavedPreset(id: String) = edit { withSavedPreset(id).copy(enabled = true) }

    /** Gives each output its own curve (or goes back to one curve for all). */
    fun setPerOutput(on: Boolean) {
        val output = outputService.current.value
        update { withPerOutput(on, output?.id, output?.name.orEmpty()) }
    }

    fun startNamingPreset() {
        newPresetName.value = ""
    }

    fun updateNewPresetName(name: String) {
        if (newPresetName.value != null) newPresetName.value = name.take(EQUALIZER_PRESET_NAME_MAX_LENGTH)
    }

    fun cancelNamingPreset() {
        newPresetName.value = null
    }

    /** Saves the current bands under the typed name and selects the new preset. */
    fun confirmNewPreset() {
        val name = newPresetName.value ?: return
        val output = outputService.current.value?.id
        val current = (draft.value ?: settingsRepository.userSettings.value.equalizer).normalized().forOutput(output)
        val id = SAVED_EQUALIZER_PRESET_ID_PREFIX + Random.nextBytes(8).joinToString("") { byte ->
            (byte.toInt() and 0xff).toString(16).padStart(2, '0')
        }
        val next = current.withNewSavedPreset(id, name) ?: return
        edit { next }
        newPresetName.value = null
    }

    fun deleteSavedPreset(id: String) = edit { withoutSavedPreset(id) }

    /** Saves a pending drag right away, e.g. when the sheet closes. */
    fun flush() {
        val pending = draft.value ?: return
        viewModelScope.launch { save(pending) }
    }

    /** Edits the curve heard on the current output (its profile, or the shared curve). */
    private fun edit(transform: EqualizerSettings.() -> EqualizerSettings) {
        val output = outputService.current.value
        update { withOutputEdits(output?.id, output?.name.orEmpty(), forOutput(output?.id).transform()) }
    }

    private fun update(transform: EqualizerSettings.() -> EqualizerSettings) {
        val current = draft.value ?: settingsRepository.userSettings.value.equalizer
        val next = current.normalized().transform()
        draft.value = next
        equalizerService.preview(next)
    }

    private suspend fun save(settings: EqualizerSettings) {
        val current = settingsRepository.getCurrentSettings()
        if (current.equalizer != settings) settingsRepository.updateSettings(current.copy(equalizer = settings))
        // Hand over from the preview only once the saved value is visible, or the player would
        // briefly fall back to the old curve. Newer edits made meanwhile are kept.
        settingsRepository.userSettings.first { it.equalizer == settings }
        draft.compareAndSet(settings, null)
        equalizerService.endPreview(settings)
    }

    private companion object {
        val SAVE_DEBOUNCE = 400.milliseconds
    }
}

private fun Float.snapToStep(): Float = (this / EQUALIZER_GAIN_STEP_DB).roundToInt() * EQUALIZER_GAIN_STEP_DB

private fun EqualizerSettings.toUiState(): EqualizerUiState {
    val preset = EqualizerPreset.fromId(presetId)
    val saved = savedPresets.map { SavedPresetUi(it.id, it.name) }
    return EqualizerUiState(
        enabled = enabled,
        selectedPreset = preset,
        savedPresets = saved,
        selectedSavedPreset = saved.firstOrNull { it.id == presetId },
        canSaveMorePresets = savedPresets.size < EQUALIZER_MAX_SAVED_PRESETS,
        hasUnsavedCurve = presetId == EQUALIZER_CUSTOM_PRESET_ID,
        preampDb = preampDb,
        preampLabel = formatGainDb(preampDb),
        bands = toBandsUi(),
        canReset = preset != EqualizerPreset.Flat || preampDb != 0f)
}

private fun EqualizerSettings.toBandsUi(): List<EqualizerBandUi> = EQUALIZER_BAND_FREQUENCIES.mapIndexed { index, hz ->
    val gain = bandGainsDb.getOrElse(index) { 0f }
    EqualizerBandUi(
        index = index,
        frequency = if (hz >= 1_000) formatKilohertz(hz) else hz.toInt().toString(),
        kilohertz = hz >= 1_000,
        gainDb = gain,
        gainLabel = formatGainDb(gain))
}

private fun formatKilohertz(hz: Double): String {
    val tenths = (hz / 100).roundToInt()
    return if (tenths % 10 == 0) (tenths / 10).toString() else "${tenths / 10}.${tenths % 10}"
}

/** "+3.5", "-12.0", "0.0". */
internal fun formatGainDb(db: Float): String {
    val tenths = (db * 10).roundToInt()
    val sign = when {
        tenths > 0 -> "+"
        tenths < 0 -> "-"
        else -> ""
    }
    val magnitude = abs(tenths)
    return "$sign${magnitude / 10}.${magnitude % 10}"
}
