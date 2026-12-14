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

import org.spotube.spotube.core.di.injectLogger
import org.spotube.spotube.core.generated.VLCBundleLoaderGenerated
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.spotube.spotube.core.DebugConfig
import uk.co.caprica.vlcj.factory.MediaPlayerFactory
import uk.co.caprica.vlcj.factory.discovery.NativeDiscovery
import uk.co.caprica.vlcj.medialist.MediaList
import uk.co.caprica.vlcj.player.base.MediaPlayer
import org.spotube.spotube.core.audioplayer.equalizer.EqualizerCurve
import uk.co.caprica.vlcj.player.base.State
import uk.co.caprica.vlcj.player.component.AudioListPlayerComponent
import uk.co.caprica.vlcj.player.list.MediaListPlayer
import uk.co.caprica.vlcj.player.list.PlaybackMode
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import org.spotube.spotube.core.audioplayer.output.AudioOutput
import org.spotube.spotube.core.audioplayer.output.AudioOutputControl
import org.spotube.spotube.core.audioplayer.output.AudioOutputKind
import kotlin.math.abs
import kotlin.math.roundToInt
import org.spotube.spotube.core.audioplayer.crossfade.CrossfadeSupport
import org.spotube.spotube.core.audioplayer.crossfade.libVlcVolumeFor
import org.spotube.spotube.core.audioplayer.crossfade.CrossfadeTailPlayer

@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
actual class AudioPlayer actual constructor(context: Any) : AudioPlayerInterface, KoinComponent {
    actual val context: Any = context

    private val logger by injectLogger<AudioPlayer>()
    private val lock = ReentrantLock()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private var mediaPlayerFactory: MediaPlayerFactory

    private var audioListPlayerComponent: AudioListPlayerComponent

    private var mediaListPlayer: MediaListPlayer
    private var mediaPlayer: MediaPlayer

    /** The curve libVLC currently has, so repeats don't touch the audio pipeline. */
    private var appliedEqualizer: EqualizerCurve? = null

    // Written under `lock`, read from libVLC's event thread and vlcj's submit queue too.

    /** The volume the user chose (0..1); what libVLC gets is this times [fadeGain]. */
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

    /**
     * Limits how many times [volumeChanged] re-enforces [fadedVlcVolume] after a volume or track
     * change, so an audio backend that clamps volume can never trigger an infinite event loop.
     */
    private val volumeReapplyCount = AtomicInteger(0)
    private var mediaList: MediaList

    private val originalPlaylist = mutableListOf<MediaItem>()
    private val currentPlaylist = mutableListOf<MediaItem>()

    private var currentIndex = -1
    private var pendingNextIndex: Int? = null
    private var shuffleEnabled = false
    private var disposed = false
    private var hasStartedPlayback = false
    private var positionPollingJob: Job? = null

    private val _playerState = MutableStateFlow(PlayerState.IDLE)
    private val _currentMediaItem = MutableStateFlow<MediaItem?>(null)
    private val _playlist = MutableStateFlow<List<MediaItem>>(emptyList())
    private val _duration = MutableStateFlow(Duration.ZERO)
    private val _position = MutableStateFlow(Duration.ZERO)
    private val _bufferingPosition = MutableStateFlow(Duration.ZERO)
    private val _loopState = MutableStateFlow(LoopState.NONE)
    private val _shuffleMode = MutableStateFlow(false)
    private val _playbackSpeed = MutableStateFlow(1.0f)
    private val _volume = MutableStateFlow(1.0f)
    private val _completion = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val _error = MutableSharedFlow<Throwable>(extraBufferCapacity = 1)

    actual override val playerStateFlow: StateFlow<PlayerState> = _playerState.asStateFlow()
    actual override val currentMediaItemFlow: StateFlow<MediaItem?> =
        _currentMediaItem.asStateFlow()
    actual override val playlistFlow: StateFlow<List<MediaItem>> = _playlist.asStateFlow()
    actual override val durationFlow: StateFlow<Duration> = _duration.asStateFlow()
    actual override val positionFlow: StateFlow<Duration> = _position.asStateFlow()
    actual override val bufferingPositionFlow: StateFlow<Duration> =
        _bufferingPosition.asStateFlow()
    actual override val loopStateFlow: StateFlow<LoopState> = _loopState.asStateFlow()
    actual override val shuffleModeFlow: StateFlow<Boolean> = _shuffleMode.asStateFlow()
    actual override val playbackSpeedFlow: StateFlow<Float> = _playbackSpeed.asStateFlow()
    actual override val volumeFlow: StateFlow<Float> = _volume.asStateFlow()
    actual override val completionFlow: Flow<Unit> = _completion.asSharedFlow()
    actual override val errorFlow: Flow<Throwable> = _error.asSharedFlow()

    init {
        VLCBundleLoaderGenerated.getVerifiedPath()
        val vlcLogArgs = if (DebugConfig.FORCE_VLC_LOGS) arrayOf("--verbose=2") else emptyArray()
        mediaPlayerFactory = MediaPlayerFactory(
            null as NativeDiscovery?,
            "--no-video",
            "--vout=dummy",
            "--aout=any",
            "--no-osd",
            "--no-snapshot-preview",
            // VLC decodes this far ahead of the speakers, and the equalizer runs before that
            // buffer: the default 1000 ms made equalizer changes audibly late.
            "--network-caching=$VLC_CACHING_MS",
            "--file-caching=$VLC_CACHING_MS",
            *vlcLogArgs
        )
        audioListPlayerComponent = object : AudioListPlayerComponent(mediaPlayerFactory) {
            override fun opening(mediaPlayer: MediaPlayer) {
                _playerState.tryEmit(PlayerState.BUFFERING)
                volumeReapplyCount.set(0)
                mediaPlayer.submit { if (!disposed) mediaPlayer.audio().setVolume(fadedVlcVolume()) }
            }

            override fun buffering(
                mediaPlayer: MediaPlayer,
                newCache: Float
            ) {
                val durationMs = mediaPlayer.status().length()
                _bufferingPosition.tryEmit(
                    if (durationMs > 0) (durationMs * (newCache / 100f)).toLong().milliseconds else Duration.ZERO
                )
                _playerState.tryEmit(if (newCache < 100f) PlayerState.BUFFERING else PlayerState.READY)
            }

            override fun playing(mediaPlayer: MediaPlayer) {
                hasStartedPlayback = true
                _playerState.tryEmit(PlayerState.PLAYING)
                volumeReapplyCount.set(0)
                mediaPlayer.submit { if (!disposed) mediaPlayer.audio().setVolume(fadedVlcVolume()) }
            }

            override fun paused(mediaPlayer: MediaPlayer) {
                _playerState.tryEmit(PlayerState.PAUSED)
            }

            override fun stopped(mediaPlayer: MediaPlayer) {
                _playerState.tryEmit(PlayerState.IDLE)
            }

            override fun finished(mediaPlayer: MediaPlayer) {
                _playerState.tryEmit(PlayerState.COMPLETED)
                _completion.tryEmit(Unit)
            }

            override fun timeChanged(
                mediaPlayer: MediaPlayer,
                newTime: Long
            ) {
                if (newTime >= 0) {
                    _position.tryEmit(newTime.milliseconds)
                }
            }

            override fun mediaDurationChanged(
                mediaPlayer: uk.co.caprica.vlcj.media.Media,
                newDuration: Long
            ) {
                logger.d { "Media duration changed: ${newDuration}ms" }
                if (newDuration > 0) {
                    _duration.tryEmit(newDuration.milliseconds)
                }
            }

            override fun lengthChanged(mediaPlayer: MediaPlayer?, newLength: Long) {
                logger.d { "Media length changed: ${newLength}ms" }
                if (newLength > 0) {
                    _duration.tryEmit(newLength.milliseconds)
                }
            }

            override fun volumeChanged(
                mediaPlayer: MediaPlayer,
                volume: Float
            ) {
                // libVLC emits -1.0 when no audio output is attached; never treat it as a volume.
                if (volume < 0f) return
                // Spotube owns userVolume via setVolume(). libVLC's volumeChanged fires asynchronously
                // with stale values (crossfade steps, previous track's loudness gain, or PulseAudio
                // restoring a tail player's 0% volume onto a newly opened stream). Never overwrite
                // userVolume or emit _volume from here; instead re-enforce the expected output volume.
                val expected = fadedVlcVolume()
                if (abs(normalizeVlcVolume(volume) * 100 - expected) > 1 &&
                    volumeReapplyCount.incrementAndGet() <= MAX_VOLUME_REAPPLIES) {
                    mediaPlayer.submit { if (!disposed) mediaPlayer.audio().setVolume(fadedVlcVolume()) }
                }
            }

            override fun error(mediaPlayer: MediaPlayer) {
                _playerState.tryEmit(PlayerState.IDLE)
                _error.tryEmit(IllegalStateException("VLC encountered a playback error"))
            }

            override fun nextItem(
                mediaListPlayer: uk.co.caprica.vlcj.player.list.MediaListPlayer,
                item: uk.co.caprica.vlcj.media.MediaRef
            ) {
                lock.withLock {
                    val targetIndex = pendingNextIndex ?: run {
                        val currentMrl = runCatching {
                            val media = item.newMedia()
                            try {
                                media.info().mrl()
                            } finally {
                                media.release()
                            }
                        }.getOrNull()

                        if (currentMrl != null) {
                            currentPlaylist.indexOfFirst { it.toMrl() == currentMrl }
                        } else {
                            -1
                        }
                    }

                    if (targetIndex >= 0 && targetIndex < currentPlaylist.size) {
                        logger.d { "nextItem: updating currentIndex from $currentIndex to $targetIndex" }
                        currentIndex = targetIndex
                        _currentMediaItem.tryEmit(currentPlaylist[targetIndex])
                        // The new track's loudness gain, before its audio output opens.
                        applyTrackGainSubmitted(currentPlaylist[targetIndex].url)
                    } else {
                        logger.w { "nextItem: invalid targetIndex=$targetIndex, currentIndex remains $currentIndex" }
                    }

                    pendingNextIndex = null
                }
            }

            override fun mediaListPlayerFinished(mediaListPlayer: uk.co.caprica.vlcj.player.list.MediaListPlayer) {
                _playerState.tryEmit(PlayerState.COMPLETED)
                _completion.tryEmit(Unit)
            }

            override fun stopped(mediaListPlayer: uk.co.caprica.vlcj.player.list.MediaListPlayer) {
                _playerState.tryEmit(PlayerState.IDLE)
            }

            override fun mediaPlayerReady(mediaPlayer: MediaPlayer?) {
                _duration.tryEmit(
                    mediaPlayer?.media()?.info()?.duration()?.milliseconds ?: Duration.ZERO
                )
            }
        }

        mediaListPlayer = audioListPlayerComponent.mediaListPlayer()
        mediaPlayer = audioListPlayerComponent.mediaPlayer()
        mediaList = mediaPlayerFactory.media().newMediaList()

        mediaListPlayer.list().setMediaList(mediaList.newMediaListRef())
        startPositionPolling()
        startOutputPolling()
    }

    actual override suspend fun play() {
        lock.withLock {
            if (disposed || currentPlaylist.isEmpty()) return
            if (currentIndex !in currentPlaylist.indices) {
                currentIndex = 0
            }
            if (hasStartedPlayback) {
                mediaListPlayer.controls().setPause(false)
            } else {
                applyTrackGainDirect(currentPlaylist.getOrNull(currentIndex)?.url)
                mediaListPlayer.controls().play(currentIndex)
            }
        }
    }

    actual override suspend fun pause() {
        lock.withLock {
            if (disposed) return
            mediaListPlayer.controls().pause()
        }
    }

    actual override suspend fun stop() {
        lock.withLock {
            if (disposed) return
            mediaListPlayer.controls().stop()
            hasStartedPlayback = false
            _position.tryEmit(Duration.ZERO)
        }
    }

    actual override suspend fun seekTo(position: Duration) {
        lock.withLock {
            if (disposed) return
            val maxMs = _duration.value.inWholeMilliseconds
            val targetMs = if (maxMs > 0) {
                position.inWholeMilliseconds.coerceIn(0, maxMs)
            } else {
                position.inWholeMilliseconds.coerceAtLeast(0)
            }
            mediaPlayer.controls().setTime(targetMs)
            if (maxMs > 0) {
                mediaPlayer.controls()
                    .setPosition((targetMs.toFloat() / maxMs.toFloat()).coerceIn(0f, 1f))
            }
            _position.tryEmit(targetMs.milliseconds)
        }
    }

    actual override suspend fun loop(state: LoopState) {
        lock.withLock {
            if (disposed) return
            val vlcMode = when (state) {
                LoopState.NONE -> PlaybackMode.DEFAULT
                LoopState.ONE -> PlaybackMode.REPEAT
                LoopState.ALL -> PlaybackMode.LOOP
            }
            mediaListPlayer.controls().setMode(vlcMode)
            _loopState.tryEmit(state)
        }
    }

    actual override suspend fun shuffle(enabled: Boolean) {
        lock.withLock {
            if (disposed || currentPlaylist.isEmpty() || shuffleEnabled == enabled) return

            val currentItem = _currentMediaItem.value

            val rebuilt = if (enabled) {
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
            rebuildVlcMediaListLocked()

            shuffleEnabled = enabled
            _shuffleMode.tryEmit(enabled)
            _playlist.tryEmit(currentPlaylist.toList())

            val nextIndex = when {
                currentItem == null -> if (currentPlaylist.isEmpty()) -1 else 0
                else -> currentPlaylist.indexOfFirst { it.url == currentItem.url }
                    .takeIf { it >= 0 } ?: 0
            }

            currentIndex = nextIndex
            _currentMediaItem.tryEmit(currentPlaylist.getOrNull(nextIndex))
        }
    }

    actual override suspend fun load(
        playlist: List<MediaItem>,
        autoPlay: Boolean,
        startPosition: Int
    ) {
        lock.withLock {
            if (disposed) return

            originalPlaylist.clear()
            originalPlaylist.addAll(playlist)
            currentPlaylist.clear()
            currentPlaylist.addAll(playlist)
            shuffleEnabled = false

            _shuffleMode.tryEmit(false)
            rebuildVlcMediaListLocked()
            _playlist.tryEmit(currentPlaylist.toList())

            if (currentPlaylist.isEmpty()) {
                currentIndex = -1
                _currentMediaItem.tryEmit(null)
                _playerState.tryEmit(PlayerState.IDLE)
                _duration.tryEmit(Duration.ZERO)
                _position.tryEmit(Duration.ZERO)
                _bufferingPosition.tryEmit(Duration.ZERO)
                return
            }

            val normalizedStartPosition = startPosition.coerceIn(0, currentPlaylist.lastIndex)
            currentIndex = normalizedStartPosition
            _currentMediaItem.tryEmit(currentPlaylist[normalizedStartPosition])

            hasStartedPlayback = false
            applyTrackGainDirect(currentPlaylist[normalizedStartPosition].url)
            if (autoPlay) {
                mediaListPlayer.controls().play(normalizedStartPosition)
            } else {
                _playerState.tryEmit(PlayerState.PAUSED)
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
            mediaItems.forEach { mediaList.media().add(it.toMrl()) }
            _playlist.tryEmit(currentPlaylist.toList())
            if (currentIndex == -1) {
                currentIndex = 0
                _currentMediaItem.tryEmit(currentPlaylist.firstOrNull())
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
            mediaList.media().clear()
            currentPlaylist.forEach { item ->
                mediaList.media().add(item.toMrl())
            }
            _playlist.tryEmit(currentPlaylist.toList())
            if (currentIndex == -1) {
                currentIndex = 0
                _currentMediaItem.tryEmit(currentPlaylist.firstOrNull())
            }
        }
    }

    actual override suspend fun removeMediaItem(mediaItem: MediaItem) {
        lock.withLock {
            if (disposed || currentPlaylist.isEmpty()) return

            originalPlaylist.removeAll { it.url == mediaItem.url }
            val removalIndices = currentPlaylist.withIndex()
                .filter { it.value.url == mediaItem.url }
                .map { it.index }

            if (removalIndices.isEmpty()) return

            removalIndices.asReversed().forEach { index ->
                mediaList.media().remove(index)
                currentPlaylist.removeAt(index)
            }

            if (currentPlaylist.isEmpty()) {
                currentIndex = -1
                _currentMediaItem.tryEmit(null)
                mediaListPlayer.controls().stop()
                _playerState.tryEmit(PlayerState.IDLE)
            } else {
                currentIndex = currentIndex.coerceIn(0, currentPlaylist.lastIndex)
                _currentMediaItem.tryEmit(currentPlaylist.getOrNull(currentIndex))
            }

            _playlist.tryEmit(currentPlaylist.toList())
        }
    }

    actual override suspend fun moveMediaItem(fromIndex: Int, toIndex: Int) {
        lock.withLock {
            if (disposed) return
            if (fromIndex !in currentPlaylist.indices || toIndex !in currentPlaylist.indices || fromIndex == toIndex) return

            val item = currentPlaylist.removeAt(fromIndex)
            currentPlaylist.add(toIndex, item)

            if (!shuffleEnabled && fromIndex in originalPlaylist.indices && toIndex in originalPlaylist.indices) {
                val originalItem = originalPlaylist.removeAt(fromIndex)
                originalPlaylist.add(toIndex, originalItem)
            }

            val currentItemUrl = _currentMediaItem.value?.url
            rebuildVlcMediaListLocked()
            currentIndex = currentItemUrl?.let { url ->
                currentPlaylist.indexOfFirst { it.url == url }.takeIf { it >= 0 }
            } ?: currentIndex.coerceIn(0, currentPlaylist.lastIndex)

            _playlist.tryEmit(currentPlaylist.toList())
            _currentMediaItem.tryEmit(currentPlaylist.getOrNull(currentIndex))
        }
    }

    actual override suspend fun skipToNext() {
        lock.withLock {
            if (disposed || currentPlaylist.isEmpty()) return
            val nextIndex = (currentIndex + 1).coerceAtMost(currentPlaylist.lastIndex)
            logger.d { "skipToNext: currentIndex=$currentIndex, targetIndex=$nextIndex" }
            currentIndex = nextIndex
            _currentMediaItem.value = currentPlaylist[nextIndex]
            pendingNextIndex = nextIndex
            applyTrackGainDirect(currentPlaylist[nextIndex].url)
            mediaListPlayer.controls().play(nextIndex)
        }
    }

    actual override suspend fun skipToPrevious() {
        lock.withLock {
            if (disposed || currentPlaylist.isEmpty()) return
            val prevIndex = (currentIndex - 1).coerceAtLeast(0)
            logger.d { "skipToPrevious: currentIndex=$currentIndex, targetIndex=$prevIndex" }
            currentIndex = prevIndex
            _currentMediaItem.value = currentPlaylist[prevIndex]
            pendingNextIndex = prevIndex
            applyTrackGainDirect(currentPlaylist[prevIndex].url)
            mediaListPlayer.controls().play(prevIndex)
        }
    }

    actual override suspend fun jumpTo(index: Int) {
        lock.withLock {
            if (disposed || index !in currentPlaylist.indices) return
            currentIndex = index
            _currentMediaItem.tryEmit(currentPlaylist[index])
            pendingNextIndex = index
            applyTrackGainDirect(currentPlaylist[index].url)
            mediaListPlayer.controls().play(index)
        }
    }

    actual override suspend fun setVolume(volume: Float) {
        lock.withLock {
            if (disposed) return
            val clamped = volume.coerceIn(0f, 1f)
            userVolume = clamped
            volumeReapplyCount.set(0)
            mediaPlayer.audio().setVolume(fadedVlcVolume())
            _volume.tryEmit(clamped)
        }
    }

    actual override suspend fun setPlaybackSpeed(speed: Float) {
        lock.withLock {
            if (disposed) return
            val clamped = speed.coerceIn(0.25f, 4f)
            val updated = mediaPlayer.controls().setRate(clamped)
            if (updated) {
                _playbackSpeed.tryEmit(clamped)
            } else {
                logger.w { "Failed to set VLC playback speed to $clamped" }
            }
        }
    }

    actual override suspend fun setEqualizer(curve: EqualizerCurve?) {
        lock.withLock {
            if (disposed || curve == appliedEqualizer) return
            appliedEqualizer = curve
            if (curve == null) {
                mediaPlayer.audio().setEqualizer(null)
                return
            }
            // Filled in before it is attached: an attached vlcj Equalizer pushes every setter to
            // libVLC on its own, which would apply each change several times.
            val eq = mediaPlayerFactory.equalizer().newEqualizer()
            eq.setPreamp(curve.libVlcPreampDb)
            eq.setAmps(FloatArray(eq.bandCount()) { band -> curve.bandGainsDb.getOrElse(band) { 0f } })
            mediaPlayer.audio().setEqualizer(eq)
        }
    }

    actual override val crossfadeSupport: CrossfadeSupport? = object : CrossfadeSupport {
        override suspend fun mainPosition(): Duration = lock.withLock {
            if (disposed) Duration.ZERO else mediaPlayer.status().time().coerceAtLeast(0).milliseconds
        }

        override suspend fun setMainFadeGain(gain: Float) {
            lock.withLock {
                if (disposed) return
                // Sent on every step, not only on change: each new track opens a new PulseAudio
                // stream, which only gets libVLC's volume if one was set while no stream existed.
                // Otherwise PulseAudio restores the last VLC stream volume (usually full) and the
                // incoming track spikes until the next change.
                fadeGain = gain.coerceIn(0f, 1f)
                volumeReapplyCount.set(0)
                mediaPlayer.audio().setVolume(fadedVlcVolume())
            }
        }

        override suspend fun newTailPlayer(): CrossfadeTailPlayer = lock.withLock {
            VlcTailPlayer(appliedEqualizer, _playbackSpeed.value, trackGain)
        }
    }

    /** A bare libVLC player for the end of a crossfaded track; see `CrossfadeService`. */
    private inner class VlcTailPlayer(
        curve: EqualizerCurve?,
        private val speed: Float,
        /** The outgoing track keeps the loudness gain it started with. */
        private val trackGain: Float) : CrossfadeTailPlayer {
        private val player: MediaPlayer = mediaPlayerFactory.mediaPlayers().newMediaPlayer()
        private var released = false

        init {
            // Silent before any media is opened: libVLC keeps the volume for the output it creates.
            player.audio().setVolume(0)
            // Out of the same device as the main player.
            (currentOutputDevice() ?: _selectedOutputId.value)?.let { player.audio().setOutputDevice(null, it) }
            if (curve != null) {
                val eq = mediaPlayerFactory.equalizer().newEqualizer()
                eq.setPreamp(curve.libVlcPreampDb)
                eq.setAmps(FloatArray(eq.bandCount()) { band -> curve.bandGainsDb.getOrElse(band) { 0f } })
                player.audio().setEqualizer(eq)
            }
        }

        override suspend fun start(item: MediaItem, start: Duration) {
            if (released) return
            val seconds = start.inWholeMilliseconds / 1000.0
            player.media().play(item.toMrl(), ":start-time=$seconds")
            // From the first sample: the tail is prepared before the main player reaches the
            // hand-over, and both must run at the user's rate for the crossing to line up (the
            // main player's rate is already the user's).
            if (speed != 1f) player.controls().setRate(speed)
        }

        override suspend fun pause() {
            if (!released) player.controls().setPause(true)
        }

        override suspend fun resume() {
            if (released) return
            player.controls().setPause(false)
            if (speed != 1f) player.controls().setRate(speed)
        }

        override suspend fun seekTo(position: Duration) {
            if (!released) player.controls().setTime(position.inWholeMilliseconds)
        }

        override suspend fun position(): Duration =
            if (released) Duration.ZERO else player.status().time().coerceAtLeast(0).milliseconds

        override suspend fun isPlaying(): Boolean = !released && player.status().isPlaying

        override suspend fun isFinished(): Boolean =
            released || player.status().state().let { it == State.ENDED || it == State.ERROR || it == State.STOPPED }

        override suspend fun setGain(gain: Float) {
            if (!released) player.audio().setVolume(vlcVolume(userVolume * libVlcVolumeFor(gain, trackGain)))
        }

        override fun release() {
            if (released) return
            released = true
            runCatching { player.controls().stop() }
            runCatching { player.release() }
        }
    }

    actual override fun isDisposed(): Boolean = disposed

    actual override fun dispose() {
        lock.withLock {
            if (disposed) return
            disposed = true
        }

        positionPollingJob?.cancel()
        scope.cancel()

        runCatching { mediaListPlayer.controls().stop() }
        runCatching { mediaList.release() }
        runCatching { audioListPlayerComponent.release() }
        runCatching { mediaPlayerFactory.release() }

        lock.withLock {
            originalPlaylist.clear()
            currentPlaylist.clear()
            currentIndex = -1
            hasStartedPlayback = false
        }

        _playerState.tryEmit(PlayerState.IDLE)
        _currentMediaItem.tryEmit(null)
        _playlist.tryEmit(emptyList())
        _duration.tryEmit(Duration.ZERO)
        _position.tryEmit(Duration.ZERO)
        _bufferingPosition.tryEmit(Duration.ZERO)
    }

    private fun rebuildVlcMediaListLocked() {
        val oldList = mediaList
        mediaList = mediaPlayerFactory.media().newMediaList()
        currentPlaylist.forEach { mediaItem ->
            mediaList.media().add(mediaItem.toMrl())
        }
        mediaListPlayer.list().setMediaList(mediaList.newMediaListRef())
        oldList.release()
    }

    private val _outputs = MutableStateFlow<List<AudioOutput>>(emptyList())
    private val _currentOutput = MutableStateFlow<AudioOutput?>(null)
    private val _selectedOutputId = MutableStateFlow<String?>(null)

    /** The device libVLC plays to right now (only known while it has an audio output open). */
    private fun currentOutputDevice(): String? =
        runCatching { mediaPlayer.audio().outputDevice() }.getOrNull()?.takeIf { it.isNotBlank() }

    /**
     * Sound devices as libVLC lists them (PulseAudio/PipeWire sinks, WASAPI endpoints, Core Audio
     * devices). There is no "follow the system" entry: once a device is picked libVLC can't be
     * told to go back to the default, so the list is the devices themselves.
     */
    private fun refreshOutputs() {
        if (disposed) return
        val devices = runCatching { mediaPlayer.audio().outputDevices() }.getOrNull().orEmpty()
            .filter { !it.deviceId.isNullOrBlank() }
            .map { AudioOutput(it.deviceId, it.longName?.takeIf { name -> name.isNotBlank() } ?: it.deviceId, desktopOutputKind(it.deviceId, it.longName)) }
        _outputs.value = devices
        val currentId = currentOutputDevice() ?: _selectedOutputId.value
        if (currentId != null) {
            _currentOutput.value = devices.firstOrNull { it.id == currentId }
                ?: AudioOutput(currentId, currentId, desktopOutputKind(currentId, null))
        }
    }

    actual override val outputControl: AudioOutputControl? = object : AudioOutputControl {
        override val outputs: StateFlow<List<AudioOutput>> = _outputs.asStateFlow()
        override val current: StateFlow<AudioOutput?> = _currentOutput.asStateFlow()
        override val selectedId: StateFlow<String?> = _selectedOutputId.asStateFlow()

        override suspend fun select(id: String?) {
            lock.withLock {
                if (disposed || id == null) return
                _selectedOutputId.value = id
                // Applies now if an output is open, otherwise to the next one libVLC opens.
                mediaPlayer.audio().setOutputDevice(null, id)
            }
            refreshOutputs()
        }
    }

    /** Devices come and go (USB, Bluetooth) and the system may move the stream: look every few seconds. */
    private fun startOutputPolling() {
        scope.launch {
            while (isActive) {
                runCatching { refreshOutputs() }
                delay(OUTPUT_POLL)
            }
        }
    }

    private fun startPositionPolling() {
        positionPollingJob = scope.launch {
            try {
                while (isActive) {
                    if (!disposed) {
                        val status = mediaPlayer.status()
                        val time = status.time()
                        val duration = status.length()
                        if (time >= 0) {
                            _position.tryEmit(time.milliseconds)
                        }
                        if (duration > 0) {
                            _duration.tryEmit(duration.milliseconds)
                        }
                        _playerState.tryEmit(status.state().toPlayerState())
                    }
                    delay(250.milliseconds)
                }
            } catch (e: Throwable) {
                if (!disposed) {
                    logger.e(e) { "Error in position polling loop" }
                }
            }
        }
    }

    private fun State.toPlayerState(): PlayerState {
        return when (this) {
            State.NOTHING_SPECIAL -> PlayerState.IDLE
            State.OPENING -> PlayerState.BUFFERING
            State.BUFFERING -> PlayerState.BUFFERING
            State.PLAYING -> PlayerState.PLAYING
            State.PAUSED -> PlayerState.PAUSED
            State.STOPPED -> PlayerState.IDLE
            State.ENDED -> PlayerState.COMPLETED
            State.ERROR -> PlayerState.IDLE
        }
    }

    private fun MediaItem.toMrl(): String {
        return url
    }

    /** The main player's libVLC volume for the user's volume, the crossfade gain and the track's loudness gain. */
    private fun fadedVlcVolume(): Int = vlcVolume(userVolume * libVlcVolumeFor(fadeGain, trackGain))

    /** libVLC volume in percent; above 100 % only for a track's loudness boost. */
    private fun vlcVolume(volume: Float): Int = (volume.coerceIn(0f, 2f) * 100).roundToInt()

    /** libVLC reports a fraction (1 = 100 %, up to 2 with a boost) or, from some outputs, percent. */
    private fun normalizeVlcVolume(rawVolume: Float): Float {
        return if (rawVolume <= 2.5f) {
            rawVolume.coerceIn(0f, 2f)
        } else {
            (rawVolume / 100f).coerceIn(0f, 2f)
        }
    }

    /** Takes [url]'s loudness gain and sends the resulting volume synchronously (caller not on libVLC event thread). */
    private fun applyTrackGainDirect(url: String?) {
        trackGain = url?.let { trackGainSource?.gainFor(it) } ?: 1f
        volumeReapplyCount.set(0)
        mediaPlayer.audio().setVolume(fadedVlcVolume())
    }

    /** Takes [url]'s loudness gain and submits the volume change off libVLC's event thread. */
    private fun applyTrackGainSubmitted(url: String?) {
        trackGain = url?.let { trackGainSource?.gainFor(it) } ?: 1f
        volumeReapplyCount.set(0)
        mediaPlayer.submit { if (!disposed) mediaPlayer.audio().setVolume(fadedVlcVolume()) }
    }

    actual override fun setTrackGainSource(source: TrackGainSource?) {
        lock.withLock {
            if (disposed) return
            trackGainSource = source
            applyTrackGainDirect(currentPlaylist.getOrNull(currentIndex)?.url)
        }
    }

    private companion object {
        /** Input buffering in ms; also the delay before an equalizer change is heard. */
        const val VLC_CACHING_MS = 300

        private val OUTPUT_POLL = 3.seconds

        /** Max volume corrections per intentional change/stream start so a clamping backend can't loop. */
        private const val MAX_VOLUME_REAPPLIES = 5
    }
}

/** A best guess from the device id and name libVLC gives (PulseAudio sink names, WASAPI names...). */
private fun desktopOutputKind(id: String, name: String?): AudioOutputKind {
    val text = (id + " " + name.orEmpty()).lowercase()
    return when {
        "bluez" in text || "bluetooth" in text -> AudioOutputKind.BLUETOOTH
        "hdmi" in text || "displayport" in text -> AudioOutputKind.HDMI
        "usb" in text -> AudioOutputKind.USB
        "headphone" in text || "headset" in text -> AudioOutputKind.WIRED
        "speaker" in text || "analog" in text || "built-in" in text -> AudioOutputKind.SPEAKER
        else -> AudioOutputKind.OTHER
    }
}
