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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import co.touchlab.kermit.Logger
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.TrackGainSource
import org.spotube.spotube.modules.settings.UserSettingsSource
import kotlin.concurrent.Volatile

/**
 * Loudness normalization (Koin, created at start): turns [TrackAnalysisService]'s measurements into
 * a gain per track for the player, which takes it as each track starts (never mid-track, so a
 * measurement arriving late doesn't jump the volume). Tracks not measured yet get the gain this
 * user's music usually needs ([fallbackGainDb]).
 *
 * Only the device's own output is normalized: remote devices and Jam peers apply their own.
 */
class NormalizationService(
    private val audioPlayer: AudioPlayerInterface,
    analysis: TrackAnalysisService,
    private val repository: TrackAnalysisRepository,
    settings: UserSettingsSource,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)) {
    // Read by the players, Android's on its playback thread: swapped whole, never mutated.
    @Volatile
    private var gains: Map<String, Float> = emptyMap()

    @Volatile
    private var fallback = 1f

    private val source = TrackGainSource { url -> gains[url] ?: fallback }

    private val log = Logger.withTag("NormalizationService")

    // For the log only: what each recent track was measured at.
    @Volatile
    private var measuredForLog: Map<String, AudioAnalysis> = emptyMap()

    init {
        // One line per track start, saying which gain the player took (it's read once, when a track starts).
        scope.launch {
            combine(audioPlayer.currentMediaItemFlow, settings.userSettings.map { it.loudnessNormalization }) { item, mode -> item to mode }
                .distinctUntilChanged { a, b -> a.first?.url == b.first?.url && a.second == b.second }
                .collect { (item, mode) ->
                    if (item == null || mode.targetLufs == null) return@collect
                    val gainDb = gainToDb(source.gainFor(item.url))
                    val analysis = measuredForLog[item.url]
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
            // Tracks seen recently keep their measurement, so the current one still finds its gain.
            var measured: Map<String, AudioAnalysis> = emptyMap()
            var appliedTarget: Double? = null
            val mode = settings.userSettings.map { it.loudnessNormalization }.distinctUntilChanged()
            combine(mode, analysis.analyses) { m, a -> m to a }.collect { (mode, analyses) ->
                measured = (measured + analyses).entries.toList().takeLast(MAX_GAINS).associate { it.toPair() }
                measuredForLog = measured
                val target = mode.targetLufs
                if (target == null) {
                    if (appliedTarget != null) audioPlayer.setTrackGainSource(null)
                    appliedTarget = null
                    return@collect
                }
                gains = measured.mapValues { (_, it) -> dbToGain(normalizationGainDb(it.integratedLufs, it.samplePeakDb, target)) }
                fallback = dbToGain(fallbackGainDb(repository.recentLoudness(), target))
                // A new target is heard on the current track at once; new measurements only from the next track.
                if (appliedTarget != target) {
                    audioPlayer.setTrackGainSource(source)
                    appliedTarget = target
                }
            }
        }
    }

    private companion object {
        const val MAX_GAINS = 64
    }
}
