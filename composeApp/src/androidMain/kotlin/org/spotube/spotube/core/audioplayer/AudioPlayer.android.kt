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
import android.media.AudioManager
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
import org.spotube.spotube.widget.WidgetTrace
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
import kotlinx.coroutines.withTimeoutOrNull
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
    private var consecutiveSkips = 0
    private var recoveryJob: Job? = null
    private var sinkWatchdog: Job? = null
    private var ticker = 0L

    /**
     * Where the song was when the app last stopped, so the next process can continue there.
     *
     * Swiping the app out of recents pauses and the ROM then kills the process; the restored queue
     * used to always start the current song at 0. A pause that throws the position away is not a
     * pause.
     */
    private val resumePrefs by lazy {
        appContext.getSharedPreferences("playback_resume", Context.MODE_PRIVATE)
    }

    init {
        // A new player means a new process: the queue is restored but nothing is playing, which
        // is exactly what a swipe-away looked like while the music was still audible.
        WidgetTrace.log(appContext, "audio player created")
        exoPlayer.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                syncPlaybackState(playbackState)
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                prepareIfIdle(playWhenReady)
                syncPlayWhenReady(playWhenReady)
                // The reason separates a user (or widget) request from the player being silenced
                // under us: an audio focus loss pauses without touching the queue, and without
                // this line it looks exactly like playback that simply stopped.
                WidgetTrace.log(
                    appContext,
                    "playWhenReady=$playWhenReady reason=${reasonName(reason)}",
                )
            }

            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                // A new item gets its own retry budget: the previous item's failures must not
                // count against it, or one bad track would drag the next ones into a skip.
                failedAttempts = 0
                syncCurrentItem()
            }

            override fun onPlayerError(error: PlaybackException) {
                _error.tryEmit(error)
                val chain = generateSequence(error.cause) { it.cause }
                    .take(4).joinToString(" <- ")
                WidgetTrace.log(
                    appContext,
                    "player error ${error.errorCodeName}: ${error.message} [$chain] " +
                        "url=${exoPlayer.currentMediaItem?.localConfiguration?.uri}"
                )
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
                // Save the position while it plays, not only on pause: this ROM kills the process
                // the moment the app is swiped away, so a pause-triggered save never runs and the
                // next Play from the widget would restart the song from the beginning.
                if (exoPlayer.isPlaying && (ticker % RESUME_SAVE_EVERY_TICKS) == 0L) {
                    saveResumePosition()
                }
                ticker++
                delay(250)
            }
        }
    }

    /**
     * Play from the widget, the notification or a headset arrives as a media button on the raw
     * ExoPlayer (the media session is built on it), so it never passes through [play]. Media3's
     * play() only sets playWhenReady: an idle player (a restored queue, or one an error left idle)
     * would then stay silent until something else called prepare(). Prepare it here so every entry
     * point behaves like the in-app Play button.
     */
    private fun prepareIfIdle(playWhenReady: Boolean) {
        if (!playWhenReady || disposed) return
        if (exoPlayer.playbackState != Player.STATE_IDLE) return
        if (exoPlayer.mediaItemCount == 0) return // restore has not loaded anything yet
        failedAttempts = 0
        exoPlayer.prepare()
    }

    /**
     * A failed item leaves ExoPlayer idle, and nothing restarts it, so one hiccup (the proxy not
     * ready yet after a cold start, a slow lookup) used to end playback until the user searched
     * the song again. Retry the item a few times, then move on to the next one.
     *
     * Skipping is bounded: when the stream proxy or the audio plugin is down every item fails, and
     * an unbounded skip raced through the whole queue without playing anything ("it skips the
     * song, jumps to another one and stays silent"). After [MAX_CONSECUTIVE_SKIPS] failed items
     * playback stops on the current item instead, so the next Play press retries it.
     */
    private fun recoverFromError(error: PlaybackException) {
        Log.w("AudioPlayer", "Playback error ${error.errorCodeName}; attempt ${failedAttempts + 1}", error)
        failedAttempts++
        recoveryJob?.cancel()
        recoveryJob = scope.launch {
            if (failedAttempts <= MAX_RETRIES) {
                delay(RETRY_DELAY_MS * failedAttempts)
            } else if (exoPlayer.hasNextMediaItem() && consecutiveSkips < MAX_CONSECUTIVE_SKIPS) {
                consecutiveSkips++
                failedAttempts = 0
                WidgetTrace.log(appContext, "skipping item ${exoPlayer.currentMediaItemIndex}")
                Log.w(
                    "AudioPlayer",
                    "Item ${exoPlayer.currentMediaItemIndex} failed $MAX_RETRIES times; skipping " +
                        "($consecutiveSkips/$MAX_CONSECUTIVE_SKIPS)"
                )
                exoPlayer.seekToNextMediaItem()
            } else {
                Log.w("AudioPlayer", "Giving up: too many failed items in a row; staying put")
                return@launch
            }
            if (!disposed && exoPlayer.playbackState == Player.STATE_IDLE) exoPlayer.prepare()
        }
    }

    private fun syncPlaybackState(playbackState: Int) {
        if (playbackState == Player.STATE_READY) {
            WidgetTrace.log(appContext, "player READY at item ${exoPlayer.currentMediaItemIndex}")
            failedAttempts = 0
            consecutiveSkips = 0 // it plays again: the next failure starts a fresh budget
        }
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
            // Play can arrive before the persisted queue has finished restoring: a widget press
            // right after the process was killed. Starting a player that holds no items is what
            // made Play look dead, so wait for the queue instead.
            if (exoPlayer.mediaItemCount == 0 && !disposed) {
                Log.i("AudioPlayer", "Play requested with an empty player; waiting for the queue")
                withTimeoutOrNull(QUEUE_RESTORE_WAIT_MS) {
                    while (!disposed && exoPlayer.mediaItemCount == 0) delay(50)
                }
                Log.i("AudioPlayer", "Queue ready with ${exoPlayer.mediaItemCount} item(s)")
                WidgetTrace.log(appContext, "play(): queue ready with ${exoPlayer.mediaItemCount} item(s)")
            }
            // Ask for the audio focus we are about to need from inside a foreground service.
            // Android 15+ refuses focus to a background app, and Media3 drops the foreground state
            // on every pause, so a Play from the widget used to request it as an ordinary cached
            // process: the request failed, the player still said isPlaying=true, and nothing was
            // audible. Promoting first, on this thread, is the only ordering that holds.
            var foreground = PlaybackService.promoteIfRunning("pre-play")
            if (!foreground && !disposed) {
                // The service may still be starting (a widget press starts it) and its onCreate
                // promotes it; give it a turn before the player asks for focus.
                withTimeoutOrNull(1_500) {
                    while (!disposed && !PlaybackService.promoteIfRunning("pre-play")) delay(100)
                }
                foreground = PlaybackService.promoteIfRunning("pre-play")
            }
            WidgetTrace.log(
                appContext,
                "play(): items=${exoPlayer.mediaItemCount} state=${exoPlayer.playbackState} " +
                    "disposed=$disposed foreground=$foreground")
            // A queue restored after the app was closed, or one whose load failed, sits idle;
            // play() alone would do nothing for it.
            if (exoPlayer.playbackState == Player.STATE_IDLE && exoPlayer.mediaItemCount > 0) {
                failedAttempts = 0
                consecutiveSkips = 0
                exoPlayer.prepare()
            }
            exoPlayer.play()
            WidgetTrace.log(appContext, "play(): requested, playWhenReady=${exoPlayer.playWhenReady}")
            watchFirstSeconds()
        }
    }

    /**
     * Follow a play request for a few seconds and say what the audio output is doing.
     *
     * `isPlaying` only means the player intends to play; it says nothing about the AudioTrack
     * behind it. Sound that never arrives looks identical to a working player in every log we have,
     * and the position is the tell: it advances on the clock the audio sink drives, so a song that
     * "plays" in silence either has a stalled sink or is producing audio nobody can hear (volume,
     * routing, another app holding focus).
     *
     * A stalled sink is re-prepared once: that throws away the AudioTrack and builds a new one,
     * which is what fixes a sink that came up broken after a cold start.
     */
    private fun watchFirstSeconds() {
        sinkWatchdog?.cancel()
        sinkWatchdog = scope.launch {
            var lastPosition = -1L
            var stalls = 0
            var rebuilt = false
            for (sample in 0 until DIAG_SAMPLES) {
                delay(DIAG_INTERVAL_MS)
                if (disposed) return@launch
                val state = exoPlayer.playbackState
                val playing = exoPlayer.isPlaying
                val position = exoPlayer.currentPosition
                WidgetTrace.log(
                    appContext,
                    "diag[$sample] pos=$position state=${playbackStateName(state)} isPlaying=$playing " +
                        "playWhenReady=${exoPlayer.playWhenReady} " +
                        "suppress=${exoPlayer.playbackSuppressionReason} " +
                        "vol=${exoPlayer.volume} ${audioRoute()}",
                )
                if (!playing || state != Player.STATE_READY) {
                    stalls = 0
                    continue
                }
                if (position == lastPosition) stalls++ else stalls = 0
                lastPosition = position
                if (stalls >= 2 && !rebuilt) {
                    rebuilt = true
                    WidgetTrace.log(appContext, "AUDIO STALLED at ${position}ms; rebuilding the audio sink")
                    // stop() would drop the audiotrack *and* the position: hold on to it.
                    exoPlayer.stop()
                    exoPlayer.prepare()
                    exoPlayer.seekTo(position)
                    exoPlayer.play()
                }
            }
            WidgetTrace.log(appContext, "diag: done")
        }
    }

    /** Media volume state, which separates "no sound" from "no audio at all". */
    private fun audioRoute(): String = runCatching {
        val audioManager = appContext.getSystemService(AudioManager::class.java)
        "musicActive=${audioManager?.isMusicActive} " +
            "streamVol=${audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC)}/" +
            "${audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)} " +
            "muted=${audioManager?.isStreamMute(AudioManager.STREAM_MUSIC)}"
    }.getOrDefault("musicActive=?")

    private fun playbackStateName(state: Int): String = when (state) {
        Player.STATE_IDLE -> "IDLE"
        Player.STATE_BUFFERING -> "BUFFERING"
        Player.STATE_READY -> "READY"
        Player.STATE_ENDED -> "ENDED"
        else -> state.toString()
    }

    private fun saveResumePosition() {
        runCatching {
            val url = exoPlayer.currentMediaItem?.mediaId ?: return
            resumePrefs.edit()
                .putString(RESUME_URL_KEY, url)
                .putLong(RESUME_POSITION_KEY, exoPlayer.currentPosition)
                .apply()
        }
    }

    /** The saved position, but only for the very song that was left paused. */
    private fun savedResumePosition(url: String): Long = runCatching {
        if (resumePrefs.getString(RESUME_URL_KEY, null) != url) return 0L
        resumePrefs.getLong(RESUME_POSITION_KEY, 0L).coerceAtLeast(0L)
    }.getOrDefault(0L)

    actual override suspend fun pause() {
        withContext(Dispatchers.Main) {
            exoPlayer.pause()
            saveResumePosition()
            WidgetTrace.log(appContext, "pause() at ${exoPlayer.currentPosition}ms")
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
            // A restored, paused queue continues where it stopped; anything else starts at 0.
            val startAt = if (autoPlay) 0L else savedResumePosition(playlist[safeIndex].url)

            exoPlayer.setMediaItems(exoItems, safeIndex, startAt)
            exoPlayer.prepare()
            if (startAt > 0) {
                WidgetTrace.log(appContext, "load(): resuming at ${startAt}ms of item $safeIndex")
            }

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
        WidgetTrace.log(appContext, "audio player disposed")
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

/**
 * `Player.PLAY_WHEN_READY_CHANGE_REASON_*`: the constants for the transient-loss and playlist
 * cases are not exposed by this Media3 version, so the numbers stay here (they are stable API
 * values). The focus-loss ones are the interesting bit: they pause the song without touching it.
 */
private fun reasonName(reason: Int): String = when (reason) {
    Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST -> "USER_REQUEST"
    Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS -> "AUDIO_FOCUS_LOSS"
    3 -> "FOCUS_LOSS_TRANSIENT"
    4 -> "FOCUS_LOSS_TRANSIENT_CAN_DUCK"
    Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM -> "END_OF_MEDIA_ITEM"
    Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE -> "REMOTE"
    7 -> "PLAYLIST_CHANGED"
    else -> reason.toString()
}

private const val PROXY_TIMEOUT_MS = 45_000
private const val MAX_RETRIES = 2
private const val RETRY_DELAY_MS = 1_500L

// How many items in a row may be skipped after failing, before playback gives up and stays put.
private const val MAX_CONSECUTIVE_SKIPS = 2

// Time to wait for the persisted queue to restore before play() gives up and plays anyway.
private const val QUEUE_RESTORE_WAIT_MS = 15_000L

// Play-request diagnostics: how often to sample the audio output, and for how long.
private const val DIAG_INTERVAL_MS = 900L
private const val DIAG_SAMPLES = 6

private const val RESUME_URL_KEY = "url"
private const val RESUME_POSITION_KEY = "position"

// Save the play position every ~4 s of the 250 ms ticker.
private const val RESUME_SAVE_EVERY_TICKS = 16L
