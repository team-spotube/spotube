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

import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.audioplayer.MediaItem
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.server.wholeFileRangeRequest
import org.spotube.spotube.core.server.wholeFileRangeTotal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class TrackAnalysisTargetsTest {
    private fun track(id: String) = MetadataTrack(
        id = id,
        title = "Track $id",
        durationMs = 200_000,
        trackNumber = 1,
        discNumber = 1,
        artists = emptyList(),
        album = null,
        thumbnails = null,
        explicit = false,
        popularity = null,
        isrcCode = null,
        externalUri = null)

    private fun item(title: String, url: String) =
        MediaItem(title = title, artist = "", album = "", duration = 3.minutes, coverURL = "", url = url)

    @Test
    fun streamedEntriesAreFoundByThePlayersUrl() {
        // Streamed tracks are queued with an empty url; only the player knows the proxy url.
        val entries = listOf(QueueEntry.StreamingTrack(track("a"), url = ""), QueueEntry.StreamingTrack(track("b"), url = ""))
        val playlist = listOf(item("Track a", "http://127.0.0.1/stream/a"), item("Track b", "http://127.0.0.1/stream/b"))
        val byUrl = entriesByMediaUrl(playlist, entries)
        assertEquals("a", (byUrl["http://127.0.0.1/stream/a"] as QueueEntry.StreamingTrack).track.id)
        assertEquals("b", (byUrl["http://127.0.0.1/stream/b"] as QueueEntry.StreamingTrack).track.id)
    }

    @Test
    fun outOfStepQueuesPairNothingWrong() {
        val entries = listOf(QueueEntry.StreamingTrack(track("b"), url = ""), QueueEntry.StreamingTrack(track("a"), url = ""))
        val playlist = listOf(item("Track a", "u/a"), item("Track b", "u/b"))
        assertTrue(entriesByMediaUrl(playlist, entries).isEmpty())
        assertTrue(entriesByMediaUrl(playlist, entries.take(1)).isEmpty())
    }

    @Test
    fun wholeFileRangesAreCacheable() {
        assertEquals(6482354L, wholeFileRangeTotal("bytes 0-6482353/6482354"))
        assertNull(wholeFileRangeTotal("bytes 0-1000/6482354"))
        assertNull(wholeFileRangeTotal("bytes 100-6482353/6482354"))
        assertNull(wholeFileRangeTotal("bytes 0-6482353/*"))
        assertNull(wholeFileRangeTotal(null))
    }

    @Test
    fun onlyRequestsFromTheFirstByteWaitForTheCache() {
        assertTrue(wholeFileRangeRequest("bytes=0-"))
        assertTrue(wholeFileRangeRequest("bytes=0-1000"))
        assertTrue(!wholeFileRangeRequest("bytes=3235840-"))
        assertTrue(!wholeFileRangeRequest("bytes=10-20"))
    }

    @Test
    fun restoredPositionDoesNotPrefetchWhilePlaybackIsPaused() {
        assertTrue(!shouldPrefetchNext(PlayerState.PAUSED, 2.minutes, 3.minutes))
        assertTrue(!shouldPrefetchNext(PlayerState.IDLE, 2.minutes, 3.minutes))
        assertTrue(!shouldPrefetchNext(PlayerState.BUFFERING, 2.minutes, 3.minutes))
        assertTrue(!shouldPrefetchNext(PlayerState.PLAYING, 4.seconds, 3.minutes))
        assertTrue(shouldPrefetchNext(PlayerState.PLAYING, 5.seconds, 3.minutes))
        assertTrue(shouldPrefetchNext(PlayerState.PLAYING, 2.minutes, 3.minutes))
    }
}

class TransitionLogTest {
    @Test
    fun logFormatting() {
        assertEquals("5:42.3", org.spotube.spotube.core.audioplayer.crossfade.formatPlaybackTime(342_300.milliseconds))
        assertEquals("0:00.3", org.spotube.spotube.core.audioplayer.crossfade.formatPlaybackTime(300.milliseconds))
        assertEquals("-4.1 dB", formatDb(-4.12))
        assertEquals("+0.0 dB", formatDb(0.0))
        assertEquals("+6.0 dB", formatDb(gainToDb(dbToGain(6.0))))
    }

    @Test
    fun smartPlanIsDescribed() {
        val plan = org.spotube.spotube.core.audioplayer.crossfade.TransitionPlan(
            handOverAt = 340.seconds, fadeOutFrom = 340.3.seconds, end = 352.3.seconds, fadeIn = 6.seconds, fadeInFrom = 300.milliseconds)
        val line = org.spotube.spotube.core.audioplayer.crossfade.describeTransition(
            plan, duration = 357.seconds, fade = 6.seconds, smart = true, currentMeasured = true, nextMeasured = true)
        assertTrue("follows the track's own fade-out" in line, line)
        assertTrue("trailing silence" in line, line)
        assertTrue("leading silence skipped" in line, line)
        assertTrue("[smart: this track measured, next measured]" in line, line)
    }
}
