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

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import org.spotube.spotube.media.PlaybackService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
actual class AudioPlayer actual constructor(context: Any) : AudioPlayerInterface {

    actual val context: Any = context

    private val appContext: Context = (context as Context).applicationContext

    private fun ensureServiceStarted() {
        // A plain start, never startForegroundService: that obliges the service to call
        // startForeground() within seconds of *every* call, and once Media3 has demoted it
        // on pause nothing does, so the app is killed (ForegroundServiceDidNotStartInTime).
        // Media3's MediaSessionService promotes itself to the foreground when playback starts.
        // Starting from the background (jam sync, remote control) throws; playback still runs
        // in-process without the service, so never let that crash the app.
        try {
            appContext.startService(Intent(appContext, PlaybackService::class.java))
        } catch (e: Exception) {
            Log.w("AudioPlayer", "Failed to start playback service", e)
        }
    }

    // Streams come from the local proxy, which on a cold start (process killed, then Play from the
    // widget) first has to load the audio plugin and look the track up. ExoPlayer's default 8 s
    // timeout fires before that finishes and fails the item as a source error.
    @OptIn(UnstableApi::class)
    private val exoPlayer: ExoPlayer = ExoPlayer.Builder(appContext)
        .setMediaSourceFactory(
            DefaultMediaSourceFactory(
                DefaultDataSource.Factory(
                    appContext,
                    DefaultHttpDataSource.Factory()
                        .setConnectTimeoutMs(PROXY_TIMEOUT_MS)
                        .setReadTimeoutMs(PROXY_TIMEOUT_MS))))
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .setUsage(C.USAGE_MEDIA)
                .build(),
            true
        )
        .setHandleAudioBecomingNoisy(true)
        .build()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var disposed = false

    private val currentPlaylist = mutableListOf<MediaItem>()
    private val originalPlaylist = mutableListOf<MediaItem>()
    private var shuffleEnabled = false
    private val urlIndexMap = mutableMapOf<String, Int>()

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
    actual override val currentMediaItemFlow: StateFlow<MediaItem?> = _currentMediaItem.asStateFlow()
    actual override val playlistFlow: StateFlow<List<MediaItem>> = _playlist.asStateFlow()
    actual override val durationFlow: StateFlow<Duration> = _duration.asStateFlow()
    actual override val positionFlow: StateFlow<Duration> = _position.asStateFlow()
    actual override val bufferingPositionFlow: StateFlow<Duration> = _bufferingPosition.asStateFlow()
    actual override val loopStateFlow: StateFlow<LoopState> = _loopState.asStateFlow()
    actual override val shuffleModeFlow: StateFlow<Boolean> = _shuffleMode.asStateFlow()
    actual override val playbackSpeedFlow: StateFlow<Float> = _playbackSpeed.asStateFlow()
    actual override val volumeFlow: StateFlow<Float> = _volume.asStateFlow()
    actual override val completionFlow: Flow<Unit> = _completion.asSharedFlow()
    actual override val errorFlow: Flow<Throwable> = _error.asSharedFlow()

    private var lastPlaybackState = Player.STATE_IDLE
    private var failedAttempts = 0
    private var recoveryJob: Job? = null

    init {
        exoPlayer.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                syncPlaybackState(playbackState)
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                syncPlayWhenReady(playWhenReady)
            }

            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                syncCurrentItem()
            }

            override fun onPlayerError(error: PlaybackException) {
                _error.tryEmit(error)
                recoverFromError(error)
            }

            override fun onRepeatModeChanged(repeatMode: Int) {
                _loopState.tryEmit(
                    when (repeatMode) {
                        Player.REPEAT_MODE_OFF -> LoopState.NONE
                        Player.REPEAT_MODE_ONE -> LoopState.ONE
                        Player.REPEAT_MODE_ALL -> LoopState.ALL
                        else -> LoopState.NONE
                    }
                )
            }

            override fun onVolumeChanged(volume: Float) {
                _volume.tryEmit(volume)
            }
        })

        scope.launch {
            while (isActive && !disposed) {
                _position.tryEmit(exoPlayer.currentPosition.milliseconds)
                _duration.tryEmit(
                    if (exoPlayer.duration > 0) exoPlayer.duration.milliseconds else Duration.ZERO
                )
                _bufferingPosition.tryEmit(exoPlayer.bufferedPosition.milliseconds)
                delay(250)
            }
        }
    }

    /**
     * A failed item leaves ExoPlayer idle, and nothing restarts it, so one hiccup (the proxy not
     * ready yet after a cold start, a slow lookup) used to end playback until the user searched
     * the song again. Retry the item a couple of times, then move on to the next one.
     */
    private fun recoverFromError(error: PlaybackException) {
        Log.w("AudioPlayer", "Playback error ${error.errorCodeName}; attempt ${failedAttempts + 1}", error)
        failedAttempts++
        recoveryJob?.cancel()
        recoveryJob = scope.launch {
            if (failedAttempts <= MAX_RETRIES) {
                delay(RETRY_DELAY_MS * failedAttempts)
            } else if (exoPlayer.hasNextMediaItem()) {
                failedAttempts = 0
                exoPlayer.seekToNextMediaItem()
            } else {
                return@launch
            }
            if (!disposed && exoPlayer.playbackState == Player.STATE_IDLE) exoPlayer.prepare()
        }
    }

    private fun syncPlaybackState(playbackState: Int) {
        if (playbackState == Player.STATE_READY) failedAttempts = 0
        if (playbackState == Player.STATE_ENDED && lastPlaybackState != Player.STATE_ENDED) {
            _completion.tryEmit(Unit)
            _playerState.tryEmit(PlayerState.COMPLETED)
        }
        lastPlaybackState = playbackState
        if (playbackState != Player.STATE_ENDED) {
            syncPlayWhenReady(exoPlayer.playWhenReady)
        }
    }

    private fun syncPlayWhenReady(playWhenReady: Boolean) {
        val state = when {
            exoPlayer.playbackState == Player.STATE_IDLE -> PlayerState.IDLE
            exoPlayer.playbackState == Player.STATE_BUFFERING -> PlayerState.BUFFERING
            playWhenReady -> PlayerState.PLAYING
            else -> PlayerState.PAUSED
        }
        _playerState.tryEmit(state)
    }

    private fun syncCurrentItem() {
        val index = exoPlayer.currentMediaItemIndex
        _currentMediaItem.tryEmit(
            if (index in currentPlaylist.indices) currentPlaylist[index] else null
        )
    }

    internal val player: ExoPlayer get() = exoPlayer

    private fun MediaItem.toExoMediaItem(): androidx.media3.common.MediaItem {
        return androidx.media3.common.MediaItem.Builder()
            .setMediaId(url)
            .setUri(url)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setArtist(artist)
                    .setAlbumTitle(album)
                    .apply {
                        if (coverBytes != null) {
                            setArtworkData(coverBytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                        } else if (coverURL.isNotBlank()) {
                            setArtworkUri(android.net.Uri.parse(coverURL))
                        }
                    }
                    .build()
            )
            .build()
    }

    actual override suspend fun play() {
        withContext(Dispatchers.Main) {
            ensureServiceStarted()
            // A queue restored after the app was closed, or one whose load failed, sits idle;
            // play() alone would do nothing for it.
            if (exoPlayer.playbackState == Player.STATE_IDLE && exoPlayer.mediaItemCount > 0) {
                failedAttempts = 0
                exoPlayer.prepare()
            }
            exoPlayer.play()
        }
    }

    actual override suspend fun pause() {
        withContext(Dispatchers.Main) {
            exoPlayer.pause()
        }
    }

    actual override suspend fun stop() {
        withContext(Dispatchers.Main) {
            exoPlayer.stop()
            _playerState.tryEmit(PlayerState.IDLE)
        }
    }

    actual override suspend fun seekTo(position: Duration) {
        withContext(Dispatchers.Main) {
            val duration = exoPlayer.duration
            val targetMs = if (duration > 0) {
                position.inWholeMilliseconds.coerceIn(0, duration)
            } else {
                position.inWholeMilliseconds.coerceAtLeast(0)
            }
            exoPlayer.seekTo(targetMs)
            _position.tryEmit(exoPlayer.currentPosition.milliseconds)
        }
    }

    actual override suspend fun loop(state: LoopState) {
        withContext(Dispatchers.Main) {
            val repeatMode = when (state) {
                LoopState.NONE -> Player.REPEAT_MODE_OFF
                LoopState.ONE -> Player.REPEAT_MODE_ONE
                LoopState.ALL -> Player.REPEAT_MODE_ALL
            }
            exoPlayer.repeatMode = repeatMode
            _loopState.tryEmit(state)
        }
    }

    actual override suspend fun shuffle(enabled: Boolean) {
        withContext(Dispatchers.Main) {
            if (disposed || currentPlaylist.isEmpty() || shuffleEnabled == enabled) return@withContext

            val currentIndex = exoPlayer.currentMediaItemIndex
            val current = currentPlaylist.getOrNull(currentIndex) ?: return@withContext

            val rest = if (enabled) {
                originalPlaylist.filterNot { it.url == current.url }.shuffled()
            } else {
                originalPlaylist.filterNot { it.url == current.url }
            }
            // Disabling restores original order around the current item.
            val before = if (enabled) emptyList() else originalPlaylist.takeWhile { it.url != current.url }
            val after = if (enabled) rest else originalPlaylist.dropWhile { it.url != current.url }.drop(1)

            // Reorder in place around the playing item so playback is not interrupted.
            if (currentIndex < exoPlayer.mediaItemCount - 1) {
                exoPlayer.removeMediaItems(currentIndex + 1, exoPlayer.mediaItemCount)
            }
            if (currentIndex > 0) exoPlayer.removeMediaItems(0, currentIndex)
            exoPlayer.addMediaItems(0, before.map { it.toExoMediaItem() })
            exoPlayer.addMediaItems(after.map { it.toExoMediaItem() })

            currentPlaylist.clear()
            currentPlaylist.addAll(before + current + after)
            urlIndexMap.clear()
            currentPlaylist.forEachIndexed { i, item -> urlIndexMap[item.url] = i }

            shuffleEnabled = enabled
            _shuffleMode.tryEmit(enabled)
            _playlist.tryEmit(currentPlaylist.toList())
            syncCurrentItem()
        }
    }

    actual override suspend fun load(
        playlist: List<MediaItem>,
        autoPlay: Boolean,
        startPosition: Int
    ) {
        withContext(Dispatchers.Main) {
            currentPlaylist.clear()
            currentPlaylist.addAll(playlist)
            originalPlaylist.clear()
            originalPlaylist.addAll(playlist)
            shuffleEnabled = false
            _shuffleMode.tryEmit(false)
            urlIndexMap.clear()
            playlist.forEachIndexed { index, item ->
                urlIndexMap[item.url] = index
            }
            _playlist.tryEmit(currentPlaylist.toList())

            if (playlist.isEmpty()) {
                _playerState.tryEmit(PlayerState.IDLE)
                _currentMediaItem.tryEmit(null)
                _position.tryEmit(Duration.ZERO)
                _duration.tryEmit(Duration.ZERO)
                return@withContext
            }

            val exoItems = playlist.map { it.toExoMediaItem() }
            val safeIndex = startPosition.coerceIn(0, exoItems.lastIndex)

            exoPlayer.setMediaItems(exoItems, safeIndex, 0L)
            exoPlayer.prepare()

            if (autoPlay) {
                ensureServiceStarted()
                exoPlayer.playWhenReady = true
            }

            _currentMediaItem.tryEmit(playlist[safeIndex])
        }
    }

    actual override suspend fun addMediaItem(mediaItem: MediaItem) {
        withContext(Dispatchers.Main) {
            currentPlaylist.add(mediaItem)
            originalPlaylist.add(mediaItem)
            urlIndexMap[mediaItem.url] = currentPlaylist.lastIndex
            _playlist.tryEmit(currentPlaylist.toList())
            exoPlayer.addMediaItem(mediaItem.toExoMediaItem())
        }
    }

    actual override suspend fun insertMediaItemAtNextIndex(mediaItem: MediaItem) {
        withContext(Dispatchers.Main) {
            val currentIndex = exoPlayer.currentMediaItemIndex
            val insertIndex = (currentIndex + 1).coerceAtMost(currentPlaylist.size)

            currentPlaylist.add(insertIndex, mediaItem)
            val origCurrent = currentPlaylist.getOrNull(currentIndex)?.let { c -> originalPlaylist.indexOfFirst { it.url == c.url } } ?: -1
            originalPlaylist.add((origCurrent + 1).coerceIn(0, originalPlaylist.size), mediaItem)
            urlIndexMap.clear()
            currentPlaylist.forEachIndexed { index, item ->
                urlIndexMap[item.url] = index
            }
            _playlist.tryEmit(currentPlaylist.toList())

            exoPlayer.addMediaItem(insertIndex, mediaItem.toExoMediaItem())
        }
    }

    actual override suspend fun removeMediaItem(mediaItem: MediaItem) {
        withContext(Dispatchers.Main) {
            val index = urlIndexMap[mediaItem.url] ?: return@withContext
            currentPlaylist.removeAt(index)
            originalPlaylist.removeAll { it.url == mediaItem.url }
            urlIndexMap.clear()
            currentPlaylist.forEachIndexed { i, item ->
                urlIndexMap[item.url] = i
            }
            _playlist.tryEmit(currentPlaylist.toList())
            exoPlayer.removeMediaItem(index)
        }
    }

    actual override suspend fun moveMediaItem(fromIndex: Int, toIndex: Int) {
        withContext(Dispatchers.Main) {
            if (fromIndex !in currentPlaylist.indices || toIndex !in currentPlaylist.indices || fromIndex == toIndex) return@withContext

            val item = currentPlaylist.removeAt(fromIndex)
            currentPlaylist.add(toIndex, item)
            if (!shuffleEnabled && fromIndex in originalPlaylist.indices && toIndex in originalPlaylist.indices) {
                originalPlaylist.add(toIndex, originalPlaylist.removeAt(fromIndex))
            }
            urlIndexMap.clear()
            currentPlaylist.forEachIndexed { i, it ->
                urlIndexMap[it.url] = i
            }
            _playlist.tryEmit(currentPlaylist.toList())

            exoPlayer.moveMediaItem(fromIndex, toIndex)
        }
    }

    actual override suspend fun skipToNext() {
        withContext(Dispatchers.Main) {
            exoPlayer.seekToNextMediaItem()
        }
    }

    actual override suspend fun skipToPrevious() {
        withContext(Dispatchers.Main) {
            exoPlayer.seekToPreviousMediaItem()
        }
    }

    actual override suspend fun jumpTo(index: Int) {
        withContext(Dispatchers.Main) {
            if (index in currentPlaylist.indices) {
                exoPlayer.seekToDefaultPosition(index)
            }
        }
    }

    actual override suspend fun setVolume(volume: Float) {
        withContext(Dispatchers.Main) {
            val clamped = volume.coerceIn(0f, 1f)
            exoPlayer.setVolume(clamped)
            _volume.tryEmit(clamped)
        }
    }

    actual override suspend fun setPlaybackSpeed(speed: Float) {
        withContext(Dispatchers.Main) {
            val clamped = speed.coerceIn(0.25f, 4f)
            exoPlayer.setPlaybackSpeed(clamped)
            _playbackSpeed.tryEmit(clamped)
        }
    }

    actual override fun isDisposed(): Boolean = disposed

    actual override fun dispose() {
        disposed = true
        exoPlayer.release()
        currentPlaylist.clear()
        originalPlaylist.clear()
        urlIndexMap.clear()

        _playerState.tryEmit(PlayerState.IDLE)
        _currentMediaItem.tryEmit(null)
        _playlist.tryEmit(emptyList())
        _duration.tryEmit(Duration.ZERO)
        _position.tryEmit(Duration.ZERO)
        _bufferingPosition.tryEmit(Duration.ZERO)
    }
}

private const val PROXY_TIMEOUT_MS = 45_000
private const val MAX_RETRIES = 2
private const val RETRY_DELAY_MS = 1_500L
