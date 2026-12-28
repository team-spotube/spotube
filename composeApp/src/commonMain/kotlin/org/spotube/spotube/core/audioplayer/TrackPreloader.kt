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

package org.spotube.spotube.core.audioplayer

import org.spotube.spotube.core.server.proxiedTrackId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.audioplayer.analysis.entriesByMediaUrl
import org.spotube.spotube.core.audioplayer.crossfade.naturalNextIndex
import org.spotube.spotube.core.di.injectLogger
import org.spotube.spotube.core.server.StreamingUrlRepository
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Lightweight, always-on stream URL pre-resolver for upcoming queue tracks.
 *
 * Unlike `TrackAnalysisService` (which downloads full audio files only when loudness normalization
 * or smart transitions + music caching are enabled), [TrackPreloader] only resolves upstream stream
 * URLs into [StreamingUrlRepository]'s in-memory cache (with single-flight deduplication and
 * multi-minute TTL). That way, when the current track finishes, the user hits Next, or
 * `CrossfadeService` opens the next track, its stream URL is already resolved in 0 ms.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TrackPreloader(
    private val audioPlayer: AudioPlayerInterface,
    private val queue: AudioPlayerQueue,
    private val resolveTrack: suspend (MetadataTrack) -> Unit,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val debounce: Duration = DEFAULT_DEBOUNCE,
    private val lookaheadCount: Int = DEFAULT_LOOKAHEAD_COUNT
) : KoinComponent {

    constructor(
        audioPlayer: AudioPlayerInterface,
        queue: AudioPlayerQueue,
        streamingUrlRepository: StreamingUrlRepository,
    ) : this(
        audioPlayer = audioPlayer,
        queue = queue,
        resolveTrack = { track -> streamingUrlRepository.resolveStreamInfo(track) }
    )

    private val logger by injectLogger<TrackPreloader>()
    private var warmJob: Job? = null

    init {
        scope.launch {
            combine(
                audioPlayer.currentMediaItemFlow,
                audioPlayer.playlistFlow,
                audioPlayer.loopStateFlow,
                queue.queueFlow
            ) { current, playlist, loopState, entries ->
                upcomingStreamingTracks(current, playlist, loopState, entries, lookaheadCount)
            }
                .distinctUntilChanged { a, b -> a.map { it.id } == b.map { it.id } }
                .collectLatest { upcoming ->
                    if (upcoming.isEmpty()) return@collectLatest
                    if (debounce > Duration.ZERO) delay(debounce)
                    for (track in upcoming) {
                        try {
                            logger.d { "Pre-resolving stream URL for upcoming track '${track.title}' (${track.id})" }
                            resolveTrack(track)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            logger.d { "Pre-resolve skipped for ${track.id}: ${e.message}" }
                        }
                    }
                }
        }
    }

    /**
     * Speculatively resolves [track]'s stream URL right away (e.g. the instant the user taps Play
     * on a playlist or track, in parallel with loading the queue).
     */
    fun warmTrack(track: MetadataTrack) {
        warmJob?.cancel()
        warmJob = scope.launch {
            try {
                logger.d { "Warming stream URL for '${track.title}' (${track.id})" }
                resolveTrack(track)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logger.d { "Warm resolve skipped for ${track.id}: ${e.message}" }
            }
        }
    }

    companion object {
        val DEFAULT_DEBOUNCE: Duration = 400.milliseconds
        const val DEFAULT_LOOKAHEAD_COUNT: Int = 2
    }
}

/**
 * Computes up to [count] distinct upcoming [MetadataTrack]s after [current] in [playlist],
 * honouring [loopState] via [naturalNextIndex]. Local tracks are skipped (they need no stream
 * URL resolution).
 */
internal fun upcomingStreamingTracks(
    current: MediaItem?,
    playlist: List<MediaItem>,
    loopState: LoopState,
    entries: List<QueueEntry>,
    count: Int
): List<MetadataTrack> {
    if (current == null || playlist.isEmpty() || count <= 0) return emptyList()
    if (loopState == LoopState.ONE) return emptyList()

    val entryByUrl = entriesByMediaUrl(playlist, entries)
    val seenUrls = mutableSetOf(current.url)
    val result = mutableListOf<MetadataTrack>()
    var cursor: MediaItem = current

    // Walk at most playlist.size steps so we never loop forever when LoopState.ALL is active.
    repeat(playlist.size) {
        if (result.size >= count) return result
        val nextIdx = naturalNextIndex(playlist, cursor, loopState) ?: return result
        val nextMedia = playlist.getOrNull(nextIdx) ?: return result
        if (!seenUrls.add(nextMedia.url)) return result
        cursor = nextMedia

        val entry = entryByUrl[nextMedia.url]
            ?: entries.firstOrNull { it is QueueEntry.StreamingTrack && proxiedTrackId(nextMedia.url) == it.track.id }
        if (entry is QueueEntry.StreamingTrack) {
            result.add(entry.track)
        }
    }
    return result
}
