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

import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.size
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.discard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.plugin_interfaces.plugin_apis.audio.StreamProtocol
import org.spotube.spotube.core.audioplayer.crossfade.TransitionHints
import org.spotube.spotube.core.audioplayer.crossfade.naturalNextIndex
import org.spotube.spotube.core.di.injectLogger
import org.spotube.spotube.core.network.HttpClientFactory
import org.spotube.spotube.core.server.CacheManager
import org.spotube.spotube.modules.settings.UserSettingsSource
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Measures the tracks playback is about to need (Koin, created at start): the current one and
 * the one after it. Loudness normalization and smart transitions read the results from [analyses].
 *
 * Streamed tracks are measured from the music cache once their audio is stored. The next one is
 * fetched through the stream proxy [PREFETCH_LEAD] before the current track ends, which stores it
 * in the cache, so the player later plays it from there and nothing is downloaded twice. Without
 * the music cache only local files are measured.
 *
 * Nothing runs unless normalization or smart transitions are on. Analyses are stored
 * ([TrackAnalysisRepository]), so each track is decoded once.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TrackAnalysisService(
    private val audioPlayer: AudioPlayerInterface,
    private val queue: AudioPlayerQueue,
    private val settings: UserSettingsSource,
    private val repository: TrackAnalysisRepository,
    private val cacheManager: CacheManager,
    private val httpClients: HttpClientFactory,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val measure: (String) -> MeasuredAudio = ::measureAudio,
    /** One analysis at a time: decoding is CPU-heavy, and only the next track is urgent. */
    private val analysisDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)) : KoinComponent, TransitionHints {
    private val log by injectLogger<TrackAnalysisService>()

    private val _analyses = MutableStateFlow<Map<String, AudioAnalysis>>(emptyMap())

    /** Analyses of the current and next tracks (and a few before), by player url. */
    val analyses: StateFlow<Map<String, AudioAnalysis>> = _analyses.asStateFlow()

    private val work = Mutex()

    /** Keys that failed (unsupported format...): not tried again this session. */
    private val failed = mutableSetOf<String>()
    private var prefetch: Pair<String, Job>? = null

    init {
        val enabled = settings.userSettings
            .map { it.loudnessNormalization != LoudnessNormalization.OFF || it.smartTransitions }
            .distinctUntilChanged()
        scope.launch {
            enabled.flatMapLatest { on ->
                if (!on) return@flatMapLatest emptyFlow()
                // Which tracks matter, and whether the next one is due to be fetched.
                val targets = combine(
                    audioPlayer.currentMediaItemFlow, audioPlayer.playlistFlow, audioPlayer.loopStateFlow, queue.queueFlow
                ) { current, playlist, loop, entries ->
                    val byUrl = entriesByMediaUrl(playlist, entries)
                    val next = naturalNextIndex(playlist, current, loop)?.let { playlist.getOrNull(it) }
                    fun target(url: String?) = url?.let { u -> byUrl[u]?.let { Target(u, it) } }
                    target(current?.url) to target(next?.url)
                }.distinctUntilChanged()
                val shouldPrefetchNext = combine(
                    audioPlayer.playerStateFlow, audioPlayer.positionFlow, audioPlayer.durationFlow
                ) { playerState, position, duration ->
                    shouldPrefetchNext(playerState, position, duration)
                }.distinctUntilChanged()
                // A newly cached track may be one we wait for.
                val cached = cacheManager.committed.map { }.onStart { emit(Unit) }
                combine(targets, shouldPrefetchNext, cached) { (current, next), prefetchNext, _ -> Triple(current, next, prefetchNext) }
            }.collect { (current, next, prefetchNext) ->
                try {
                    refresh(current, next, prefetchNext)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    log.w(e) { "Track analysis failed" }
                }
            }
        }
    }

    /** A queue entry and the url the player plays it from (the entry's own url is empty for streams). */
    private data class Target(val url: String, val entry: QueueEntry)

    private suspend fun refresh(current: Target?, next: Target?, nearEnd: Boolean) = work.withLock {
        val wanted = listOfNotNull(current, next)
        // Keep what the player may still be on; drop the rest.
        _analyses.value = _analyses.value.filterKeys { url -> wanted.any { it.url == url } }
        if (current != null) ensure(current, fetch = false)
        if (next != null) ensure(next, fetch = nearEnd)
        // A prefetch for a track that is no longer next is stopped (the proxy drops the partial file),
        // and one that already finished or failed is forgotten: [startPrefetch] skips a running
        // prefetch of the same url, and a finished job left here would block it forever.
        val running = prefetch
        if (running != null && (running.first != next?.url || !running.second.isActive)) {
            if (running.second.isActive) running.second.cancel()
            prefetch = null
        }
    }

    /** Publishes [entry]'s analysis, measuring it if its audio is on the device; [fetch]es it if allowed. */
    private suspend fun ensure(target: Target, fetch: Boolean) {
        val (url, entry) = target
        if (url in _analyses.value) return
        val key = entry.analysisKey()
        if (key in failed) return
        val location = when (entry) {
            // The file's size guards the stored analysis: a file replaced at the same path must
            // be measured again, not play with the previous file's loudness and music end. It is
            // null only when the size can't be read (a missing file, or no permission), which is
            // the best that can be done for it.
            is QueueEntry.LocalTrack -> entry.url to localAudioFileSize(entry.url)
            is QueueEntry.StreamingTrack -> cacheManager.findCachedEntry(entry.track.id)
                ?.let { (path, cacheEntry) -> path.toString() to cacheEntry.sizeBytes }
        }
        if (location == null) {
            if (fetch && entry is QueueEntry.StreamingTrack) startPrefetch(url, entry)
            return
        }
        val (path, size) = location
        val stored = repository.get(key, size)
        if (stored != null) {
            publish(url, stored)
            return
        }
        val measured = try {
            withContext(analysisDispatcher) { measure(path) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Throwable: a native library that failed to load must not stop the service either.
            log.d { "Not analysing $url: ${e.message}" }
            failed += key
            return
        }
        repository.put(key, size ?: measured.sizeBytes, measured.analysis)
        log.d { "Analysed $url: ${measured.analysis}" }
        publish(url, measured.analysis)
    }

    override fun analysis(url: String): AudioAnalysis? = _analyses.value[url]

    /**
     * The size of a local track's file, so a file replaced at the same path is measured again
     * instead of trusting the previous one's measurements. Null when it can't be read (the file
     * is gone, or its folder isn't accessible), which leaves the stored analysis unguarded.
     */
    private fun localAudioFileSize(path: String): Long? = runCatching {
        PlatformFile(path).size().takeIf { it >= 0 }
    }.getOrNull()

    override fun sameAlbum(a: String, b: String): Boolean {
        val entries = entriesByMediaUrl(audioPlayer.playlistFlow.value, queue.queueFlow.value)
        val albumA = entries[a]?.albumKey() ?: return false
        return albumA == entries[b]?.albumKey()
    }

    private fun publish(url: String, analysis: AudioAnalysis) {
        _analyses.value = _analyses.value + (url to analysis)
    }

    /** Downloads [entry] through the stream proxy, which stores it in the music cache. */
    private fun startPrefetch(url: String, entry: QueueEntry.StreamingTrack) {
        if (!settings.userSettings.value.enableMusicCaching || entry.protocol != StreamProtocol.PROGRESSIVE) return
        // Only a *running* prefetch of the same url is a reason to do nothing: a finished or
        // failed one must not block prefetching that track again later in the session.
        if (prefetch?.first == url && prefetch?.second?.isActive == true) return
        prefetch?.second?.cancel()
        log.d { "Prefetching $url" }
        prefetch = url to scope.launch {
            try {
                httpClients.default.prepareGet(url).execute { it.bodyAsChannel().discard() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.d { "Prefetch of $url failed: ${e.message}" }
            }
        }
    }

    companion object {
        /** Start prefetching the next track once the current one has played this long (skips don't waste bandwidth). */
        val PREFETCH_AFTER_START: Duration = 5.seconds

        /** Also prefetch when within this distance of the end, for very short tracks. */
        val PREFETCH_LEAD: Duration = 90.seconds
    }
}

/** A restored, paused queue must not download the next track just because its saved position is past the lead. */
internal fun shouldPrefetchNext(state: PlayerState, position: Duration, duration: Duration): Boolean =
    state == PlayerState.PLAYING &&
        (position >= TrackAnalysisService.PREFETCH_AFTER_START ||
            (duration > Duration.ZERO && duration - position <= TrackAnalysisService.PREFETCH_LEAD))
