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

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import org.spotube.plugin_interfaces.plugin_apis.audio.StreamProtocol
import org.spotube.spotube.core.di.injectLogger
import org.spotube.spotube.core.diagnostics.Breadcrumbs
import org.spotube.spotube.core.playback.ChainedLazyQueuePager
import org.spotube.spotube.core.playback.LazyQueuePager
import org.spotube.spotube.core.playback.LazyQueueProgress
import org.spotube.spotube.core.playback.PreloadedLazyQueuePager
import org.spotube.spotube.core.server.ProxyPort
import org.spotube.spotube.core.server.proxiedTrackId
import org.spotube.spotube.core.server.proxyTrackUrl
import org.spotube.spotube.modules.blacklist.BlacklistRepository
import org.spotube.spotube.modules.library.local_tracks.media.LocalMediaCacheRepository
import org.spotube.spotube.modules.plugin.PluginProvider
import org.spotube.spotube.modules.settings.SettingsProvider
import kotlin.concurrent.Volatile
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class DeviceAudioPlayerQueue(
    private val audioPlayer: AudioPlayerInterface,
    private val settingsProvider: SettingsProvider,
    private val repository: QueueStateRepository,
    private val pluginProvider: PluginProvider,
    private val blacklistRepository: BlacklistRepository,
    private val proxyPort: ProxyPort,
) : AudioPlayerQueue,
    KoinComponent {
    private val logger by injectLogger<DeviceAudioPlayerQueue>()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val entryByMediaUrl = MutableStateFlow<Map<String, QueueEntry>>(emptyMap())
    private val currentCollectionEntryState = MutableStateFlow<QueueCollectionEntry?>(null)
    private val collectionHistoryState = MutableStateFlow<List<QueueCollectionEntry>>(emptyList())
    private val lazyQueueProgressState = MutableStateFlow<LazyQueueProgress?>(null)

    private val pagerMutex = Mutex()

    @Volatile
    private var activePager: LazyQueuePager? = null

    @Volatile
    private var activePagerGeneration: Long = 0L

    /** The batch being loaded; swapped atomically so that there is only ever one. */
    private val pagerJob = MutableStateFlow<Job?>(null)

    // Replayed: a request made before the collector runs at launch must not be lost.
    private val persistTrigger = MutableSharedFlow<Unit>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val persistMutex = Mutex()
    private val queueMutationMutex = Mutex()

    @Volatile
    private var userMutationEpoch: Long = 0L

    @Volatile
    private var latestLoad: Long = 0L

    @Volatile
    private var isRestoringPersistedState = true

    // Eagerly: callers read `.value` (the stream proxy looks up the track it's asked to play,
    // Jam follows the room). With WhileSubscribed, `.value` went stale whenever nothing on
    // screen was collecting, so the proxy answered "not in the queue" (404) for new tracks.
    override val queueFlow: StateFlow<List<QueueEntry>> =
        combine(
            audioPlayer.playlistFlow,
            entryByMediaUrl,
        ) { playlist, knownEntries ->
            playlist.map { mediaItem ->
                knownEntries[mediaItem.url] ?: mediaItem.toFallbackQueueEntry()
            }
        }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    override val currentQueueEntryFlow: StateFlow<QueueEntry?> =
        combine(
            audioPlayer.currentMediaItemFlow,
            entryByMediaUrl,
        ) { mediaItem, knownEntries ->
            mediaItem?.let { knownEntries[it.url] ?: it.toFallbackQueueEntry() }
        }.stateIn(scope, SharingStarted.Eagerly, null)

    override val currentCollectionEntryFlow: StateFlow<QueueCollectionEntry?> =
        currentCollectionEntryState.asStateFlow()

    override val collectionHistoryFlow: StateFlow<List<QueueCollectionEntry>> =
        collectionHistoryState.asStateFlow()

    override val lazyQueueProgressFlow: StateFlow<LazyQueueProgress?> =
        lazyQueueProgressState.asStateFlow()

    @OptIn(FlowPreview::class)
    private fun startBackgroundCollectors() {
        scope.launch {
            persistTrigger
                .debounce(PERSIST_DEBOUNCE_MS.milliseconds)
                .collect {
                    persistQueueStateIfReady()
                }
        }
    }

    init {
        logger.d { "Initializing DeviceAudioPlayerQueue" }
        startBackgroundCollectors()
        scope.launch {
            logger.d { "Starting restoration of persisted queue state" }
            restorePersistedState()
            val mutatedDuringRestore = queueMutationMutex.withLock { userMutationEpoch > 0L }
            isRestoringPersistedState = false
            if (mutatedDuringRestore) {
                // A user action ran before restoration finished; save the user's queue now that
                // persistence is enabled.
                persistTrigger.tryEmit(Unit)
            }
            logger.d { "Persisted queue state restoration completed" }
        }

        scope.launch {
            audioPlayer.playlistFlow.collect {
                logger.d { "Playlist changed, scheduling queue state persistence" }
                persistTrigger.tryEmit(Unit)
                refreshLazyProgressCounts()
            }
        }

        scope.launch {
            audioPlayer.currentMediaItemFlow.collect {
                logger.d { "Current media item changed, scheduling queue state persistence" }
                persistTrigger.tryEmit(Unit)
            }
        }

        scope.launch {
            combine(
                audioPlayer.currentMediaItemFlow,
                audioPlayer.playlistFlow,
            ) { currentMedia, playlist ->
                currentMedia to playlist
            }.collect { (currentMedia, playlist) ->
                if (currentMedia == null || playlist.isEmpty()) return@collect

                val currentIndex = playlist.indexOfFirst { it.url == currentMedia.url }
                if (currentIndex < 0) return@collect

                val tracksAfterCurrent = playlist.size - currentIndex - 1
                // Keep a healthy lookahead buffer loaded for lazy collections so CrossfadeService,
                // TrackAnalysisService, and TrackPreloader always see upcoming tracks in advance.
                if (activePager?.hasMore == true && tracksAfterCurrent <= LAZY_LOOKAHEAD_THRESHOLD) {
                    scheduleNextLazyBatch()
                }
            }
        }

        scope.launch { followProxyPort() }

        // Endless playback is driven by actual completion, not by the last track merely becoming
        // current (which also happens on a restored/paused queue).
        scope.launch {
            audioPlayer.playerStateFlow
                .filter { it == PlayerState.COMPLETED }
                .collect {
                    val loopState = audioPlayer.loopStateFlow.value
                    if (loopState == LoopState.ALL || loopState == LoopState.ONE) return@collect
                    val playlist = audioPlayer.playlistFlow.value
                    val currentMedia = audioPlayer.currentMediaItemFlow.value ?: return@collect
                    val currentIndex = playlist.indexOfFirst { it.url == currentMedia.url }
                    if (currentIndex < 0) return@collect
                    if (playlist.size - currentIndex - 1 > 0) return@collect
                    if (activePager?.hasMore == true) {
                        scheduleNextLazyBatch()
                        return@collect
                    }
                    handleQueueCompletion()
                }
        }
    }

    override suspend fun load(
        entries: List<QueueEntry>,
        autoPlay: Boolean,
        startPosition: Int,
        collectionEntry: QueueCollectionEntry?,
    ) {
        loadLazy(
            entries = entries,
            autoPlay = autoPlay,
            startPosition = startPosition,
            collectionEntry = collectionEntry,
            pager = null,
        )
    }

    override suspend fun loadLazy(
        entries: List<QueueEntry>,
        autoPlay: Boolean,
        startPosition: Int,
        collectionEntry: QueueCollectionEntry?,
        pager: LazyQueuePager?,
    ) {
        val load = markQueueReplaced()
        logger.i { "Loading queue with ${entries.size} entries, autoPlay=$autoPlay, startPosition=$startPosition, lazy=${pager != null}" }
        pagerMutex.withLock { detachActivePager() }
        val resolved = resolveMediaItems(entries)
        val mediaItems = resolved.map { it.first }
        if (mediaItems.isEmpty()) {
            logger.w { "load: no valid media items after filtering blanks" }
        }
        val normalizedStartPosition =
            if (mediaItems.isEmpty()) 0 else startPosition.coerceIn(0, mediaItems.lastIndex)
        logger.d { "Normalized start position: $startPosition -> $normalizedStartPosition" }
        queueMutationMutex.withLock {
            if (load != latestLoad) {
                // Resolving waits for a proxy that is still starting; something else was played meanwhile.
                logger.i { "Skipping queue load: replaced by a newer one" }
                return
            }
            entryByMediaUrl.value = entriesByUrl(resolved)
            updateCollectionContext(collectionEntry)
            audioPlayer.load(mediaItems, autoPlay, normalizedStartPosition)
        }
        pagerMutex.withLock { attachPager(pager, mediaItems.size) }
        persistQueueStateIfReady()
        if (pager != null && pager.hasMore && (mediaItems.size - normalizedStartPosition - 1) <= LAZY_LOOKAHEAD_THRESHOLD) {
            scheduleNextLazyBatch()
        }
        logger.i { "Queue loaded successfully" }
    }

    override fun requestMoreIfNeeded(visibleLastIndex: Int) {
        val pager = activePager ?: return
        if (!pager.hasMore) return
        val currentSize = audioPlayer.playlistFlow.value.size
        if (visibleLastIndex >= currentSize - LAZY_LOOKAHEAD_THRESHOLD) {
            scheduleNextLazyBatch {
                visibleLastIndex >= audioPlayer.playlistFlow.value.size - LAZY_LOOKAHEAD_THRESHOLD
            }
        }
    }

    private fun detachActivePager() {
        activePagerGeneration++
        pagerJob.getAndUpdate { null }?.cancel()
        activePager = null
        lazyQueueProgressState.value = null
    }

    private fun attachPager(
        pager: LazyQueuePager?,
        initialLoadedCount: Int,
    ) {
        activePager = pager
        lazyQueueProgressState.value =
            if (pager != null && pager.hasMore) {
                LazyQueueProgress(
                    loadedCount = initialLoadedCount,
                    totalCount = pager.totalCount?.coerceAtLeast(initialLoadedCount),
                    hasMore = true,
                    isLoadingMore = false,
                )
            } else {
                null
            }
    }

    private fun refreshLazyProgressCounts() {
        val pager = activePager ?: return
        val loaded = audioPlayer.playlistFlow.value.size
        lazyQueueProgressState.update { current ->
            if (!pager.hasMore) {
                null
            } else {
                LazyQueueProgress(
                    loadedCount = loaded,
                    totalCount = pager.totalCount?.coerceAtLeast(loaded),
                    hasMore = pager.hasMore,
                    isLoadingMore = current?.isLoadingMore == true,
                )
            }
        }
    }

    private fun isLookaheadLow(): Boolean {
        val playlist = audioPlayer.playlistFlow.value
        val currentUrl = audioPlayer.currentMediaItemFlow.value?.url
        val currentIndex = playlist.indexOfFirst { it.url == currentUrl }.coerceAtLeast(0)
        return playlist.size - currentIndex - 1 <= LAZY_LOOKAHEAD_THRESHOLD
    }

    /**
     * Loads the next batch unless one is being loaded. Callers may act on an outdated queue, so
     * [isNeeded] is asked again right before loading.
     */
    private fun scheduleNextLazyBatch(isNeeded: () -> Boolean = ::isLookaheadLow) {
        val initialPager = activePager ?: return
        if (!initialPager.hasMore || !isNeeded()) return
        val previous = pagerJob.value
        // Not isActive: that is false until a job is started.
        if (previous?.isCompleted == false) return
        val generation = activePagerGeneration
        var fetchFailed = false
        var usedPager: LazyQueuePager? = null
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                var completeQueue = false
                try {
                    val pager =
                        pagerMutex.withLock {
                            if (generation != activePagerGeneration) return@launch
                            val current = activePager ?: return@launch
                            if (!current.hasMore || !isNeeded()) return@launch
                            usedPager = current
                            lazyQueueProgressState.update { it?.copy(isLoadingMore = true) }
                            current
                        }
                    val nextEntries =
                        try {
                            pager.nextBatch(LAZY_BATCH_SIZE)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            fetchFailed = true
                            logger.w(e) { "Failed to load next lazy queue batch" }
                            emptyList()
                        }
                    if (generation != activePagerGeneration) return@launch
                    if (nextEntries.isNotEmpty()) {
                        pagerMutex.withLock {
                            if (generation != activePagerGeneration) return@withLock
                            appendEntriesInternal(nextEntries)
                        }
                    }
                } finally {
                    pagerMutex.withLock {
                        if (generation == activePagerGeneration) {
                            val current = audioPlayer.currentMediaItemFlow.value
                            val playlist = audioPlayer.playlistFlow.value
                            val atEnd =
                                audioPlayer.playerStateFlow.value == PlayerState.COMPLETED &&
                                    current != null && playlist.lastOrNull()?.url == current.url
                            if (fetchFailed && atEnd && activePager === usedPager) {
                                // The tail collection failed exactly when we needed its next track:
                                // stop reporting more pages so endless playback can still run.
                                activePager = null
                                lazyQueueProgressState.value = null
                            } else {
                                val currentPager = activePager
                                val loaded = playlist.size
                                lazyQueueProgressState.value =
                                    if (currentPager != null && currentPager.hasMore) {
                                        LazyQueueProgress(
                                            loadedCount = loaded,
                                            totalCount = currentPager.totalCount?.coerceAtLeast(loaded),
                                            hasMore = true,
                                            isLoadingMore = false,
                                        )
                                    } else {
                                        null
                                    }
                            }
                            val loopState = audioPlayer.loopStateFlow.value
                            if (atEnd && loopState != LoopState.ALL && loopState != LoopState.ONE &&
                                activePager?.hasMore != true
                            ) {
                                completeQueue = true
                            }
                        }
                    }
                    if (completeQueue) handleQueueCompletion()
                }
            }
        if (!pagerJob.compareAndSet(previous, job)) {
            job.cancel()
            return
        }
        job.invokeOnCompletion { cause ->
            pagerJob.compareAndSet(job, null)
            // Requests made meanwhile were dropped. After a failure, wait for the next one unless
            // more was added to the queue since.
            if (cause == null && (!fetchFailed || activePager !== usedPager) && isLookaheadLow()) {
                scheduleNextLazyBatch()
            }
        }
        job.start()
    }

    private suspend fun appendEntriesInternal(entries: List<QueueEntry>) {
        val resolved = resolveMediaItems(entries)
        if (resolved.isEmpty()) return
        val mediaItems = resolved.map { it.first }
        val wasCompleted = audioPlayer.playerStateFlow.value == PlayerState.COMPLETED
        queueMutationMutex.withLock {
            entryByMediaUrl.update { it + entriesByUrl(resolved) }
            audioPlayer.addMediaItems(mediaItems)
        }
        persistTrigger.tryEmit(Unit)
        if (wasCompleted && audioPlayer.playerStateFlow.value == PlayerState.COMPLETED) {
            // The old last track had already ended when a final lazy batch arrived; move on to it.
            audioPlayer.skipToNext()
        }
    }

    override suspend fun addToQueue(entry: QueueEntry) {
        val mediaItem =
            resolveMediaItems(listOf(entry)).firstOrNull()?.first ?: run {
                logger.w { "addToQueue: skipping entry with blank url" }
                return
            }
        logger.d { "Adding entry to queue: ${mediaItem.title}" }
        mutateQueue {
            entryByMediaUrl.update { it + (mediaItem.url to entry) }
            audioPlayer.addMediaItem(mediaItem)
        }
        persistQueueStateIfReady()
        logger.d { "Entry added successfully" }
    }

    override suspend fun addAllToQueue(
        entries: List<QueueEntry>,
        collectionEntry: QueueCollectionEntry?,
    ) {
        addAllToQueueLazy(entries, collectionEntry, pager = null)
    }

    override suspend fun addAllToQueueLazy(
        entries: List<QueueEntry>,
        collectionEntry: QueueCollectionEntry?,
        pager: LazyQueuePager?,
    ) {
        if (entries.isEmpty() && (pager == null || !pager.hasMore)) {
            logger.d { "addAllToQueueLazy called with empty list and no pager, skipping" }
            return
        }
        markUserMutation()

        val chainedExisting =
            pagerMutex.withLock {
                val existingPager = activePager
                if (existingPager != null && existingPager.hasMore) {
                    // Another lazy collection is still streaming into the tail of the queue: chain this
                    // addition behind it so playback order stays intact and nothing downloads eagerly.
                    val chained =
                        existingPager as? ChainedLazyQueuePager
                            ?: ChainedLazyQueuePager(listOf(existingPager)).also { activePager = it }
                    chained.enqueue(PreloadedLazyQueuePager(entries, pager))
                    // A batch being loaded goes on: cancelling it would lose the tracks it already took.
                    updateCollectionContext(collectionEntry)
                    true
                } else {
                    false
                }
            }
        if (chainedExisting) {
            refreshLazyProgressCounts()
            persistQueueStateIfReady()
            scheduleNextLazyBatch()
            return
        }

        if (entries.isNotEmpty()) {
            logger.i { "Adding ${entries.size} entries to queue (lazy=${pager != null})" }
            val resolved = resolveMediaItems(entries)
            if (resolved.isEmpty()) {
                logger.w { "addAllToQueueLazy: all entries had blank urls, skipping" }
                return
            }
            val mediaItems = resolved.map { it.first }
            mutateQueue {
                entryByMediaUrl.update { it + entriesByUrl(resolved) }
                updateCollectionContext(collectionEntry)
                audioPlayer.addMediaItems(mediaItems)
            }
            persistQueueStateIfReady()
        }

        if (pager != null && pager.hasMore) {
            val loaded = audioPlayer.playlistFlow.value.size
            pagerMutex.withLock { attachPager(pager, loaded) }
            val currentIdx =
                audioPlayer.currentMediaItemFlow.value?.let { cur ->
                    audioPlayer.playlistFlow.value.indexOfFirst { it.url == cur.url }
                } ?: 0
            if ((loaded - currentIdx - 1) <= LAZY_LOOKAHEAD_THRESHOLD) {
                scheduleNextLazyBatch()
            }
        }
        logger.d { "All entries added successfully" }
    }

    override suspend fun addAllAfterCurrent(entries: List<QueueEntry>) {
        if (entries.isEmpty()) {
            logger.d { "addAllAfterCurrent called with empty list, skipping" }
            return
        }

        markUserMutation()
        logger.i { "Adding ${entries.size} entries after current position" }
        val resolved = resolveMediaItems(entries)
        if (resolved.isEmpty()) {
            logger.w { "addAllAfterCurrent: all entries had blank urls, skipping" }
            return
        }
        val mediaItems = resolved.map { it.first }
        mutateQueue {
            entryByMediaUrl.update { it + entriesByUrl(resolved) }
            audioPlayer.insertMediaItemsAtNextIndex(mediaItems)
        }

        persistQueueStateIfReady()
        logger.d { "All entries added after current successfully" }
    }

    override suspend fun removeFromQueue(entry: QueueEntry) {
        val trackId = (entry as? QueueEntry.StreamingTrack)?.track?.id
        removeFirst { it.url == entry.url || (trackId != null && proxiedTrackId(it.url) == trackId) }
    }

    override suspend fun removeFromQueueByMediaUrl(mediaUrl: String) {
        val trackId = proxiedTrackId(mediaUrl)
        removeFirst { it.url == mediaUrl || (trackId != null && proxiedTrackId(it.url) == trackId) }
    }

    /**
     * Matches by track where it can: the url depends on the port the proxy had when it was queued. The
     * item is looked up once no move is in progress, because the player only removes its current url.
     */
    private suspend fun removeFirst(matches: (MediaItem) -> Boolean) {
        queueMutationMutex.withLock {
            val mediaItem = audioPlayer.playlistFlow.value.firstOrNull(matches)
            if (mediaItem == null) {
                // Nothing changed: counting this as a mutation would discard a saved queue still being restored.
                logger.w { "Attempted to remove an item that isn't queued" }
                return
            }
            userMutationEpoch++
            logger.d { "Removing media item from queue: ${mediaItem.title}" }
            audioPlayer.removeMediaItem(mediaItem)
            entryByMediaUrl.update { it - mediaItem.url }
        }
        persistQueueStateIfReady()
    }

    override suspend fun move(
        fromIndex: Int,
        toIndex: Int,
    ) {
        logger.d { "Moving queue item from index $fromIndex to $toIndex" }
        mutateQueue { audioPlayer.moveMediaItem(fromIndex, toIndex) }
        persistQueueStateIfReady()
        logger.d { "Queue item moved successfully" }
    }

    override suspend fun jumpTo(
        index: Int,
        autoPlay: Boolean,
    ) {
        val queueSize = audioPlayer.playlistFlow.value.size
        if (queueSize == 0) {
            logger.w { "jumpTo called with empty queue" }
            return
        }

        val normalizedIndex = index.coerceIn(0, queueSize - 1)
        logger.d { "Jumping to queue index $index (normalized: $normalizedIndex), autoPlay=$autoPlay" }
        Breadcrumbs.playback("Jump to track", "index" to normalizedIndex)
        mutateQueue { audioPlayer.jumpTo(normalizedIndex, autoPlay) }
        persistQueueStateIfReady()
    }

    override suspend fun reloadCurrent() {
        val current =
            currentQueueEntryFlow.value ?: run {
                logger.w { "reloadCurrent called with no current entry" }
                return
            }
        val queue = queueFlow.value

        // Using separate current index entry as the current track's source url has changed so it won't match
        val index =
            queue.indexOfFirst { entry ->
                when (entry) {
                    is QueueEntry.StreamingTrack if current is QueueEntry.StreamingTrack -> {
                        entry.track.id == current.track.id
                    }

                    is QueueEntry.LocalTrack if current is QueueEntry.LocalTrack -> {
                        entry.url == current.url && entry.name == current.name
                    }

                    else -> {
                        false
                    }
                }
            }
        if (index < 0) {
            logger.w { "reloadCurrent: current entry not found in queue" }
            return
        }
        logger.i { "Reloading current track at queue index $index" }
        jumpTo(index, autoPlay = true)
    }

    override suspend fun clear() {
        markQueueReplaced()
        logger.i { "Clearing queue and collection history" }
        pagerMutex.withLock { detachActivePager() }
        queueMutationMutex.withLock {
            entryByMediaUrl.value = emptyMap()
            currentCollectionEntryState.value = null
            collectionHistoryState.value = emptyList()
            audioPlayer.load(emptyList(), autoPlay = false, startPosition = 0)
        }
        repository.clearState()
        logger.i { "Queue cleared successfully" }
    }

    override suspend fun getQueue(): List<QueueEntry> {
        val knownEntries = entryByMediaUrl.value
        return audioPlayer.playlistFlow.value.map { mediaItem ->
            knownEntries[mediaItem.url] ?: mediaItem.toFallbackQueueEntry()
        }
    }

    override suspend fun getCurrentQueueEntry(): QueueEntry? {
        val mediaItem = audioPlayer.currentMediaItemFlow.value ?: return null
        return entryByMediaUrl.value[mediaItem.url] ?: mediaItem.toFallbackQueueEntry()
    }

    override suspend fun getCurrentCollectionEntry(): QueueCollectionEntry? {
        return currentCollectionEntryState.value
    }

    override suspend fun getCollectionHistory(): List<QueueCollectionEntry> {
        return collectionHistoryState.value
    }

    @Volatile
    private var isFetchingRecommendations = false

    @Volatile
    private var endlessPlaybackSuppressed = false

    override fun setEndlessPlaybackSuppressed(suppressed: Boolean) {
        endlessPlaybackSuppressed = suppressed
    }

    private suspend fun handleQueueCompletion() {
        if (isFetchingRecommendations || endlessPlaybackSuppressed) return

        val settings = settingsProvider.settingsState.value ?: return
        if (!settings.enableEndlessPlayback) return
        val loopState = audioPlayer.loopStateFlow.value
        if (loopState == LoopState.ALL || loopState == LoopState.ONE) return

        val startPlaylist = audioPlayer.playlistFlow.value
        val startCurrent = audioPlayer.currentMediaItemFlow.value
        val startCollection = currentCollectionEntryState.value
        val queue = queueFlow.value
        val streamingTracks = queue.filterIsInstance<QueueEntry.StreamingTrack>()
        if (streamingTracks.isEmpty()) return

        val seedTracks =
            if (streamingTracks.size <= 5) {
                streamingTracks
            } else {
                val shuffled = streamingTracks.shuffled(Random)
                shuffled.take(5)
            }
        val seedTrackIds = seedTracks.map { it.track.id }
        if (seedTrackIds.isEmpty()) return

        isFetchingRecommendations = true
        logger.i { "Endless playback: fetching recommendations with ${seedTrackIds.size} seed tracks" }
        try {
            val metadataService =
                pluginProvider.selectedMetadataPlugin.value ?: run {
                    logger.w { "Endless playback: no metadata plugin available" }
                    return
                }
            val recommendations =
                metadataService.use {
                    metadataTrackAPI.recommendationsBasedOnTracks(seedTrackIds, limit = 20)
                }
            if (endlessPlaybackSuppressed) return
            // If the queue/track changed while the request was in flight, these recommendations
            // belong to an old queue and must not be appended to the new one.
            if (audioPlayer.playlistFlow.value != startPlaylist ||
                audioPlayer.currentMediaItemFlow.value != startCurrent
            ) {
                logger.d { "Endless playback: queue changed while fetching recommendations, discarding" }
                return
            }
            if (recommendations.isEmpty()) {
                logger.w { "Endless playback: no recommendations returned" }
                return
            }

            val blacklistedTrackIds =
                blacklistRepository.blacklistedTracks
                    .first()
                    .map { it.id }
                    .toSet()
            val blacklistedArtistIds =
                blacklistRepository.blacklistedArtists
                    .first()
                    .map { it.id }
                    .toSet()
            val filteredRecommendations =
                recommendations.filter { track ->
                    val trackBlacklisted = track.id in blacklistedTrackIds
                    val artistBlacklisted = track.artists.any { it.id in blacklistedArtistIds }
                    !trackBlacklisted && !artistBlacklisted
                }
            if (filteredRecommendations.isEmpty()) {
                logger.w { "Endless playback: all recommendations were blacklisted" }
                return
            }
            if (endlessPlaybackSuppressed) return
            if (audioPlayer.playlistFlow.value != startPlaylist ||
                audioPlayer.currentMediaItemFlow.value != startCurrent
            ) {
                return
            }
            val newEntries =
                filteredRecommendations.map { track ->
                    QueueEntry.StreamingTrack(track = track, url = "")
                }
            logger.i { "Endless playback: adding ${newEntries.size} recommended tracks to queue" }
            // Preserve the existing collection context instead of clearing it with null.
            addAllToQueue(newEntries, startCollection ?: currentCollectionEntryState.value)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.e(e) { "Endless playback: failed to fetch recommendations" }
        } finally {
            isFetchingRecommendations = false
        }
    }

    private suspend fun restorePersistedState() {
        // Any change since launch wins, also one made before this got to run.
        val state =
            queueMutationMutex.withLock {
                if (userMutationEpoch > 0L) return
                repository.getPersistedState()
            } ?: run {
                logger.d { "No persisted state found" }
                return
            }

        logger.i { "Restoring persisted state with ${state.entries.size} entries, currentIndex=${state.currentIndex}" }
        val restored =
            if (state.entries.isEmpty()) {
                emptyList()
            } else {
                resolveMediaItems(withLocalCovers(state.entries))
            }
        queueMutationMutex.withLock {
            if (userMutationEpoch > 0L) {
                logger.i { "Skipping persisted state restore: queue was changed before it completed" }
                return
            }
            currentCollectionEntryState.value = state.currentCollectionEntry
            collectionHistoryState.value =
                state.collectionHistory.ifEmpty {
                    state.currentCollectionEntry?.let(::listOf) ?: emptyList()
                }
            if (state.entries.isEmpty()) {
                logger.d { "Persisted state has no entries" }
                return
            }
            if (restored.isEmpty()) {
                logger.w { "restorePersistedState: all entries had blank urls" }
                return
            }
            val mediaItems = restored.map { it.first }
            entryByMediaUrl.value = entriesByUrl(restored)
            val normalizedStartPosition = state.currentIndex.coerceIn(0, mediaItems.lastIndex)
            logger.d { "Loading restored playlist with normalized start position: ${state.currentIndex} -> $normalizedStartPosition" }
            audioPlayer.load(mediaItems, autoPlay = false, startPosition = normalizedStartPosition)
            logger.i { "Persisted state restored successfully" }
        }
    }

    private suspend fun markUserMutation() = mutateQueue {}

    /**
     * Applies a user's change to the player. Not while [moveQueueToPort] replaces the playlist, which
     * would undo the change. Resolve entries before: that may wait for the proxy.
     */
    private suspend fun mutateQueue(change: suspend () -> Unit) =
        queueMutationMutex.withLock {
            userMutationEpoch++
            change()
        }

    /** Marks a user mutation that replaces the whole queue. A load that isn't [latestLoad] anymore must not apply. */
    private suspend fun markQueueReplaced(): Long =
        queueMutationMutex.withLock {
            userMutationEpoch++
            ++latestLoad
        }

    /**
     * Converts each entry once and asks for the proxy port once per batch. Without a running proxy
     * tracks get [NO_PROXY_PORT]: they fail like any unreachable track instead of blocking the queue,
     * and [followProxyPort] repairs them if the proxy comes up later.
     */
    private suspend fun resolveMediaItems(entries: List<QueueEntry>): List<Pair<MediaItem, QueueEntry>> {
        val needsPort = entries.any { it is QueueEntry.StreamingTrack && it.url.isBlank() }
        val port = if (needsPort) proxyPort.await() ?: NO_PROXY_PORT else null
        return entries.mapNotNull { entry -> entry.toMediaItem(port)?.let { it to entry } }
    }

    private class Playback(
        val url: String?,
        val isPlaying: Boolean,
        val position: Duration,
    )

    private fun currentPlayback() =
        Playback(
            url = audioPlayer.currentMediaItemFlow.value?.url,
            isPlaying = audioPlayer.playerStateFlow.value.let { it == PlayerState.PLAYING || it == PlayerState.BUFFERING },
            position = audioPlayer.positionFlow.value,
        )

    /**
     * Keeps queued tracks on the port the proxy listens on. It changes when the setting does, or when
     * a restarted proxy finds its port taken. The playlist is watched too: a load that was already
     * under way can still bring urls of the old port.
     */
    private suspend fun followProxyPort() {
        // The player may run into the stopped proxy and give up, so remember what it was doing before.
        var beforeRestart: Playback? = null
        combine(proxyPort.state, audioPlayer.playlistFlow) { state, _ -> state }.collect { state ->
            when (state) {
                ProxyPort.State.Starting -> {
                    if (beforeRestart == null) beforeRestart = currentPlayback()
                }

                ProxyPort.State.Failed -> {
                    Unit
                }

                is ProxyPort.State.Bound -> {
                    try {
                        moveQueueToPort(state.port, beforeRestart)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logger.e(e) { "Failed to move the queue to proxy port ${state.port}" }
                    }
                    beforeRestart = null
                }
            }
        }
    }

    /** Not a user mutation: the same tracks go on where they were. */
    private suspend fun moveQueueToPort(
        port: Int,
        beforeRestart: Playback?,
    ) = queueMutationMutex.withLock {
        val playlist = audioPlayer.playlistFlow.value
        val knownEntries = entryByMediaUrl.value
        val movedEntries = mutableMapOf<String, QueueEntry>()
        val moved =
            playlist.map { item ->
                val entry = knownEntries[item.url] as? QueueEntry.StreamingTrack ?: return@map item
                val trackId = proxiedTrackId(item.url) ?: return@map item
                val url = proxyTrackUrl(port, trackId, manifest = item.protocol != StreamProtocol.PROGRESSIVE)
                if (url == item.url) return@map item
                movedEntries[url] = entry
                item.copy(url = url)
            }
        if (movedEntries.isEmpty()) return@withLock

        val now = currentPlayback()
        val gaveUp = audioPlayer.playerStateFlow.value == PlayerState.IDLE
        // PlaybackRecoveryService may have started the track again from 0, and won't seek once its url changes.
        val before = beforeRestart?.takeIf { it.url == now.url && (gaveUp || now.position == Duration.ZERO) }
        // Only a player that gave up plays on by itself; a pause since then is the user's.
        val isPlaying = if (gaveUp && before != null) before.isPlaying else now.isPlaying
        logger.i { "Moving ${movedEntries.size} queued tracks to proxy port $port, playing=$isPlaying" }
        // The old urls stay known until the queue is replaced: observers may still hold an item with one.
        entryByMediaUrl.update { it + movedEntries }
        val completed = audioPlayer.playerStateFlow.value == PlayerState.COMPLETED
        audioPlayer.load(
            moved,
            autoPlay = isPlaying,
            startPosition = currentIndexIn(playlist) ?: 0,
            startAt = if (completed) Duration.ZERO else (before ?: now).position,
        )
    }

    /** The player's own index tells copies of a repeated track apart; their urls are the same. */
    private fun currentIndexIn(playlist: List<MediaItem>): Int? {
        val url = audioPlayer.currentMediaItemFlow.value?.url ?: return null
        return audioPlayer.currentIndexFlow?.value?.takeIf { playlist.getOrNull(it)?.url == url }
            ?: playlist.indexOfFirst { it.url == url }.takeIf { it >= 0 }
    }

    /** First entry wins for a repeated url, as before. */
    private fun entriesByUrl(resolved: List<Pair<MediaItem, QueueEntry>>): Map<String, QueueEntry> =
        buildMap {
            resolved.forEach { (item, entry) -> if (item.url !in this) put(item.url, entry) }
        }

    /** Local covers aren't persisted with the queue; look them up in the local media index. */
    private suspend fun withLocalCovers(entries: List<QueueEntry>): List<QueueEntry> {
        if (entries.none { it is QueueEntry.LocalTrack }) return entries
        val covers =
            runCatching {
                get<LocalMediaCacheRepository>()
                    .cacheFlow
                    .first()
                    .folders
                    .flatMap { it.tracks }
                    .mapNotNull { track -> track.coverBytes?.let { track.path to it } }
                    .toMap()
            }.getOrElse {
                logger.w(it) { "Couldn't read local media index for queue covers" }
                emptyMap()
            }
        if (covers.isEmpty()) return entries
        return entries.map { entry ->
            if (entry is QueueEntry.LocalTrack && entry.coverBytes == null) {
                covers[entry.url]?.let { entry.copy(coverBytes = it) } ?: entry
            } else {
                entry
            }
        }
    }

    /**
     * Runs from fire-and-forget collectors on a scope without an exception handler, where a
     * failed write (disk full, I/O error) would otherwise crash the app. Losing one save is fine.
     */
    private suspend fun persistQueueStateIfReady() {
        try {
            persistMutex.withLock { persistQueueState() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.e(e) { "Failed to persist queue state" }
        }
    }

    private suspend fun persistQueueState() {
        if (isRestoringPersistedState) {
            logger.v { "Skipping persist: still restoring persisted state" }
            return
        }

        val queueEntries = getQueue()
        if (queueEntries.isEmpty()) {
            logger.d { "Persisting queue state: clearing state (queue is empty)" }
            repository.clearState()
            return
        }

        val playlist = audioPlayer.playlistFlow.value
        val currentIndex = currentIndexIn(playlist) ?: 0
        val normalizedCurrentIndex = currentIndex.coerceIn(0, queueEntries.lastIndex)

        val (persistedEntries, persistedCurrentIndex) =
            if (queueEntries.size <= MAX_PERSISTED_QUEUE_ENTRIES) {
                queueEntries to normalizedCurrentIndex
            } else {
                val halfWindow = MAX_PERSISTED_QUEUE_ENTRIES / 2
                val maxStart = queueEntries.size - MAX_PERSISTED_QUEUE_ENTRIES
                val start = (normalizedCurrentIndex - halfWindow).coerceIn(0, maxStart)
                val end = start + MAX_PERSISTED_QUEUE_ENTRIES
                queueEntries.subList(start, end).toList() to (normalizedCurrentIndex - start)
            }

        logger.d {
            "Persisting queue state: ${persistedEntries.size}/${queueEntries.size} entries, " +
                "currentIndex=$currentIndex (persisted: $persistedCurrentIndex)"
        }
        repository.saveState(
            PersistedQueueState(
                entries = persistedEntries,
                currentIndex = persistedCurrentIndex,
                currentCollectionEntry = currentCollectionEntryState.value,
                collectionHistory = collectionHistoryState.value,
            ),
        )
    }

    private fun updateCollectionContext(collectionEntry: QueueCollectionEntry?) {
        if (collectionEntry != null) {
            logger.d { "Updating collection context: ${collectionEntry.id}" }
        } else {
            logger.d { "Clearing collection context" }
        }

        currentCollectionEntryState.value = collectionEntry

        if (collectionEntry == null) return

        collectionHistoryState.update { history ->
            val updated = listOf(collectionEntry) + history.filterNot { it == collectionEntry }
            logger.v { "Collection history updated, size now: ${updated.size}" }
            updated
        }
    }

    private fun QueueEntry.toMediaItem(proxyPort: Int?): MediaItem? {
        return when (this) {
            is QueueEntry.StreamingTrack -> {
                val resolvedUrl =
                    url.ifBlank {
                        proxyPort?.let { proxyTrackUrl(it, track.id, manifest = protocol != StreamProtocol.PROGRESSIVE) }
                    } ?: return null
                MediaItem(
                    title = track.title,
                    artist = track.artists.joinToString(", ") { artist -> artist.name },
                    album = track.album?.title.orEmpty(),
                    duration = track.durationMs.milliseconds,
                    coverURL = artworkUrl.orEmpty(),
                    url = resolvedUrl,
                    protocol = protocol,
                )
            }

            is QueueEntry.LocalTrack -> {
                if (url.isBlank()) return null
                MediaItem(
                    title = name,
                    artist = artists.joinToString(", "),
                    album = album.orEmpty(),
                    duration = duration.milliseconds,
                    coverURL = "",
                    url = url,
                    coverBytes = coverBytes?.takeIf { it.isNotEmpty() },
                )
            }
        }
    }

    private fun MediaItem.toFallbackQueueEntry(): QueueEntry {
        return QueueEntry.LocalTrack(
            name = title,
            artists = artist.split(',').map { it.trim() }.filter { it.isNotEmpty() },
            duration = duration.inWholeMilliseconds,
            album = album.ifBlank { null },
            coverBytes = null,
            url = url,
        )
    }

    companion object {
        const val LAZY_LOOKAHEAD_THRESHOLD = 10
        const val LAZY_BATCH_SIZE = 20
        private const val PERSIST_DEBOUNCE_MS = 400L

        /** Without a proxy. Not the configured port, where another program may listen: nothing does here. */
        private const val NO_PROXY_PORT = 1
        private const val MAX_PERSISTED_QUEUE_ENTRIES = 400
    }
}
