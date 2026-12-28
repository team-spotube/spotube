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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.Path.Companion.toPath
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.spotube.spotube.core.audioplayer.crossfade.CrossfadeSupport
import org.spotube.spotube.core.audioplayer.crossfade.CrossfadeTailPlayer
import org.spotube.spotube.core.audioplayer.crossfade.libVlcVolumeFor
import org.spotube.spotube.core.audioplayer.equalizer.EqualizerCurve
import org.spotube.spotube.core.audioplayer.output.AudioOutputControl
import org.spotube.spotube.core.audioplayer.output.IosAudioOutputs
import org.spotube.spotube.core.diagnostics.Breadcrumbs
import org.spotube.spotube.modules.settings.SettingsRepository
import kotlin.concurrent.Volatile
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * iOS player. Playback is done by MobileVLCKit through [NativePlayerEngine]; AVPlayer misreports the
 * duration of some fragmented MP4 streams (doubling it, which leaves the second half silent).
 * The engine plays a single URL, so the playlist, loop, shuffle and auto-advance live here.
 */
@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
actual class AudioPlayer actual constructor(
    context: Any,
) : AudioPlayerInterface,
    KoinComponent {
    actual val context: Any = context

    private val engineFactory: NativePlayerEngineFactory =
        checkNotNull(NativePlayerRegistry.factory) {
            "NativePlayerRegistry.factory must be set from Swift before the first AudioPlayer is created"
        }
    private val engine: NativePlayerEngine = engineFactory.create()

    /** The volume the user chose (0..1); the engine gets this times [fadeGain]. */
    private var userVolume = 1f

    /** Crossfade gain on top of [userVolume]; below 1 only while `CrossfadeService` fades. */
    private var fadeGain = 1f

    /** Loudness normalization gain of the current track (`TrackGainSource`), set as it loads. */
    private var trackGain = 1f
    private var trackGainSource: TrackGainSource? = null
    private var appliedEqualizer: EqualizerCurve? = null

    /** Last engine time report and when it came, to tell the position between reports. */
    private val positionClock = EngineClock()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Mutex()
    private val mediaSession = IosMediaSession()
    private val settings: SettingsRepository by inject()

    private var disposed = false

    private val originalPlaylist = mutableListOf<MediaItem>()
    private val currentPlaylist = mutableListOf<MediaItem>()
    private var currentIndex = -1
    private var shuffleEnabled = false

    // The engine holds media only after the first play(); until then a requested start position
    // is kept here and handed over with the media.
    private var engineHasMedia = false
    private var pendingStartMs = 0L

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
    actual override val currentMediaItemFlow: StateFlow<MediaItem?> = mutableCurrentMediaItem.asStateFlow()
    actual override val playlistFlow: StateFlow<List<MediaItem>> = mutablePlaylist.asStateFlow()
    actual override val durationFlow: StateFlow<Duration> = mutableDuration.asStateFlow()
    actual override val positionFlow: StateFlow<Duration> = mutablePosition.asStateFlow()
    actual override val bufferingPositionFlow: StateFlow<Duration> = mutableBufferingPosition.asStateFlow()
    actual override val loopStateFlow: StateFlow<LoopState> = mutableLoopState.asStateFlow()
    actual override val shuffleModeFlow: StateFlow<Boolean> = mutableShuffleMode.asStateFlow()
    actual override val playbackSpeedFlow: StateFlow<Float> = mutablePlaybackSpeed.asStateFlow()
    actual override val volumeFlow: StateFlow<Float> = mutableVolume.asStateFlow()
    actual override val completionFlow: Flow<Unit> = mutableCompletion.asSharedFlow()
    actual override val errorFlow: Flow<Throwable> = mutableError.asSharedFlow()

    private val engineListener =
        object : NativePlayerListener {
            override fun onState(state: NativePlayerState) {
                if (disposed) return
                positionClock.running = state == NativePlayerState.PLAYING
                when (state) {
                    NativePlayerState.IDLE -> {
                        mutablePlayerState.tryEmit(PlayerState.IDLE)
                    }

                    NativePlayerState.OPENING,
                    NativePlayerState.BUFFERING,
                    -> {
                        mutablePlayerState.tryEmit(PlayerState.BUFFERING)
                    }

                    NativePlayerState.PLAYING -> {
                        mutablePlayerState.tryEmit(PlayerState.PLAYING)
                        mediaSession.update(
                            mutableCurrentMediaItem.value,
                            mutablePosition.value.inWholeMilliseconds / 1000.0,
                            mutableDuration.value.inWholeMilliseconds / 1000.0,
                            true,
                        )
                    }

                    NativePlayerState.PAUSED -> {
                        mutablePlayerState.tryEmit(PlayerState.PAUSED)
                        mediaSession.update(
                            mutableCurrentMediaItem.value,
                            mutablePosition.value.inWholeMilliseconds / 1000.0,
                            mutableDuration.value.inWholeMilliseconds / 1000.0,
                            false,
                        )
                    }

                    NativePlayerState.ENDED -> {
                        scope.launch { lock.withLock { onMediaEndedLocked() } }
                    }
                }
            }

            override fun onTime(positionMs: Long) {
                if (disposed || positionMs < 0) return
                positionClock.report(positionMs)
                mutablePosition.tryEmit(positionMs.milliseconds)
                mediaSession.update(
                    mutableCurrentMediaItem.value,
                    positionMs / 1000.0,
                    mutableDuration.value.inWholeMilliseconds / 1000.0,
                    mutablePlayerState.value == PlayerState.PLAYING,
                )
            }

            override fun onDuration(durationMs: Long) {
                if (disposed || durationMs <= 0) return
                mutableDuration.tryEmit(durationMs.milliseconds)
            }

            override fun onError(message: String) {
                if (disposed) return
                mutablePlayerState.tryEmit(PlayerState.IDLE)
                mutableError.tryEmit(IllegalStateException("VLC playback error: $message"))
            }
        }

    init {
        engine.setListener(engineListener)
        mediaSession.configure(
            onPlay = { scope.launch { play() } },
            onPause = { scope.launch { pause() } },
            onSeek = { seconds -> scope.launch { seekTo(seconds.milliseconds) } },
            onNext = { scope.launch { skipToNext() } },
            onPrevious = { scope.launch { skipToPrevious() } },
        )
    }

    /** Loads [currentPlaylist] at [currentIndex] into the engine. Caller holds [lock]. */
    private fun loadCurrentIntoEngineLocked(autoPlay: Boolean) {
        val item = currentPlaylist.getOrNull(currentIndex) ?: return
        val startMs = pendingStartMs
        pendingStartMs = 0L
        engineHasMedia = true
        positionClock.running = false
        positionClock.report(startMs)
        mutablePosition.tryEmit(startMs.milliseconds)
        mutableBufferingPosition.tryEmit(Duration.ZERO)
        mutableDuration.tryEmit(item.duration)
        // The new track's loudness gain, before its audio starts.
        trackGain = trackGainSource?.gainFor(item.url) ?: 1f
        engine.setVolume(engineVolume())
        val bookmark = folderBookmarkFor(item.url)
        engine.load(item.url, autoPlay, startMs, folderBookmark = bookmark?.first, relativePath = bookmark?.second)
    }

    private fun folderBookmarkFor(url: String): Pair<String, String>? {
        if (!url.startsWith('/')) return null
        val path = url.toPath(normalize = true)
        val segments = path.segments
        return settings.userSettings.value.localMediaFolderBookmarks.entries
            .mapNotNull { (rootPath, bookmark) ->
                val root = rootPath.toPath(normalize = true)
                val prefix = root.segments
                if (!root.isAbsolute || segments.size <= prefix.size || segments.take(prefix.size) != prefix) {
                    null
                } else {
                    Triple(prefix.size, bookmark, segments.drop(prefix.size).joinToString("/"))
                }
            }.maxByOrNull { it.first }
            ?.let { it.second to it.third }
    }

    /** Switches to [index] and starts it. Caller holds [lock]. */
    private fun playIndexLocked(index: Int) {
        currentIndex = index
        mutableCurrentMediaItem.tryEmit(currentPlaylist[index])
        pendingStartMs = 0L
        loadCurrentIntoEngineLocked(autoPlay = true)
    }

    private fun onMediaEndedLocked() {
        if (disposed || currentPlaylist.isEmpty()) return
        mutableCompletion.tryEmit(Unit)
        when {
            mutableLoopState.value == LoopState.ONE -> {
                playIndexLocked(currentIndex.coerceAtLeast(0))
            }

            currentIndex < currentPlaylist.lastIndex -> {
                playIndexLocked(currentIndex + 1)
            }

            mutableLoopState.value == LoopState.ALL -> {
                playIndexLocked(0)
            }

            else -> {
                mutablePlayerState.tryEmit(PlayerState.COMPLETED)
                engineHasMedia = false
            }
        }
    }

    actual override suspend fun play() {
        lock.withLock {
            if (disposed || currentPlaylist.isEmpty()) return
            mediaSession.activate()
            if (currentIndex !in currentPlaylist.indices) {
                currentIndex = 0
                mutableCurrentMediaItem.tryEmit(currentPlaylist[0])
            }
            if (engineHasMedia) engine.play() else loadCurrentIntoEngineLocked(autoPlay = true)
        }
    }

    actual override suspend fun pause() {
        lock.withLock {
            if (disposed) return
            engine.pause()
        }
    }

    actual override suspend fun stop() {
        lock.withLock {
            if (disposed) return
            engine.stop()
            mediaSession.deactivate()
            mediaSession.update(
                mutableCurrentMediaItem.value,
                0.0,
                mutableDuration.value.inWholeMilliseconds / 1000.0,
                false,
            )
            engineHasMedia = false
            pendingStartMs = 0L
            mutablePosition.tryEmit(Duration.ZERO)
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
            if (engineHasMedia) {
                engine.seekTo(targetMs)
                // Crossfade reads the extrapolated clock: don't let it run on from before the seek.
                positionClock.report(targetMs)
            } else {
                pendingStartMs = targetMs
            }
            mutablePosition.tryEmit(targetMs.milliseconds)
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
                        listOf(currentItem) + originalPlaylist.filterNot { it.url == currentItem.url }.shuffled()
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

            currentIndex =
                if (currentItem == null) {
                    0
                } else {
                    currentPlaylist.indexOfFirst { it.url == currentItem.url }.takeIf { it >= 0 } ?: 0
                }
            mutableCurrentMediaItem.tryEmit(currentPlaylist.getOrNull(currentIndex))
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

            engine.stop()
            engineHasMedia = false
            pendingStartMs = 0L
            mutablePosition.tryEmit(Duration.ZERO)
            mutableBufferingPosition.tryEmit(Duration.ZERO)

            if (currentPlaylist.isEmpty()) {
                currentIndex = -1
                mutableCurrentMediaItem.tryEmit(null)
                mutablePlayerState.tryEmit(PlayerState.IDLE)
                mutableDuration.tryEmit(Duration.ZERO)
                return
            }

            currentIndex = startPosition.coerceIn(0, currentPlaylist.lastIndex)
            mutableCurrentMediaItem.tryEmit(currentPlaylist[currentIndex])
            mutableDuration.tryEmit(currentPlaylist[currentIndex].duration)
            pendingStartMs = startAt.inWholeMilliseconds
            mutablePosition.tryEmit(startAt)
            mediaSession.update(
                mutableCurrentMediaItem.value,
                startAt.inWholeMilliseconds / 1000.0,
                mutableDuration.value.inWholeMilliseconds / 1000.0,
                false,
            )

            if (autoPlay) {
                loadCurrentIntoEngineLocked(autoPlay = true)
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
            originalPlaylist.addAll(insertIndex.coerceAtMost(originalPlaylist.size), mediaItems)
            currentPlaylist.addAll(insertIndex, mediaItems)
            mutablePlaylist.tryEmit(currentPlaylist.toList())
            if (currentIndex == -1) {
                currentIndex = 0
                mutableCurrentMediaItem.tryEmit(currentPlaylist.firstOrNull())
            }
        }
    }

    actual override suspend fun removeMediaItem(mediaItem: MediaItem) {
        lock.withLock {
            if (disposed || currentPlaylist.isEmpty()) return

            originalPlaylist.removeAll { it.url == mediaItem.url }
            val currentUrl = mutableCurrentMediaItem.value?.url
            val removedCurrent = currentUrl == mediaItem.url
            val removalIndices =
                currentPlaylist
                    .withIndex()
                    .filter { it.value.url == mediaItem.url }
                    .map { it.index }
            if (removalIndices.isEmpty()) return

            // Items before the playing one shift it down, so keep the index on the same item.
            val removedBefore = removalIndices.count { it < currentIndex }
            removalIndices.asReversed().forEach { currentPlaylist.removeAt(it) }
            if (removedCurrent) {
                // It was where the removed track would have started.
                pendingStartMs = 0L
                mutablePosition.tryEmit(Duration.ZERO)
            }

            if (currentPlaylist.isEmpty()) {
                currentIndex = -1
                mutableCurrentMediaItem.tryEmit(null)
                engine.stop()
                engineHasMedia = false
                mutablePlayerState.tryEmit(PlayerState.IDLE)
            } else if (removedCurrent) {
                currentIndex = currentIndex.coerceIn(0, currentPlaylist.lastIndex)
                mutableCurrentMediaItem.tryEmit(currentPlaylist[currentIndex])
                engine.stop()
                engineHasMedia = false
            } else {
                currentIndex = (currentIndex - removedBefore).coerceIn(0, currentPlaylist.lastIndex)
            }

            mutablePlaylist.tryEmit(currentPlaylist.toList())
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
                originalPlaylist.add(toIndex, originalPlaylist.removeAt(fromIndex))
            }

            val currentUrl = mutableCurrentMediaItem.value?.url
            currentIndex = currentUrl?.let { url ->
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
            playIndexLocked((currentIndex + 1).coerceAtMost(currentPlaylist.lastIndex))
        }
    }

    actual override suspend fun skipToPrevious() {
        Breadcrumbs.playback("Skip to previous")
        lock.withLock {
            if (disposed || currentPlaylist.isEmpty()) return
            playIndexLocked((currentIndex - 1).coerceAtLeast(0))
        }
    }

    actual override suspend fun jumpTo(index: Int) {
        lock.withLock {
            if (disposed || index !in currentPlaylist.indices) return
            playIndexLocked(index)
        }
    }

    actual override suspend fun setVolume(volume: Float) {
        lock.withLock {
            if (disposed) return
            val clamped = volume.coerceIn(0f, 1f)
            userVolume = clamped
            engine.setVolume(engineVolume())
            mutableVolume.tryEmit(clamped)
        }
    }

    actual override suspend fun setPlaybackSpeed(speed: Float) {
        lock.withLock {
            if (disposed) return
            val clamped = speed.coerceIn(0.25f, 4f)
            engine.setRate(clamped)
            mutablePlaybackSpeed.tryEmit(clamped)
        }
    }

    actual override suspend fun setEqualizer(curve: EqualizerCurve?) {
        lock.withLock {
            if (disposed) return
            appliedEqualizer = curve
            if (curve == null) {
                engine.setEqualizer(enabled = false, preampDb = 0f, bandGainsDb = FloatArray(0))
            } else {
                engine.setEqualizer(enabled = true, preampDb = curve.libVlcPreampDb, bandGainsDb = curve.bandGainsDb.toFloatArray())
            }
        }
    }

    actual override val outputControl: AudioOutputControl? = IosAudioOutputs(scope)

    /** The engine volume: the user's, times the crossfade gain and the track's loudness gain. */
    private fun engineVolume(): Float = userVolume * libVlcVolumeFor(fadeGain, trackGain)

    actual override fun setTrackGainSource(source: TrackGainSource?) {
        scope.launch {
            lock.withLock {
                if (disposed) return@withLock
                trackGainSource = source
                trackGain = currentPlaylist.getOrNull(currentIndex)?.url?.let { source?.gainFor(it) } ?: 1f
                engine.setVolume(engineVolume())
            }
        }
    }

    actual override val crossfadeSupport: CrossfadeSupport? =
        object : CrossfadeSupport {
            override suspend fun mainPosition(): Duration = positionClock.now(mutablePlaybackSpeed.value)?.milliseconds ?: mutablePosition.value

            override suspend fun setMainFadeGain(gain: Float) {
                lock.withLock {
                    if (disposed) return
                    fadeGain = gain.coerceIn(0f, 1f)
                    engine.setVolume(engineVolume())
                }
            }

            override suspend fun newTailPlayer(): CrossfadeTailPlayer =
                lock.withLock {
                    EngineTailPlayer(appliedEqualizer, mutablePlaybackSpeed.value, trackGain)
                }
        }

    /** A second VLC engine for the end of a crossfaded track; see `CrossfadeService`. */
    private inner class EngineTailPlayer(
        curve: EqualizerCurve?,
        private val speed: Float,
        /** The outgoing track keeps the loudness gain it started with. */
        private val trackGain: Float,
    ) : CrossfadeTailPlayer {
        private val tail: NativePlayerEngine = engineFactory.create()
        private val clock = EngineClock()

        // Set from VLC callbacks on the main queue, read by CrossfadeService on another thread.
        @Volatile
        private var state = NativePlayerState.IDLE

        @Volatile
        private var failed = false

        @Volatile
        private var released = false

        init {
            tail.setListener(
                object : NativePlayerListener {
                    override fun onState(state: NativePlayerState) {
                        this@EngineTailPlayer.state = state
                        clock.running = state == NativePlayerState.PLAYING
                    }

                    override fun onTime(positionMs: Long) {
                        if (positionMs >= 0) clock.report(positionMs)
                    }

                    override fun onDuration(durationMs: Long) = Unit

                    override fun onError(message: String) {
                        failed = true
                    }
                },
            )
            // The engine keeps its volume for the media it loads, so the tail starts silent.
            tail.setVolume(0f)
            tail.setRate(speed)
            if (curve != null) {
                tail.setEqualizer(enabled = true, preampDb = curve.libVlcPreampDb, bandGainsDb = curve.bandGainsDb.toFloatArray())
            }
        }

        override suspend fun start(
            item: MediaItem,
            start: Duration,
        ) {
            if (released) return
            val bookmark = folderBookmarkFor(item.url)
            tail.load(
                item.url,
                autoPlay = true,
                startPositionMs = start.inWholeMilliseconds,
                folderBookmark = bookmark?.first,
                relativePath = bookmark?.second,
            )
        }

        override suspend fun pause() {
            if (!released) tail.pause()
        }

        override suspend fun resume() {
            if (!released) tail.play()
        }

        override suspend fun seekTo(position: Duration) {
            if (released) return
            clock.report(position.inWholeMilliseconds)
            tail.seekTo(position.inWholeMilliseconds)
        }

        override suspend fun position(): Duration = (clock.now(speed) ?: 0L).milliseconds

        override suspend fun isPlaying(): Boolean = !released && state == NativePlayerState.PLAYING

        override suspend fun isFinished(): Boolean = released || failed || state == NativePlayerState.ENDED

        override suspend fun setGain(gain: Float) {
            if (!released) tail.setVolume(userVolume * libVlcVolumeFor(gain, trackGain))
        }

        override fun release() {
            if (released) return
            released = true
            tail.setListener(null)
            tail.destroy()
        }
    }

    actual override fun isDisposed(): Boolean = disposed

    actual override fun dispose() {
        if (disposed) return
        disposed = true
        engine.setListener(null)
        engine.destroy()
        mediaSession.deactivate()
        mediaSession.clear()
        scope.cancel()

        originalPlaylist.clear()
        currentPlaylist.clear()
        currentIndex = -1
        engineHasMedia = false

        mutablePlayerState.tryEmit(PlayerState.IDLE)
        mutableCurrentMediaItem.tryEmit(null)
        mutablePlaylist.tryEmit(emptyList())
        mutableDuration.tryEmit(Duration.ZERO)
        mutablePosition.tryEmit(Duration.ZERO)
        mutableBufferingPosition.tryEmit(Duration.ZERO)
    }
}

/**
 * VLC reports the time a few times a second; between reports this extrapolates from the last one,
 * so a crossfade can line two players up more finely than that.
 */
private class EngineClock {
    /**
     * One immutable reading, swapped whole: written from the main queue (VLC callbacks) and the
     * player, read from `CrossfadeService` on another thread, so the position and the time it was
     * taken at can never be mixed from two different reports.
     */
    private class Reading(
        val positionMs: Long?,
        val at: TimeSource.Monotonic.ValueTimeMark,
        val running: Boolean,
    )

    @Volatile
    private var reading = Reading(null, TimeSource.Monotonic.markNow(), false)

    /** Whether the media is advancing (playing). */
    var running: Boolean
        get() = reading.running
        set(value) {
            // Restart the extrapolation from where it stands, so a pause doesn't count as playing.
            val current = reading
            reading = Reading(current.positionMs?.let { now(current, 1f) }, TimeSource.Monotonic.markNow(), value)
        }

    fun report(positionMs: Long) {
        reading = Reading(positionMs, TimeSource.Monotonic.markNow(), reading.running)
    }

    /** The position now, or null before the first report. */
    fun now(speed: Float): Long? = now(reading, speed)

    private fun now(
        reading: Reading,
        speed: Float,
    ): Long? {
        val base = reading.positionMs ?: return null
        if (!reading.running) return base
        return base + (reading.at.elapsedNow().inWholeMilliseconds * speed).toLong()
    }
}
