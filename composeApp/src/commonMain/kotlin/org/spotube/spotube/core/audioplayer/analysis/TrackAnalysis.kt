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

import kotlinx.serialization.Serializable
import org.spotube.spotube.core.audioplayer.MediaItem
import org.spotube.spotube.core.audioplayer.QueueEntry
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * What the Rust analyser (`audio_analysis.rs`) measured in one track's audio: its loudness, its
 * peak, where the music starts and ends (silence trimmed) and where its own fade-out starts.
 */
@Serializable
data class AudioAnalysis(
    val durationMs: Long,
    /** Integrated loudness (EBU R128, LUFS); null for silence. */
    val integratedLufs: Double?,
    /** Highest sample peak, dBFS (lossy codecs can overshoot 0); null for silence. */
    val samplePeakDb: Double?,
    val musicStartMs: Long,
    val musicEndMs: Long,
    val fadeOutStartMs: Long?) {
    val musicStart: Duration get() = musicStartMs.milliseconds
    val musicEnd: Duration get() = musicEndMs.milliseconds
    val fadeOutStart: Duration? get() = fadeOutStartMs?.milliseconds
}

/**
 * Bump when the analyser's results change meaning, so stored ones are measured again. Results
 * from another version are ignored.
 */
const val TRACK_ANALYSIS_VERSION = 2

/**
 * The key an entry's analysis is stored under: the streamed track's id (its audio can change when
 * the user picks another source, which [AnalysisRecord.sizeBytes] catches), or the local file.
 */
fun QueueEntry.analysisKey(): String = when (this) {
    is QueueEntry.StreamingTrack -> "stream:${track.id}"
    is QueueEntry.LocalTrack -> "local:$url"
}

/** Album identity for gapless playback: two tracks of the same album play back to back. */
fun QueueEntry.albumKey(): String? = when (this) {
    is QueueEntry.StreamingTrack -> track.album?.id?.takeIf { it.isNotBlank() }?.let { "stream:$it" }
    is QueueEntry.LocalTrack -> album?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let { "local:$it" }
}

/** One stored analysis: [sizeBytes] is the analysed file's size, to notice a replaced file. */
@Serializable
data class AnalysisRecord(
    val version: Int,
    val sizeBytes: Long,
    val analysis: AudioAnalysis,
    /** When it was measured (epoch ms); the oldest go first when the store is full. */
    val analysedAtMs: Long)

/** Loudness normalization targets. */
@Serializable
enum class LoudnessNormalization(val targetLufs: Double?) {
    OFF(null),
    QUIET(-23.0),
    NORMAL(-14.0),
    LOUD(-11.0),
}

/** Highest sample peak a boost may raise a track to (dBFS): headroom for codec overshoot. */
const val NORMALIZATION_PEAK_CEILING_DB = -1.0

/** Most a quiet track is raised (dB), however quiet it is. */
const val NORMALIZATION_MAX_BOOST_DB = 12.0

/** Most a loud track is lowered (dB). */
const val NORMALIZATION_MAX_CUT_DB = 24.0

/**
 * The gain (dB) that brings a track measured at [integratedLufs] with [samplePeakDb] to [targetLufs]:
 * a cut is never limited by the peak, a boost stops at [NORMALIZATION_PEAK_CEILING_DB].
 */
fun normalizationGainDb(integratedLufs: Double?, samplePeakDb: Double?, targetLufs: Double): Double {
    if (integratedLufs == null || !integratedLufs.isFinite()) return 0.0
    val wanted = (targetLufs - integratedLufs).coerceIn(-NORMALIZATION_MAX_CUT_DB, NORMALIZATION_MAX_BOOST_DB)
    if (wanted <= 0.0) return wanted
    val headroom = samplePeakDb?.takeIf { it.isFinite() }?.let { NORMALIZATION_PEAK_CEILING_DB - it } ?: 0.0
    return min(wanted, headroom.coerceAtLeast(0.0))
}

/** dB to a linear amplitude factor. */
fun dbToGain(db: Double): Float = 10.0.pow(db / 20.0).toFloat()

fun gainToDb(gain: Float): Double = if (gain <= 0f) Double.NEGATIVE_INFINITY else 20.0 * log10(gain.toDouble())

/** `-4.1 dB`-style, one decimal with a sign, for logs. */
fun formatDb(db: Double): String {
    if (!db.isFinite()) return if (db < 0) "-inf dB" else "n/a"
    val tenths = (db * 10).roundToLong()
    val sign = if (tenths < 0) "-" else "+"
    val abs = kotlin.math.abs(tenths)
    return "$sign${abs / 10}.${abs % 10} dB"
}

/**
 * Assumed loudness (LUFS) for an unmeasured track when the user has too few stored analyses to
 * know their library yet. Commercial streaming tracks average around -9 LUFS, so starting there
 * keeps unmeasured tracks close to the target instead of playing at full 0 dB blast.
 */
const val DEFAULT_UNMEASURED_LUFS = -9.0

/** Minimum stored analyses before the library median completely replaces [DEFAULT_UNMEASURED_LUFS]. */
private const val MIN_RECENT_FOR_MEDIAN = 5

/**
 * The gain for a track nobody has measured yet: the median of [recentLufs] (padded with
 * [DEFAULT_UNMEASURED_LUFS] while the history is sparse) brought to [targetLufs], so unmeasured
 * tracks don't jump out loudly on cold start. Never a boost: the peak is unknown.
 */
fun fallbackGainDb(recentLufs: List<Double>, targetLufs: Double): Double {
    val finite = recentLufs.filter { it.isFinite() }
    val values = if (finite.size >= MIN_RECENT_FOR_MEDIAN) {
        finite.sorted()
    } else {
        (finite + List(MIN_RECENT_FOR_MEDIAN - finite.size) { DEFAULT_UNMEASURED_LUFS }).sorted()
    }
    val median = values[values.size / 2]
    return (targetLufs - median).coerceIn(-NORMALIZATION_MAX_CUT_DB, 0.0)
}

/**
 * Derives the [QueueEntry.analysisKey] directly from a player [MediaItem.url], so stored analyses
 * can be looked up synchronously when a track starts without waiting for queue flows to settle.
 */
fun analysisKeyForMediaUrl(url: String): String? {
    if (url.isBlank()) return null
    val withoutQuery = url.substringBefore('?').substringBefore('#')
    if (withoutQuery.startsWith("http://127.0.0.1:") || withoutQuery.startsWith("http://localhost:")) {
        val afterHost = withoutQuery.substringAfter("://").substringAfter('/', missingDelimiterValue = "")
        val trackId = when {
            afterHost.startsWith("stream/") -> afterHost.removePrefix("stream/")
            afterHost.startsWith("manifest/") -> afterHost.removePrefix("manifest/")
            else -> null
        }?.takeIf { it.isNotBlank() && '/' !in it }
        if (trackId != null) return "stream:$trackId"
    }
    return "local:$url"
}

/**
 * The queue entry behind each player url. Streamed entries don't carry the url the player plays
 * (they're queued with an empty one, the proxy url is made when they're loaded), so the player's
 * playlist and the queue are paired by position. The queue is derived from that playlist; while
 * the two are momentarily out of step, pairs whose titles differ are left out.
 */
fun entriesByMediaUrl(playlist: List<MediaItem>, entries: List<QueueEntry>): Map<String, QueueEntry> {
    if (playlist.size != entries.size) return emptyMap()
    return buildMap {
        playlist.forEachIndexed { index, item ->
            val entry = entries[index]
            val title = when (entry) {
                is QueueEntry.StreamingTrack -> entry.track.title
                is QueueEntry.LocalTrack -> entry.name
            }
            if (title == item.title) put(item.url, entry)
        }
    }
}
