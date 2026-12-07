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

package org.spotube.spotube.core.audioplayer.analysis

import org.spotube.spotube.core.audioplayer.crossfade.MAX_TRACK_GAIN
import org.spotube.spotube.core.audioplayer.crossfade.libVlcVolumeFor
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NormalizationTest {
    @Test
    fun loudTracksAreCutToTheTarget() {
        assertEquals(-6.0, normalizationGainDb(-8.0, 0.5, -14.0), 1e-9)
        // A cut ignores the peak and stops at the most a track is lowered.
        assertEquals(-NORMALIZATION_MAX_CUT_DB, normalizationGainDb(10.0, 3.0, -23.0), 1e-9)
    }

    @Test
    fun quietTracksAreRaisedOnlyAsFarAsTheirPeakAllows() {
        assertEquals(6.0, normalizationGainDb(-20.0, -10.0, -14.0), 1e-9)
        assertEquals(3.0, normalizationGainDb(-20.0, -4.0, -14.0), 1e-9)
        assertEquals(0.0, normalizationGainDb(-20.0, 0.2, -14.0), 1e-9)
        assertEquals(NORMALIZATION_MAX_BOOST_DB, normalizationGainDb(-60.0, -40.0, -14.0), 1e-9)
    }

    @Test
    fun unmeasuredLoudnessMeansNoChange() {
        assertEquals(0.0, normalizationGainDb(null, null, -14.0))
        assertEquals(0.0, normalizationGainDb(Double.NEGATIVE_INFINITY, null, -14.0))
    }

    @Test
    fun theFallbackFollowsTheLibraryButNeverBoosts() {
        // Enough library history: follows the library median.
        assertEquals(-4.0, fallbackGainDb(listOf(-9.0, -10.0, -10.0, -12.0, -12.0), -14.0), 1e-9)
        assertEquals(0.0, fallbackGainDb(listOf(-30.0, -25.0, -24.0, -22.0, -20.0), -14.0), 1e-9)
        // Cold start (empty history): cuts by target - DEFAULT_UNMEASURED_LUFS instead of blasting at 0 dB.
        assertEquals(-14.0 - DEFAULT_UNMEASURED_LUFS, fallbackGainDb(emptyList(), -14.0), 1e-9)
        assertEquals(-23.0 - DEFAULT_UNMEASURED_LUFS, fallbackGainDb(emptyList(), -23.0), 1e-9)
        assertEquals(-11.0 - DEFAULT_UNMEASURED_LUFS, fallbackGainDb(emptyList(), -11.0), 1e-9)
    }

    @Test
    fun analysisKeyDerivedFromMediaUrl() {
        assertEquals("stream:abc123", analysisKeyForMediaUrl("http://127.0.0.1:41234/stream/abc123"))
        assertEquals("stream:abc123", analysisKeyForMediaUrl("http://127.0.0.1:41234/manifest/abc123?foo=1"))
        assertEquals("local:/music/song.flac", analysisKeyForMediaUrl("/music/song.flac"))
        assertEquals("local:content://media/external/audio/media/42", analysisKeyForMediaUrl("content://media/external/audio/media/42"))
        assertEquals(null, analysisKeyForMediaUrl(""))
    }

    @Test
    fun dbAndLibVlcVolumes() {
        assertEquals(1f, dbToGain(0.0), 1e-6f)
        assertTrue(abs(dbToGain(-6.0) - 0.501f) < 1e-3f)
        // libVLC plays volume v at v³: a track gain g with no fade must come out at amplitude g.
        val v = libVlcVolumeFor(1f, 0.5f)
        assertTrue(abs(v * v * v - 0.5f) < 1e-4f)
        assertEquals(libVlcVolumeFor(1f, MAX_TRACK_GAIN), libVlcVolumeFor(1f, 100f))
        assertEquals(0f, libVlcVolumeFor(0f, 2f))
    }
}
