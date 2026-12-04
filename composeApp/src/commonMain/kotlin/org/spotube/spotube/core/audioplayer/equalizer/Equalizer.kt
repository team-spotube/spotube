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

package org.spotube.spotube.core.audioplayer.equalizer

import kotlinx.serialization.Serializable
import kotlin.math.abs

/**
 * Centre frequencies (Hz) of the equalizer bands: the ISO 266 octave bands, which are also what
 * libVLC's equalizer API uses (`libvlc_audio_equalizer_get_band_frequency` reads its ISO table).
 * Desktop and iOS hand the gains to libVLC band by band; Android runs them through [EqualizerDsp]
 * at these frequencies, so a curve sounds the same everywhere.
 */
val EQUALIZER_BAND_FREQUENCIES: List<Double> = listOf(31.25, 62.5, 125.0, 250.0, 500.0, 1_000.0, 2_000.0, 4_000.0, 8_000.0, 16_000.0)

val EQUALIZER_BAND_COUNT: Int = EQUALIZER_BAND_FREQUENCIES.size

/** Range of a band gain, in dB. libVLC accepts ±20; past ±12 it only clips. */
val EQUALIZER_GAIN_RANGE: ClosedFloatingPointRange<Float> = -12f..12f

/**
 * libVLC's equalizer scales the dry signal by 0.25 (-12 dB, `EQZ_IN_FACTOR` in VLC's
 * `audio_filter/equalizer.c`) and expects a preamp of +12 dB for unity: every VLC preset, "flat"
 * included, uses 12. Our preamp is relative to unity (0 dB = as loud as with the equalizer off),
 * so libVLC players add this before handing it over.
 */
const val LIBVLC_PREAMP_UNITY_DB = 12f

/** Range of the preamp, in dB relative to unity. libVLC caps its preamp at +20, i.e. +8 here. */
val EQUALIZER_PREAMP_RANGE: ClosedFloatingPointRange<Float> = -12f..8f

/** Preset id stored once the user moves a slider by hand. */
const val EQUALIZER_CUSTOM_PRESET_ID = "custom"

private val FLAT_GAINS = List(EQUALIZER_BAND_COUNT) { 0f }

/**
 * Built-in band curves. They don't touch the preamp, so picking one never makes playback quieter
 * than with the equalizer off. [id] is what gets persisted: never rename one.
 */
enum class EqualizerPreset(val id: String, val bandGainsDb: List<Float>) {
    // Gains are per band, in EQUALIZER_BAND_FREQUENCIES order: 31, 62, 125, 250, 500 Hz, 1, 2, 4, 8, 16 kHz.
    Flat("flat", FLAT_GAINS),
    BassBoost("bass_boost", listOf(6f, 6f, 5f, 3f, 1f, 0f, 0f, 0f, 0f, 0f)),
    BassReducer("bass_reducer", listOf(-6f, -6f, -5f, -3f, -1f, 0f, 0f, 0f, 0f, 0f)),
    TrebleBoost("treble_boost", listOf(0f, 0f, 0f, 0f, 0f, 1f, 3f, 5f, 6f, 6f)),
    Vocal("vocal", listOf(-3f, -3f, -2f, 0f, 2f, 4f, 4f, 3f, 1f, 0f)),
    Rock("rock", listOf(5f, 4f, 3f, 1f, -1f, -1f, 1f, 3f, 4f, 5f)),
    Pop("pop", listOf(-1f, 0f, 2f, 4f, 5f, 4f, 2f, 0f, -1f, -1f)),
    Jazz("jazz", listOf(4f, 3f, 1f, 2f, -1f, -1f, 0f, 1f, 3f, 4f)),
    Classical("classical", listOf(0f, 0f, 0f, 0f, 0f, 0f, -3f, -4f, -4f, -5f)),
    Electronic("electronic", listOf(5f, 4f, 1f, 0f, -2f, 2f, 1f, 2f, 4f, 5f)),
    HipHop("hip_hop", listOf(5f, 5f, 3f, 1f, -1f, -1f, 1f, -1f, 1f, 2f)),
    Acoustic("acoustic", listOf(4f, 4f, 3f, 1f, 2f, 2f, 3f, 3f, 2f, 1f));

    companion object {
        fun fromId(id: String): EqualizerPreset? = entries.firstOrNull { it.id == id }
    }
}

/** The user's equalizer, persisted in `UserSettings.equalizer`. Run it through [normalized] before use. */
@Serializable
data class EqualizerSettings(
    val enabled: Boolean = false,
    /** An [EqualizerPreset.id], or [EQUALIZER_CUSTOM_PRESET_ID]. */
    val presetId: String = EqualizerPreset.Flat.id,
    val preampDb: Float = 0f,
    val bandGainsDb: List<Float> = FLAT_GAINS)

/**
 * What a player has to apply: a preamp and one gain per [EQUALIZER_BAND_FREQUENCIES] entry, in dB.
 * A 0 dB preamp is unity; see [LIBVLC_PREAMP_UNITY_DB] for libVLC.
 */
data class EqualizerCurve(val preampDb: Float, val bandGainsDb: List<Float>) {
    /** [preampDb] as libVLC's equalizer expects it. */
    val libVlcPreampDb: Float get() = preampDb + LIBVLC_PREAMP_UNITY_DB
}

private fun Float.clampGain(): Float = if (isFinite()) coerceIn(EQUALIZER_GAIN_RANGE) else 0f

private fun Float.clampPreamp(): Float = if (isFinite()) coerceIn(EQUALIZER_PREAMP_RANGE) else 0f

/** Repairs a stored value: exactly [EQUALIZER_BAND_COUNT] finite gains within range, a known preset id. */
fun EqualizerSettings.normalized(): EqualizerSettings {
    val gains = List(EQUALIZER_BAND_COUNT) { index -> bandGainsDb.getOrNull(index)?.clampGain() ?: 0f }
    val preset = presetId.takeIf { EqualizerPreset.fromId(it) != null } ?: EQUALIZER_CUSTOM_PRESET_ID
    return copy(presetId = preset, preampDb = preampDb.clampPreamp(), bandGainsDb = gains)
}

/** Switches the bands to [preset]; the preamp is the user's and stays. */
fun EqualizerSettings.withPreset(preset: EqualizerPreset): EqualizerSettings =
    copy(presetId = preset.id, bandGainsDb = preset.bandGainsDb)

fun EqualizerSettings.withBandGain(index: Int, gainDb: Float): EqualizerSettings {
    if (index !in 0 until EQUALIZER_BAND_COUNT) return this
    val gains = normalized().bandGainsDb.toMutableList().also { it[index] = gainDb.clampGain() }
    return copy(presetId = EQUALIZER_CUSTOM_PRESET_ID, bandGainsDb = gains)
}

/** Changes only the preamp: a preset describes the bands, so it stays selected. */
fun EqualizerSettings.withPreamp(preampDb: Float): EqualizerSettings = copy(preampDb = preampDb.clampPreamp())

/** Below this a gain is inaudible and the band (or the whole curve) is skipped. */
internal const val EQUALIZER_SILENT_DB = 0.01f

/**
 * The curve to apply, or null when the equalizer is off or flat, in which case players remove
 * their equalizer entirely instead of running a no-op filter.
 */
fun EqualizerSettings.activeCurve(): EqualizerCurve? {
    if (!enabled) return null
    val settings = normalized()
    val flat = abs(settings.preampDb) < EQUALIZER_SILENT_DB &&
        settings.bandGainsDb.all { abs(it) < EQUALIZER_SILENT_DB }
    return if (flat) null else EqualizerCurve(settings.preampDb, settings.bandGainsDb)
}
