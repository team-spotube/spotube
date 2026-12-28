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

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import org.spotube.spotube.core.audioplayer.crossfade.CrossfadeSupport
import org.spotube.spotube.core.audioplayer.crossfade.CrossfadeTailPlayer
import org.spotube.spotube.core.audioplayer.equalizer.EqualizerCurve
import org.spotube.spotube.core.audioplayer.output.AudioOutput
import org.spotube.spotube.core.audioplayer.output.AudioOutputControl
import org.spotube.spotube.core.audioplayer.output.AudioOutputKind
import org.spotube.spotube.core.di.injectLogger
import org.spotube.spotube.core.diagnostics.Breadcrumbs
import uniffi.compose_app.RustAudioEngine
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
actual class AudioPlayer actual constructor(
    context: Any,
) : AudioPlayerInterface,
    KoinComponent {
    actual val context: Any = context

    private val logger by injectLogger<AudioPlayer>()
    private val lock = ReentrantLock()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Native audio engine (decode, resample, mix, EQ, output all in Rust). */
    private val engine = RustAudioEngine()

    /** The curve the engine currently has, so repeats don't touch the audio pipeline. */
    private var appliedEqualizer: EqualizerCurve? = null

    /** The volume the user chose (0..1); the engine applies the crossfade/loudness gains itself. */
    @Volatile
    private var userVolume = 1f

    /** Crossfade gain on top of [userVolume]; below 1 only while `CrossfadeService` fades. */
    @Volatile
    private var fadeGain = 1f

    /** Loudness normalization gain of the current track (`TrackGainSource`), set as it starts. */
    @Volatile
    private var trackGain = 1f

    @Volatile
    private var trackGainSource: TrackGainSource? = null

    private val originalPlaylist = mutableListOf<MediaItem>()
    private val currentPlaylist = mutableListOf<MediaItem>()

    private var currentIndex = -1

    /** The URL the native engine has loaded (null when nothing is loaded). */
    private var loadedUrl: String? = null
    private var shuffleEnabled = false
    private var disposed = false
    private var positionPollingJob: Job? = null
    private var lastReportedError: String? = null
    private var completionHandledForUrl: String? = null
    private var lastObservedDisconnectCount = 0L

    @Volatile
    var lastOutputDisconnectAtMs: Long = 0L
        private set

    private val mutablePlayerState = MutableStateFlow(PlayerState.IDLE)
    private val mutableCurrentMediaItem = MutableStateFlow<MediaItem?>(null)
    private val mutablePlaylist = MutableStateFlow<List<MediaItem>>(emptyList())
    private val mutableDuration = MutableStateFlow(Duration.ZERO)
    private val mutablePosition = MutableStateFlow(Duration.ZERO)
    private val mutableBufferingPosition = MutableStateFlow(Duration.ZERO)
    private val mutableLoopState = MutableStateFlow(LoopState.NONE)
    private val mutableShuffleMode = MutableStateFlow(false)
    private val mutablePlaybackSpeed = MutableStateFlow(1.0f)
    private val mutableVolume = MutableStateFlow(1.0f)
    private val mutableCompletion = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val mutableError = MutableSharedFlow<Throwable>(extraBufferCapacity = 1)

    actual override val playerStateFlow: StateFlow<PlayerState> = mutablePlayerState.asStateFlow()
    actual override val currentMediaItemFlow: StateFlow<MediaItem?> =
        mutableCurrentMediaItem.asStateFlow()
    actual override val playlistFlow: StateFlow<List<MediaItem>> = mutablePlaylist.asStateFlow()
    actual override val durationFlow: StateFlow<Duration> = mutableDuration.asStateFlow()
    actual override val positionFlow: StateFlow<Duration> = mutablePosition.asStateFlow()
    actual override val bufferingPositionFlow: StateFlow<Duration> =
        mutableBufferingPosition.asStateFlow()
    actual override val loopStateFlow: StateFlow<LoopState> = mutableLoopState.asStateFlow()
    actual override val shuffleModeFlow: StateFlow<Boolean> = mutableShuffleMode.asStateFlow()
    actual override val playbackSpeedFlow: StateFlow<Float> = mutablePlaybackSpeed.asStateFlow()
    actual override val volumeFlow: StateFlow<Float> = mutableVolume.asStateFlow()
    actual override val completionFlow: Flow<Unit> = mutableCompletion.asSharedFlow()
    actual override val errorFlow: Flow<Throwable> = mutableError.asSharedFlow()

    private val mutableOutputs = MutableStateFlow<List<AudioOutput>>(emptyList())
    private val mutableCurrentOutput = MutableStateFlow<AudioOutput?>(null)
    private val mutableSelectedOutputId = MutableStateFlow<String?>(null)

    init {
        engine.setVolume(userVolume)
        engine.setTrackGain(trackGain)
        engine.setFadeGain(fadeGain)
        startPositionPolling()
        startOutputPolling()
    }

    actual override suspend fun play() {
        lock.withLock {
            if (disposed || currentPlaylist.isEmpty()) return
            if (currentIndex !in currentPlaylist.indices) {
                currentIndex = 0
            }
            val item = currentPlaylist.getOrNull(currentIndex) ?: return
            lastReportedError = null
            applyTrackGain(item.url)
            if (loadedUrl != item.url) {
                // The queue was filled without an explicit load (e.g. "Add to queue" on an empty
                // player) or the engine was unloaded: start this item rather than calling play()
                // on a missing/stale source.
                completionHandledForUrl = null
                mutableDuration.tryEmit(item.duration)
                mutablePosition.tryEmit(Duration.ZERO)
                mutableBufferingPosition.tryEmit(Duration.ZERO)
                engine.load(item.url, item.protocol.name, 0L, true)
                loadedUrl = item.url
            } else {
                // The engine already has the track loaded (possibly paused after a
                // load(autoPlay=false) and seeked). engine.play() resumes it, or respawns the
                // source from the saved position after a completed track or failed attempt.
                engine.play()
            }
            mutablePlayerState.tryEmit(PlayerState.PLAYING)
        }
    }

    actual override suspend fun pause() {
        lock.withLock {
            if (disposed || currentPlaylist.isEmpty() || loadedUrl == null) return
            // Don't turn an idle/completed player into a paused one.
            val state = mutablePlayerState.value
            if (state == PlayerState.IDLE || state == PlayerState.COMPLETED) return
            engine.pause()
            pollEngineLocked()
        }
    }

    actual override suspend fun stop() {
        lock.withLock {
            if (disposed) return
            engine.stop()
            loadedUrl = null
            completionHandledForUrl = null
            lastReportedError = null
            mutablePosition.tryEmit(Duration.ZERO)
            mutableBufferingPosition.tryEmit(Duration.ZERO)
            mutablePlayerState.tryEmit(PlayerState.IDLE)
        }
    }

    actual override suspend fun seekTo(position: Duration) {
        lock.withLock {
            if (disposed) return
            val maxMs = mutableDuration.value.inWholeMilliseconds
            val targetMs =
                if (maxMs > 0) {
                    position.inWholeMilliseconds.coerceIn(0, maxMs)
                } else {
                    position.inWholeMilliseconds.coerceAtLeast(0)
                }
            completionHandledForUrl = null
            lastReportedError = null
            val wasCompleted = mutablePlayerState.value == PlayerState.COMPLETED
            engine.seekMs(targetMs)
            mutablePosition.tryEmit(targetMs.milliseconds)
            mutableBufferingPosition.tryEmit(targetMs.milliseconds)
            // Seeking a completed track reopens it for playback; if the engine was paused after
            // completion, resume it explicitly so the emitted PLAYING state is real.
            if (wasCompleted) {
                engine.play()
                mutablePlayerState.tryEmit(PlayerState.PLAYING)
            }
        }
    }

    actual override suspend fun loop(state: LoopState) {
        lock.withLock {
            if (disposed) return
            mutableLoopState.tryEmit(state)
        }
    }

    actual override suspend fun shuffle(enabled: Boolean) {
        lock.withLock {
            if (disposed || currentPlaylist.isEmpty() || shuffleEnabled == enabled) return

            val currentItem = mutableCurrentMediaItem.value

            val rebuilt =
                if (enabled) {
                    if (currentItem != null) {
                        val rest = originalPlaylist.filterNot { it.url == currentItem.url }.shuffled()
                        listOf(currentItem) + rest
                    } else {
                        originalPlaylist.shuffled()
                    }
                } else {
                    originalPlaylist.toList()
                }

            currentPlaylist.clear()
            currentPlaylist.addAll(rebuilt)

            shuffleEnabled = enabled
            mutableShuffleMode.tryEmit(enabled)
            mutablePlaylist.tryEmit(currentPlaylist.toList())

            val nextIndex =
                when {
                    currentItem == null -> {
                        if (currentPlaylist.isEmpty()) -1 else 0
                    }

                    else -> {
                        currentPlaylist
                            .indexOfFirst { it.url == currentItem.url }
                            .takeIf { it >= 0 } ?: 0
                    }
                }

            currentIndex = nextIndex
            mutableCurrentMediaItem.tryEmit(currentPlaylist.getOrNull(nextIndex))
        }
    }

    actual override suspend fun load(
        playlist: List<MediaItem>,
        autoPlay: Boolean,
        startPosition: Int,
    ) = load(playlist, autoPlay, startPosition, Duration.ZERO)

    override suspend fun load(
        playlist: List<MediaItem>,
        autoPlay: Boolean,
        startPosition: Int,
        startAt: Duration,
    ) {
        lock.withLock {
            if (disposed) return

            originalPlaylist.clear()
            originalPlaylist.addAll(playlist)
            currentPlaylist.clear()
            currentPlaylist.addAll(playlist)
            shuffleEnabled = false

            mutableShuffleMode.tryEmit(false)
            mutablePlaylist.tryEmit(currentPlaylist.toList())

            if (currentPlaylist.isEmpty()) {
                currentIndex = -1
                mutableCurrentMediaItem.tryEmit(null)
                engine.stop()
                loadedUrl = null
                mutablePlayerState.tryEmit(PlayerState.IDLE)
                mutableDuration.tryEmit(Duration.ZERO)
                mutablePosition.tryEmit(Duration.ZERO)
                mutableBufferingPosition.tryEmit(Duration.ZERO)
                return
            }

            val normalizedStartPosition = startPosition.coerceIn(0, currentPlaylist.lastIndex)
            currentIndex = normalizedStartPosition
            val item = currentPlaylist[normalizedStartPosition]
            mutableCurrentMediaItem.tryEmit(item)

            completionHandledForUrl = null
            lastReportedError = null
            mutableDuration.tryEmit(item.duration)
            mutablePosition.tryEmit(startAt)
            mutableBufferingPosition.tryEmit(startAt)
            applyTrackGain(item.url)
            engine.load(item.url, item.protocol.name, startAt.inWholeMilliseconds, autoPlay)
            loadedUrl = item.url
            if (autoPlay) {
                mutablePlayerState.tryEmit(PlayerState.BUFFERING)
            } else {
                mutablePlayerState.tryEmit(PlayerState.PAUSED)
            }
        }
    }

    actual override suspend fun addMediaItem(mediaItem: MediaItem) {
        addMediaItems(listOf(mediaItem))
    }

    actual override suspend fun addMediaItems(mediaItems: List<MediaItem>) {
        if (mediaItems.isEmpty()) return
        lock.withLock {
            if (disposed) return
            originalPlaylist.addAll(mediaItems)
            currentPlaylist.addAll(mediaItems)
            mutablePlaylist.tryEmit(currentPlaylist.toList())
            if (currentIndex == -1) {
                currentIndex = 0
                loadedUrl = null
                mutableCurrentMediaItem.tryEmit(currentPlaylist.firstOrNull())
            }
        }
    }

    actual override suspend fun insertMediaItemAtNextIndex(mediaItem: MediaItem) {
        insertMediaItemsAtNextIndex(listOf(mediaItem))
    }

    actual override suspend fun insertMediaItemsAtNextIndex(mediaItems: List<MediaItem>) {
        if (mediaItems.isEmpty()) return
        lock.withLock {
            if (disposed) return
            val insertIndex = if (currentIndex >= 0) currentIndex + 1 else 0
            val origInsertIndex = insertIndex.coerceAtMost(originalPlaylist.size)
            originalPlaylist.addAll(origInsertIndex, mediaItems)
            currentPlaylist.addAll(insertIndex, mediaItems)
            mutablePlaylist.tryEmit(currentPlaylist.toList())
            if (currentIndex == -1) {
                currentIndex = 0
                loadedUrl = null
                mutableCurrentMediaItem.tryEmit(currentPlaylist.firstOrNull())
            }
        }
    }

    actual override suspend fun removeMediaItem(mediaItem: MediaItem) {
        lock.withLock {
            if (disposed || currentPlaylist.isEmpty()) return

            originalPlaylist.removeAll { it.url == mediaItem.url }
            val removalIndices =
                currentPlaylist
                    .withIndex()
                    .filter { it.value.url == mediaItem.url }
                    .map { it.index }

            if (removalIndices.isEmpty()) return

            val previousIndex = currentIndex
            val currentWasRemoved = previousIndex in removalIndices
            val wasPlaying =
                mutablePlayerState.value == PlayerState.PLAYING ||
                    mutablePlayerState.value == PlayerState.BUFFERING
            val removedBefore = removalIndices.count { it < previousIndex }
            removalIndices.asReversed().forEach { index ->
                currentPlaylist.removeAt(index)
            }

            if (currentPlaylist.isEmpty()) {
                currentIndex = -1
                mutableCurrentMediaItem.tryEmit(null)
                mutablePlaylist.tryEmit(emptyList())
                engine.stop()
                loadedUrl = null
                completionHandledForUrl = null
                lastReportedError = null
                mutablePosition.tryEmit(Duration.ZERO)
                mutableBufferingPosition.tryEmit(Duration.ZERO)
                mutablePlayerState.tryEmit(PlayerState.IDLE)
                return
            }

            if (currentWasRemoved) {
                // The removed slot now holds the following track (or the previous one at the end).
                val replacementIndex = previousIndex.coerceIn(0, currentPlaylist.lastIndex)
                startTrackLocked(replacementIndex, autoPlay = wasPlaying)
                mutablePlaylist.tryEmit(currentPlaylist.toList())
            } else {
                // Removing tracks before the playing one shifts its index down; keep playing it
                // and don't emit a different current item.
                currentIndex = (previousIndex - removedBefore).coerceIn(0, currentPlaylist.lastIndex)
                if (previousIndex != currentIndex) {
                    logger.d { "removeMediaItem: adjusted currentIndex $previousIndex -> $currentIndex" }
                }
                mutablePlaylist.tryEmit(currentPlaylist.toList())
            }
        }
    }

    actual override suspend fun moveMediaItem(
        fromIndex: Int,
        toIndex: Int,
    ) {
        lock.withLock {
            if (disposed) return
            if (fromIndex !in currentPlaylist.indices || toIndex !in currentPlaylist.indices || fromIndex == toIndex) return

            val item = currentPlaylist.removeAt(fromIndex)
            currentPlaylist.add(toIndex, item)

            if (!shuffleEnabled && fromIndex in originalPlaylist.indices && toIndex in originalPlaylist.indices) {
                val originalItem = originalPlaylist.removeAt(fromIndex)
                originalPlaylist.add(toIndex, originalItem)
            }

            val currentItemUrl = mutableCurrentMediaItem.value?.url
            currentIndex = currentItemUrl?.let { url ->
                currentPlaylist.indexOfFirst { it.url == url }.takeIf { it >= 0 }
            } ?: currentIndex.coerceIn(0, currentPlaylist.lastIndex)

            mutablePlaylist.tryEmit(currentPlaylist.toList())
            mutableCurrentMediaItem.tryEmit(currentPlaylist.getOrNull(currentIndex))
        }
    }

    actual override suspend fun skipToNext() {
        Breadcrumbs.playback("Skip to next")
        lock.withLock {
            if (disposed || currentPlaylist.isEmpty()) return
            val safeCurrent = currentIndex.coerceIn(0, currentPlaylist.lastIndex)
            val nextIndex =
                when {
                    safeCurrent < currentPlaylist.lastIndex -> safeCurrent + 1
                    mutableLoopState.value == LoopState.ALL -> 0
                    else -> return
                }
            logger.d { "skipToNext: currentIndex=$currentIndex, targetIndex=$nextIndex" }
            startTrackLocked(nextIndex)
        }
    }

    actual override suspend fun skipToPrevious() {
        Breadcrumbs.playback("Skip to previous")
        lock.withLock {
            if (disposed || currentPlaylist.isEmpty()) return
            val prevIndex = (currentIndex - 1).coerceAtLeast(0)
            logger.d { "skipToPrevious: currentIndex=$currentIndex, targetIndex=$prevIndex" }
            startTrackLocked(prevIndex)
        }
    }

    actual override suspend fun jumpTo(index: Int) {
        lock.withLock {
            if (disposed || index !in currentPlaylist.indices) return
            // Preserve whether the player was running (paused Jam guests stay paused).
            val shouldPlay =
                mutablePlayerState.value == PlayerState.PLAYING ||
                    mutablePlayerState.value == PlayerState.BUFFERING ||
                    mutablePlayerState.value == PlayerState.READY
            startTrackLocked(index, autoPlay = shouldPlay)
        }
    }

    override suspend fun jumpTo(
        index: Int,
        autoPlay: Boolean,
    ) {
        lock.withLock {
            if (disposed || index !in currentPlaylist.indices) return
            startTrackLocked(index, autoPlay = autoPlay)
        }
    }

    /** Switches the main player to [index] and resets per-track state. */
    private fun startTrackLocked(
        index: Int,
        autoPlay: Boolean = true,
    ) {
        val item = currentPlaylist.getOrNull(index) ?: return
        currentIndex = index
        mutableCurrentMediaItem.tryEmit(item)
        mutableDuration.tryEmit(item.duration)
        mutablePosition.tryEmit(Duration.ZERO)
        mutableBufferingPosition.tryEmit(Duration.ZERO)
        completionHandledForUrl = null
        lastReportedError = null
        applyTrackGain(item.url)
        engine.load(item.url, item.protocol.name, 0L, autoPlay)
        loadedUrl = item.url
        mutablePlayerState.tryEmit(if (autoPlay) PlayerState.BUFFERING else PlayerState.PAUSED)
    }

    actual override suspend fun setVolume(volume: Float) {
        lock.withLock {
            if (disposed) return
            val clamped = volume.coerceIn(0f, 1f)
            userVolume = clamped
            engine.setVolume(clamped)
            mutableVolume.tryEmit(clamped)
        }
    }

    actual override suspend fun setPlaybackSpeed(speed: Float) {
        lock.withLock {
            if (disposed) return
            val clamped = speed.coerceIn(0.25f, 4f)
            engine.setPlaybackSpeed(clamped)
            mutablePlaybackSpeed.tryEmit(clamped)
        }
    }

    actual override suspend fun setEqualizer(curve: EqualizerCurve?) {
        lock.withLock {
            if (disposed || curve == appliedEqualizer) return
            appliedEqualizer = curve
            if (curve == null) {
                engine.setEqualizer(emptyList(), 0f, false)
            } else {
                engine.setEqualizer(curve.bandGainsDb, curve.preampDb, true)
            }
        }
    }

    actual override val crossfadeSupport: CrossfadeSupport? =
        object : CrossfadeSupport {
            override suspend fun mainPosition(): Duration =
                lock.withLock {
                    if (disposed) {
                        Duration.ZERO
                    } else {
                        engine
                            .snapshot()
                            .positionMs
                            .coerceAtLeast(0)
                            .milliseconds
                    }
                }

            override suspend fun setMainFadeGain(gain: Float) {
                lock.withLock {
                    if (disposed) return
                    fadeGain = gain.coerceIn(0f, 1f)
                    engine.setFadeGain(fadeGain)
                }
            }

            override suspend fun newTailPlayer(): CrossfadeTailPlayer =
                lock.withLock {
                    RustEngineTailPlayer(engine, mutablePlaybackSpeed.value, trackGain)
                }
        }

    /** The crossfade tail deck of the Rust engine; see `CrossfadeService`. */
    private class RustEngineTailPlayer(
        private val engine: RustAudioEngine,
        private val speed: Float,
        /** The outgoing track keeps the loudness gain it started with. */
        private val trackGain: Float,
    ) : CrossfadeTailPlayer {
        private var released = false

        override suspend fun start(
            item: MediaItem,
            start: Duration,
        ) {
            if (released) return
            engine.tailStart(
                item.url,
                item.protocol.name,
                start.inWholeMilliseconds,
                speed,
                trackGain,
            )
            // Muted until the hand-over resumes it (matches the old tail player's 0 % volume).
            engine.tailSetGain(0f)
        }

        override suspend fun pause() {
            if (!released) engine.tailPause()
        }

        override suspend fun resume() {
            if (!released) engine.tailResume()
        }

        override suspend fun seekTo(position: Duration) {
            if (!released) engine.tailSeekMs(position.inWholeMilliseconds)
        }

        override suspend fun position(): Duration =
            if (released) {
                Duration.ZERO
            } else {
                engine.tailPositionMs().coerceAtLeast(0).milliseconds
            }

        override suspend fun isPlaying(): Boolean = !released && engine.tailIsPlaying()

        override suspend fun isFinished(): Boolean = released || engine.tailIsFinished()

        override suspend fun setGain(gain: Float) {
            if (!released) engine.tailSetGain(gain.coerceIn(0f, 1f))
        }

        override fun release() {
            if (released) return
            released = true
            engine.tailRelease()
        }
    }

    actual override fun isDisposed(): Boolean = lock.withLock { disposed }

    actual override fun dispose() {
        lock.withLock {
            if (disposed) return
            disposed = true
        }

        positionPollingJob?.cancel()
        scope.cancel()

        runCatching { engine.stop() }
        runCatching { engine.destroy() }

        lock.withLock {
            originalPlaylist.clear()
            currentPlaylist.clear()
            currentIndex = -1
            loadedUrl = null
        }

        mutablePlayerState.tryEmit(PlayerState.IDLE)
        mutableCurrentMediaItem.tryEmit(null)
        mutablePlaylist.tryEmit(emptyList())
        mutableDuration.tryEmit(Duration.ZERO)
        mutablePosition.tryEmit(Duration.ZERO)
        mutableBufferingPosition.tryEmit(Duration.ZERO)
    }

    /** Devices as the Rust engine (cpal) lists them (WASAPI endpoints, Core Audio devices, ALSA PCMs). */
    private fun refreshOutputs() {
        if (disposed) return
        lock.withLock {
            if (!disposed) {
                observeOutputDisconnectLocked(engine.snapshot().outputDisconnectCount.toLong())
            }
        }
        val devices =
            runCatching { engine.outputDevices() }
                .getOrNull()
                .orEmpty()
                .map {
                    AudioOutput(
                        it.id,
                        it.name.ifBlank { it.id },
                        audioOutputKind(it.kind),
                    )
                }
        mutableOutputs.value = devices
        val currentId = runCatching { engine.currentOutputId() }.getOrNull() ?: mutableSelectedOutputId.value
        mutableCurrentOutput.value =
            if (currentId != null) {
                devices.firstOrNull { it.id == currentId }
                    ?: AudioOutput(currentId, currentId, AudioOutputKind.OTHER)
            } else {
                null
            }
    }

    actual override val outputControl: AudioOutputControl? =
        object : AudioOutputControl {
            override val outputs: StateFlow<List<AudioOutput>> = mutableOutputs.asStateFlow()
            override val current: StateFlow<AudioOutput?> = mutableCurrentOutput.asStateFlow()
            override val selectedId: StateFlow<String?> = mutableSelectedOutputId.asStateFlow()

            override suspend fun select(id: String?) {
                if (disposed) return
                mutableSelectedOutputId.value = id
                withContext(Dispatchers.IO) {
                    val result = runCatching { engine.selectOutput(id) }
                    result.onFailure { error ->
                        logger.w(error) { "Could not switch audio output to $id" }
                    }
                    // Device enumeration also crosses the engine command channel; keep it off Main.
                    refreshOutputs()
                }
            }
        }

    /** Devices come and go (USB, Bluetooth): look every few seconds, like the libVLC backend did. */
    private fun startOutputPolling() {
        scope.launch {
            while (isActive) {
                runCatching { refreshOutputs() }
                delay(OUTPUT_POLL)
            }
        }
    }

    private fun startPositionPolling() {
        positionPollingJob =
            scope.launch {
                try {
                    // Crossing the UniFFI/JNA bridge allocates native memory, so only poll while the
                    // engine is actually producing audio. Paused/idle/completed decks don't move or
                    // complete on their own and their state changes are emitted by the commands above.
                    mutablePlayerState
                        .map { it == PlayerState.PLAYING || it == PlayerState.BUFFERING || it == PlayerState.READY }
                        .distinctUntilChanged()
                        .collectLatest { active ->
                            if (!active) return@collectLatest
                            while (isActive) {
                                pollEngine()
                                delay(POSITION_POLL)
                            }
                        }
                } catch (e: Throwable) {
                    if (!disposed) {
                        logger.e(e) { "Error in position polling loop" }
                    }
                }
            }
    }

    private fun pollEngine() {
        lock.withLock {
            if (disposed) return
            pollEngineLocked()
        }
    }

    internal fun wasOutputRecentlyDisconnected(windowMs: Long): Boolean {
        if (windowMs <= 0L) return false
        lock.withLock {
            if (!disposed) {
                observeOutputDisconnectLocked(engine.snapshot().outputDisconnectCount.toLong())
            }
            val at = lastOutputDisconnectAtMs
            return at > 0L && (System.currentTimeMillis() - at) in 0L..windowMs
        }
    }

    private fun observeOutputDisconnectLocked(disconnectCount: Long): Boolean {
        if (disconnectCount > lastObservedDisconnectCount) {
            lastObservedDisconnectCount = disconnectCount
            lastOutputDisconnectAtMs = System.currentTimeMillis()
            if (mutablePlayerState.value == PlayerState.PLAYING || mutablePlayerState.value == PlayerState.BUFFERING) {
                logger.i { "Audio output disconnected while playing; pausing playback" }
                engine.pause()
                mutablePlayerState.tryEmit(PlayerState.PAUSED)
                return true
            }
        }
        return false
    }

    private fun pollEngineLocked() {
        val snap = engine.snapshot()
        if (observeOutputDisconnectLocked(snap.outputDisconnectCount.toLong())) {
            return
        }
        snap.error?.let { message ->
            if (message != lastReportedError) {
                lastReportedError = message
                logger.e { "Audio playback error: $message" }
                mutablePlayerState.tryEmit(PlayerState.IDLE)
                mutableError.tryEmit(IllegalStateException("Audio playback error: $message"))
            }
            return
        }
        if (snap.durationMs > 0) {
            mutableDuration.tryEmit(snap.durationMs.milliseconds)
        }
        if (!snap.completed) {
            completionHandledForUrl = null
            when {
                snap.paused -> {
                    mutablePlayerState.tryEmit(PlayerState.PAUSED)
                }

                snap.playing && snap.buffering -> {
                    mutablePlayerState.tryEmit(PlayerState.BUFFERING)
                    mutableBufferingPosition.tryEmit(mutablePosition.value)
                }

                snap.playing -> {
                    mutablePlayerState.tryEmit(PlayerState.PLAYING)
                }

                else -> {
                    mutablePlayerState.tryEmit(PlayerState.IDLE)
                }
            }
            if (snap.playing || snap.paused) {
                mutablePosition.tryEmit(snap.positionMs.coerceAtLeast(0).milliseconds)
            }
            return
        }

        // Natural track end: report completion once, then advance/repeat like the old media list.
        val current =
            mutableCurrentMediaItem.value ?: run {
                mutablePlayerState.tryEmit(PlayerState.IDLE)
                return
            }
        if (mutablePlayerState.value != PlayerState.COMPLETED) {
            mutablePlayerState.tryEmit(PlayerState.COMPLETED)
        }
        if (completionHandledForUrl == current.url) return
        completionHandledForUrl = current.url
        mutablePosition.tryEmit(mutableDuration.value.coerceAtLeast(snap.positionMs.coerceAtLeast(0).milliseconds))
        mutableCompletion.tryEmit(Unit)
        handleNaturalCompletion()
    }

    /** Moves to the next track (or repeats) when a track ends by itself. */
    private fun handleNaturalCompletion() {
        lock.withLock {
            if (disposed || currentPlaylist.isEmpty()) return
            val loop = mutableLoopState.value
            if (loop == LoopState.ONE) {
                val item = currentPlaylist.getOrNull(currentIndex) ?: return
                applyTrackGain(item.url)
                completionHandledForUrl = null
                engine.seekMs(0)
                engine.play()
                mutablePosition.tryEmit(Duration.ZERO)
                mutableBufferingPosition.tryEmit(Duration.ZERO)
                // engine.seekMs restarts from the engine's Playing intent; re-enter an active
                // state so the state-aware polling resumes tracking the looped track.
                mutablePlayerState.tryEmit(PlayerState.PLAYING)
                return
            }
            val nextIndex = currentIndex + 1
            when {
                nextIndex <= currentPlaylist.lastIndex -> startTrackLocked(nextIndex)
                loop == LoopState.ALL -> startTrackLocked(0)
                else -> Unit // end of the queue: stay COMPLETED
            }
        }
    }

    /** Takes [url]'s loudness gain and hands it to the engine. */
    private fun applyTrackGain(url: String?) {
        trackGain = url?.let { trackGainSource?.gainFor(it) } ?: 1f
        engine.setTrackGain(trackGain)
    }

    actual override fun setTrackGainSource(source: TrackGainSource?) {
        lock.withLock {
            if (disposed) return
            trackGainSource = source
            applyTrackGain(currentPlaylist.getOrNull(currentIndex)?.url)
        }
    }

    private companion object {
        private val OUTPUT_POLL = 3.seconds
        private val POSITION_POLL = 250.milliseconds
    }
}

private fun audioOutputKind(kind: String): AudioOutputKind =
    when (kind.lowercase()) {
        "bluetooth" -> AudioOutputKind.BLUETOOTH
        "hdmi" -> AudioOutputKind.HDMI
        "usb" -> AudioOutputKind.USB
        "wired" -> AudioOutputKind.WIRED
        "speaker" -> AudioOutputKind.SPEAKER
        else -> AudioOutputKind.OTHER
    }
