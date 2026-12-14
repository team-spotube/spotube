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

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import co.touchlab.kermit.Logger
import org.spotube.spotube.core.audioplayer.crossfade.CROSSFADE_HAND_OVER_LEAD
import org.spotube.spotube.core.audioplayer.crossfade.CROSSFADE_PREPARE_LEAD
import org.spotube.spotube.core.audioplayer.crossfade.MAX_FOLLOWED_FADE
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.TrackGainSource
import org.spotube.spotube.modules.settings.UserSettingsSource
import kotlin.concurrent.Volatile
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Loudness normalization (Koin, created at start): turns [TrackAnalysisService]'s measurements
 * (and stored history in [TrackAnalysisRepository]) into a gain per track for the player.
 *
 * Previously-measured tracks resolve synchronously on sample 0 via [TrackAnalysisRepository.getIfLoaded].
 * Brand-new tracks start at [fallbackGainDb] (safe cut, never full-blast 0 dB) and smoothly ramp
 * to their exact measured gain once analysis completes.
 *
 * Only the device's own output is normalized: remote devices and Jam peers apply their own.
 */
class NormalizationService(
    private val audioPlayer: AudioPlayerInterface,
    analysis: TrackAnalysisService,
    private val repository: TrackAnalysisRepository,
    settings: UserSettingsSource,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)) {
    // Read by the players, Android's on its playback thread: swapped whole, never mutated.
    @Volatile
    private var gains: Map<String, Float> = emptyMap()

    /** Temporary interpolated gain while smoothly ramping a newly-measured current track. */
    @Volatile
    private var rampedGains: Map<String, Float> = emptyMap()

    @Volatile
    private var fallback = 1f

    @Volatile
    private var activeTargetLufs: Double? = null

    /**
     * Last track that started without a measurement and took [fallback], so when its analysis
     * arrives we can smoothly ramp it from that starting gain to the exact measured gain.
     */
    @Volatile
    private var unmeasuredStarted: Pair<String, Float>? = null

    private var rampJob: Job? = null

    private val source = TrackGainSource { url ->
        rampedGains[url]?.let { return@TrackGainSource it }
        gains[url]?.let { return@TrackGainSource it }
        val target = activeTargetLufs
        if (target != null) {
            val stored = analysisKeyForMediaUrl(url)?.let(repository::getIfLoaded)
            if (stored != null) {
                return@TrackGainSource dbToGain(normalizationGainDb(stored.integratedLufs, stored.samplePeakDb, target))
            }
        }
        val fb = fallback
        unmeasuredStarted = url to fb
        fb
    }

    private val log = Logger.withTag("NormalizationService")

    // For the log only: what each recent track was measured at.
    @Volatile
    private var measuredForLog: Map<String, AudioAnalysis> = emptyMap()

    init {
        // One line per track start, saying which gain the player took.
        scope.launch {
            combine(audioPlayer.currentMediaItemFlow, settings.userSettings.map { it.loudnessNormalization }) { item, mode -> item to mode }
                .distinctUntilChanged { a, b -> a.first?.url == b.first?.url && a.second == b.second }
                .collect { (item, mode) ->
                    if (item == null || mode.targetLufs == null) return@collect
                    val analysis = measuredForLog[item.url] ?: analysisKeyForMediaUrl(item.url)?.let(repository::getIfLoaded)
                    val gainDb = if (analysis != null) {
                        normalizationGainDb(analysis.integratedLufs, analysis.samplePeakDb, mode.targetLufs)
                    } else {
                        gainToDb(fallback)
                    }
                    log.i {
                        "Track gain ${item.title}: ${formatDb(gainDb)} (${mode.name.lowercase()}, " +
                            if (analysis != null) {
                                "measured ${analysis.integratedLufs?.let { formatDb(it).removeSuffix(" dB") } ?: "?"} LUFS, " +
                                    "peak ${analysis.samplePeakDb?.let(::formatDb) ?: "?"})"
                            } else {
                                "not measured yet: fallback, never a boost)"
                            }
                    }
                }
        }
        scope.launch {
            // Load stored analyses into memory before installing the gain source so the very first
            // track finds its stored measurement synchronously.
            repository.preload()
            // Tracks seen recently keep their measurement, so the current one still finds its gain.
            var measured: Map<String, AudioAnalysis> = emptyMap()
            var appliedTarget: Double? = null
            val mode = settings.userSettings.map { it.loudnessNormalization }.distinctUntilChanged()
            combine(mode, analysis.analyses) { m, a -> m to a }.collect { (mode, analyses) ->
                measured = (measured + analyses).entries.toList().takeLast(MAX_GAINS).associate { it.toPair() }
                measuredForLog = measured
                val target = mode.targetLufs
                if (target == null) {
                    cancelRamp()
                    activeTargetLufs = null
                    unmeasuredStarted = null
                    if (appliedTarget != null) audioPlayer.setTrackGainSource(null)
                    appliedTarget = null
                    return@collect
                }
                activeTargetLufs = target
                gains = measured.mapValues { (_, it) -> dbToGain(normalizationGainDb(it.integratedLufs, it.samplePeakDb, target)) }
                fallback = dbToGain(fallbackGainDb(repository.recentLoudness(), target))
                if (appliedTarget != target) {
                    cancelRamp()
                    unmeasuredStarted = null
                    audioPlayer.setTrackGainSource(source)
                    appliedTarget = target
                    return@collect
                }
                // If the currently playing track started unmeasured (at fallback) and its analysis
                // just arrived, smoothly ramp it to the measured gain instead of leaving it off.
                val currentUrl = audioPlayer.currentMediaItemFlow.value?.url ?: return@collect
                val started = unmeasuredStarted
                val measuredGain = gains[currentUrl]
                if (started != null && started.first == currentUrl && measuredGain != null) {
                    unmeasuredStarted = null
                    rampCurrentTrack(currentUrl, started.second, measuredGain, target)
                }
            }
        }
    }

    private fun cancelRamp() {
        rampJob?.cancel()
        rampJob = null
        rampedGains = emptyMap()
    }

    private fun rampCurrentTrack(url: String, fromGain: Float, toGain: Float, target: Double) {
        val duration = audioPlayer.durationFlow.value
        val position = audioPlayer.positionFlow.value
        // Don't adjust gain while a crossfade of this very track is being prepared or running:
        // the tail captured the track's gain when it was built, and the main player's volume is
        // re-sent on every ramp step, so changing it mid-fade jumps the outgoing track's loudness.
        // The whole span (the tail is opened CROSSFADE_PREPARE_LEAD before the fade window, which
        // may start MAX_FOLLOWED_FADE before the music ends, and the hand-over parks it seconds
        // ahead) is wider than the fade itself, hence the sum.
        if (duration > Duration.ZERO &&
            duration - position < CROSSFADE_PREPARE_LEAD + MAX_FOLLOWED_FADE + CROSSFADE_HAND_OVER_LEAD
        ) return

        val fromDb = gainToDb(fromGain)
        val toDb = gainToDb(toGain)
        if (!fromDb.isFinite() || !toDb.isFinite() ||
            abs(toDb - fromDb) <= RAMP_IMMEDIATE_THRESHOLD_DB ||
            audioPlayer.playerStateFlow.value != PlayerState.PLAYING
        ) {
            cancelRamp()
            audioPlayer.setTrackGainSource(source)
            return
        }

        cancelRamp()
        rampJob = scope.launch {
            try {
                for (step in 1..RAMP_STEPS) {
                    if (audioPlayer.currentMediaItemFlow.value?.url != url || activeTargetLufs != target) return@launch
                    val t = step.toDouble() / RAMP_STEPS
                    val stepGain = dbToGain(fromDb + (toDb - fromDb) * t)
                    rampedGains = mapOf(url to stepGain)
                    audioPlayer.setTrackGainSource(source)
                    delay(RAMP_STEP_DELAY)
                }
                if (audioPlayer.currentMediaItemFlow.value?.url == url && activeTargetLufs == target) {
                    rampedGains = emptyMap()
                    audioPlayer.setTrackGainSource(source)
                }
            } finally {
                rampedGains = emptyMap()
            }
        }
    }

    private companion object {
        const val MAX_GAINS = 64
        const val RAMP_STEPS = 16
        val RAMP_STEP_DELAY = 75.milliseconds
        /**
         * How far ahead of the music's end a crossfade can already be in motion: the tail is
         * prepared CROSSFADE_PREPARE_LEAD before the fade window (which the plan may start
         * MAX_FOLLOWED_FADE before the music ends) and, on the platform with the longest hand-over
         * lead, parked CROSSFADE_HAND_OVER_LEAD ahead of the crossing.
         */
        val RAMP_END_GUARD = CROSSFADE_PREPARE_LEAD + MAX_FOLLOWED_FADE + CROSSFADE_HAND_OVER_LEAD
        const val RAMP_IMMEDIATE_THRESHOLD_DB = 0.3
    }
}
