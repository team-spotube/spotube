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

import org.spotube.spotube.modules.equalizer.formatGainDb
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EqualizerTest {
    @Test
    fun perOutputProfilesKeepTheirOwnCurve() {
        val base = EqualizerSettings(enabled = true).withPreset(EqualizerPreset.Rock)
        // Turning it on copies the curve heard now, so nothing changes audibly.
        val on = base.withPerOutput(true, "headphones", "Headphones")
        assertEquals(base.bandGainsDb, on.forOutput("headphones").bandGainsDb)

        val edited = on.withOutputEdits("headphones", "Headphones", on.forOutput("headphones").withBandGain(0, 6f))
        assertEquals(6f, edited.forOutput("headphones").bandGainsDb[0])
        // Other outputs and the shared curve are untouched.
        assertEquals(base.bandGainsDb, edited.forOutput("speaker").bandGainsDb)
        assertEquals(base.bandGainsDb, edited.bandGainsDb)

        // Off: everything plays the shared curve again, and the profile is kept for later.
        val off = edited.withPerOutput(false, "headphones", "Headphones")
        assertEquals(base.bandGainsDb, off.forOutput("headphones").bandGainsDb)
        assertEquals(6f, off.withPerOutput(true, "headphones", "Headphones").forOutput("headphones").bandGainsDb[0])
    }

    @Test
    fun perOutputEditsWithoutAnOutputChangeTheSharedCurve() {
        val on = EqualizerSettings(enabled = true).withPerOutput(true, null, "")
        val edited = on.withOutputEdits(null, "", on.forOutput(null).withBandGain(3, -4f))
        assertEquals(-4f, edited.bandGainsDb[3])
        assertTrue(edited.outputProfiles.isEmpty())
        assertTrue(edited.perOutput)
    }

    @Test
    fun savingAPresetAloneCreatesNoProfile() {
        val on = EqualizerSettings(enabled = true).copy(perOutput = true)
        val view = on.forOutput("usb").withBandGain(1, 2f)
        val saved = assertNotNull(view.withNewSavedPreset("${SAVED_EQUALIZER_PRESET_ID_PREFIX}ab", "Mine"))
        // The bands changed (a profile), and the preset is shared by every output.
        val next = on.withOutputEdits("usb", "USB", saved)
        assertEquals(1, next.savedPresets.size)
        assertEquals("${SAVED_EQUALIZER_PRESET_ID_PREFIX}ab", next.forOutput("usb").presetId)
        // Deleting it from another output's view changes no curve and adds no profile there.
        val deleted = next.withOutputEdits("hdmi", "TV", next.forOutput("hdmi").withoutSavedPreset("${SAVED_EQUALIZER_PRESET_ID_PREFIX}ab"))
        assertTrue(deleted.savedPresets.isEmpty())
        assertEquals(setOf("usb"), deleted.outputProfiles.keys)
        // The usb profile pointed at it: normalizing turns it into a custom curve with the same bands.
        assertEquals(EQUALIZER_CUSTOM_PRESET_ID, deleted.normalized().forOutput("usb").presetId)
        assertEquals(2f, deleted.normalized().forOutput("usb").bandGainsDb[1])
    }

    @Test
    fun normalizationRepairsAndCapsProfiles() {
        val bad = EqualizerOutputProfile(true, "nope", 99f, listOf(Float.NaN, 100f), "X")
        val many = (0 until EQUALIZER_MAX_OUTPUT_PROFILES + 5).associate { "out$it" to bad }
        val normalized = EqualizerSettings(perOutput = true, outputProfiles = many + ("" to bad)).normalized()
        assertEquals(EQUALIZER_MAX_OUTPUT_PROFILES, normalized.outputProfiles.size)
        assertTrue("" !in normalized.outputProfiles)
        // The newest kept, the oldest dropped.
        assertTrue("out${EQUALIZER_MAX_OUTPUT_PROFILES + 4}" in normalized.outputProfiles)
        assertTrue("out0" !in normalized.outputProfiles)
        val profile = normalized.outputProfiles.values.first()
        assertEquals(EQUALIZER_CUSTOM_PRESET_ID, profile.presetId)
        assertEquals(EQUALIZER_BAND_COUNT, profile.bandGainsDb.size)
        assertEquals(0f, profile.bandGainsDb[0])
        assertTrue(profile.preampDb <= EQUALIZER_PREAMP_RANGE.endInclusive)
    }

    @Test
    fun everyPresetHasOneGainPerBandWithinRange() {
        EqualizerPreset.entries.forEach { preset ->
            assertEquals(EQUALIZER_BAND_COUNT, preset.bandGainsDb.size, preset.id)
            assertTrue(preset.bandGainsDb.all { it in EQUALIZER_GAIN_RANGE }, preset.id)
        }
        assertEquals(EqualizerPreset.entries.size, EqualizerPreset.entries.map { it.id }.toSet().size)
    }

    @Test
    fun normalizedRepairsStoredValues() {
        val broken = EqualizerSettings(
            enabled = true,
            presetId = "from_a_future_version",
            preampDb = Float.NaN,
            bandGainsDb = listOf(40f, -40f, Float.POSITIVE_INFINITY))
        val fixed = broken.normalized()
        assertEquals(EQUALIZER_CUSTOM_PRESET_ID, fixed.presetId)
        assertEquals(0f, fixed.preampDb)
        assertEquals(EQUALIZER_BAND_COUNT, fixed.bandGainsDb.size)
        assertEquals(listOf(12f, -12f, 0f), fixed.bandGainsDb.take(3))
        assertTrue(fixed.bandGainsDb.drop(3).all { it == 0f })
    }

    @Test
    fun editingABandOrThePreampMakesTheCurveCustom() {
        val rock = EqualizerSettings(enabled = true).withPreset(EqualizerPreset.Rock)
        assertEquals("rock", rock.presetId)
        val edited = rock.withBandGain(4, 3f)
        assertEquals(EQUALIZER_CUSTOM_PRESET_ID, edited.presetId)
        assertEquals(3f, edited.bandGainsDb[4])
        // The preamp is a level trim, not part of a preset.
        assertEquals("rock", rock.withPreamp(-1f).presetId)
        assertEquals(EQUALIZER_PREAMP_RANGE.endInclusive, rock.withPreamp(12f).preampDb)
        assertEquals(rock, rock.withBandGain(EQUALIZER_BAND_COUNT, 3f))
    }

    @Test
    fun savedPresetsKeepTheBandsAndCanBeSelectedAndDeleted() {
        val edited = EqualizerSettings(enabled = true).withPreamp(-2f).withBandGain(0, 4f)
        val saved = assertNotNull(edited.withNewSavedPreset("user:a1", "  Car stereo  "))
        assertEquals("user:a1", saved.presetId)
        assertEquals("Car stereo", saved.savedPresets.single().name)
        assertEquals(edited.bandGainsDb, saved.savedPresets.single().bandGainsDb)

        // Picking another preset and back restores the saved bands; the preamp is untouched.
        val back = saved.withPreset(EqualizerPreset.Rock).withSavedPreset("user:a1")
        assertEquals(edited.bandGainsDb, back.bandGainsDb)
        assertEquals(-2f, back.preampDb)
        assertEquals("user:a1", back.normalized().presetId)

        // Deleting the selected preset keeps the sound, as a custom curve.
        val deleted = back.withoutSavedPreset("user:a1")
        assertEquals(EQUALIZER_CUSTOM_PRESET_ID, deleted.presetId)
        assertEquals(edited.bandGainsDb, deleted.bandGainsDb)
        assertTrue(deleted.savedPresets.isEmpty())
    }

    @Test
    fun savingNeedsANameAndRespectsTheLimit() {
        assertNull(EqualizerSettings().withNewSavedPreset("user:a", "   "))
        val full = EqualizerSettings(savedPresets = List(EQUALIZER_MAX_SAVED_PRESETS) {
            SavedEqualizerPreset("user:$it", "P$it", List(EQUALIZER_BAND_COUNT) { 0f })
        })
        assertNull(full.withNewSavedPreset("user:new", "One more"))
        val longName = assertNotNull(EqualizerSettings().withNewSavedPreset("user:b", "x".repeat(100)))
        assertEquals(EQUALIZER_PRESET_NAME_MAX_LENGTH, longName.savedPresets.single().name.length)
    }

    @Test
    fun normalizedRepairsSavedPresets() {
        val stored = EqualizerSettings(
            presetId = "user:gone",
            savedPresets = listOf(
                SavedEqualizerPreset("user:ok", "Fine", listOf(30f)),
                SavedEqualizerPreset("user:ok", "Duplicate", emptyList()),
                SavedEqualizerPreset("flat", "Hijacks a built-in id", emptyList()),
                SavedEqualizerPreset("user:blank", "  ", emptyList())))
        val fixed = stored.normalized()
        assertEquals(listOf("user:ok"), fixed.savedPresets.map { it.id })
        assertEquals(12f, fixed.savedPresets.single().bandGainsDb.first())
        assertEquals(EQUALIZER_BAND_COUNT, fixed.savedPresets.single().bandGainsDb.size)
        assertEquals(EQUALIZER_CUSTOM_PRESET_ID, fixed.presetId)
    }

    @Test
    fun activeCurveIsNullWhenOffOrFlat() {
        assertNull(EqualizerSettings(enabled = false).withPreset(EqualizerPreset.Rock).activeCurve())
        assertNull(EqualizerSettings(enabled = true).activeCurve())
        val curve = assertNotNull(EqualizerSettings(enabled = true).withPreset(EqualizerPreset.BassBoost).activeCurve())
        assertEquals(0f, curve.preampDb)
        assertEquals(EqualizerPreset.BassBoost.bandGainsDb, curve.bandGainsDb)
    }

    @Test
    fun dspBypassesWithoutACurve() {
        val dsp = EqualizerDsp(sampleRate = 48_000, channelCount = 2)
        dsp.setCurve(null)
        assertTrue(dsp.isBypassed)
        assertEquals(0.25f, dsp.process(0.25f, 0))
    }

    @Test
    fun boostedBandRaisesItsFrequencyAndLeavesFarOnesAlone() {
        val gains = List(EQUALIZER_BAND_COUNT) { if (it == 5) 6f else 0f } // 1 kHz
        val curve = EqualizerCurve(preampDb = 0f, bandGainsDb = gains)
        assertEquals(6.0, gainDbAt(1_000.0, curve), 0.5)
        assertEquals(0.0, gainDbAt(60.0, curve), 0.5)
        assertEquals(0.0, gainDbAt(16_000.0, curve), 0.5)
    }

    @Test
    fun preampScalesEverything() {
        val curve = EqualizerCurve(preampDb = -6f, bandGainsDb = List(EQUALIZER_BAND_COUNT) { 0f })
        assertEquals(-6.0, gainDbAt(440.0, curve), 0.2)
    }

    @Test
    fun everyPresetStaysStableAtCommonSampleRates() {
        listOf(22_050, 44_100, 48_000).forEach { rate ->
            EqualizerPreset.entries.forEach { preset ->
                val dsp = EqualizerDsp(rate, 1)
                dsp.setCurve(EqualizerCurve(0f, preset.bandGainsDb))
                for (i in 0 until rate) {
                    // Full-scale white-ish input: a sum of tones plus an impulse.
                    val x = if (i == 0) 1f else (0.5 * sin(2 * PI * 97.0 * i / rate) + 0.4 * sin(2 * PI * 7_919.0 * i / rate)).toFloat()
                    val y = dsp.process(x, 0)
                    assertTrue(y.isFinite() && abs(y) <= 1f, "${preset.id} at $rate Hz")
                }
            }
        }
    }

    @Test
    fun presetsKeepUntouchedBandsAtTheLevelOfTheEqualizerOff() {
        // Choosing a preset must not make the whole track quieter (it used to carry -5 dB).
        val bassBoost = assertNotNull(EqualizerSettings(enabled = true).withPreset(EqualizerPreset.BassBoost).activeCurve())
        assertEquals(0.0, gainDbAt(4_000.0, bassBoost), 0.5)
        assertTrue(gainDbAt(62.5, bassBoost) > 4.0)
    }

    @Test
    fun libVlcGetsItsUnityOffset() {
        // libVLC's filter runs the dry signal at -12 dB and expects +12 dB preamp for unity.
        assertEquals(12f, EqualizerCurve(0f, List(EQUALIZER_BAND_COUNT) { 0f }).libVlcPreampDb)
        assertEquals(20f, EqualizerCurve(EQUALIZER_PREAMP_RANGE.endInclusive, List(EQUALIZER_BAND_COUNT) { 0f }).libVlcPreampDb)
    }

    @Test
    fun loudPeaksAreLimitedSmoothlyAndQuietOnesUntouched() {
        val boost = EqualizerCurve(preampDb = 8f, bandGainsDb = List(EQUALIZER_BAND_COUNT) { 0f })
        val dsp = EqualizerDsp(48_000, 1)
        dsp.setCurve(boost)
        assertEquals(0.1f * 2.5119f, dsp.process(0.1f, 0), 1e-3f) // +8 dB, below the knee
        val slightlyOver = dsp.process(0.4f, 0) // 1.005 before limiting
        assertTrue(slightlyOver > 0.9f && slightlyOver < 1f, "limited to $slightlyOver")
        val loud = dsp.process(0.9f, 0) // 2.26 before limiting
        assertTrue(loud > 0.9f && loud <= 1f, "limited to $loud")
    }

    @Test
    fun gainLabelsAreSignedWithOneDecimal() {
        assertEquals("+3.5", formatGainDb(3.5f))
        assertEquals("-12.0", formatGainDb(-12f))
        assertEquals("0.0", formatGainDb(0f))
        assertEquals("0.0", formatGainDb(-0.01f))
    }

    /** Steady-state gain of [curve] for a sine at [frequency]: output/input RMS once the filters settle. */
    private fun gainDbAt(frequency: Double, curve: EqualizerCurve, sampleRate: Int = 48_000): Double {
        val dsp = EqualizerDsp(sampleRate, 1)
        dsp.setCurve(curve)
        var inPower = 0.0
        var outPower = 0.0
        val total = sampleRate // one second; the first half settles the filters
        for (i in 0 until total) {
            val x = (0.1 * sin(2 * PI * frequency * i / sampleRate)).toFloat()
            val y = dsp.process(x, 0)
            if (i >= total / 2) {
                inPower += x.toDouble() * x
                outPower += y.toDouble() * y
            }
        }
        return 10 * log10(outPower / inPower)
    }
}
