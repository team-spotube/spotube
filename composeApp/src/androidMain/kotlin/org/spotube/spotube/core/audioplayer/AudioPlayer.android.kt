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
import androidx.annotation.OptIn
import co.touchlab.kermit.Logger
import android.content.Intent
import android.media.AudioAttributes as PlatformAudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.common.Timeline
import android.os.Handler
import android.os.Looper
import java.util.concurrent.ConcurrentHashMap
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import org.spotube.spotube.core.audioplayer.crossfade.CROSSFADE_HAND_OVER
import org.spotube.spotube.core.audioplayer.crossfade.CrossfadeSupport
import org.spotube.spotube.core.audioplayer.output.AndroidAudioOutputs
import org.spotube.spotube.core.audioplayer.output.AudioOutputControl
import org.spotube.spotube.core.audioplayer.crossfade.CrossfadeTailPlayer
import org.spotube.spotube.core.audioplayer.crossfade.crossfadeInGain
import org.spotube.spotube.core.audioplayer.crossfade.crossfadeOutGain
import org.spotube.spotube.core.diagnostics.Breadcrumbs
import org.spotube.spotube.core.audioplayer.equalizer.EqualizerCurve
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import org.spotube.spotube.media.PlaybackService
import org.spotube.spotube.widget.WidgetTrace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
actual class AudioPlayer actual constructor(context: Any) : AudioPlayerInterface {

    actual val context: Any = context

    private val logger = Logger.withTag("AudioPlayer")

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

    private val audioManager: AudioManager =
        appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private var userVolume: Float = 1.0f

    /** The last volume [applyVolume] gave ExoPlayer, to tell our changes from the user's. */
    private var appliedVolume: Float = 1.0f

    /**
     * User volume and ducking combined. Main thread. Crossfade gain is never part of it: it goes into
     * the decoded audio ([EqualizerAudioProcessor]) because some devices ignore the output volume.
     */
    private fun outputVolume(): Float =
        (userVolume * if (isDucked) DUCK_VOLUME_MULTIPLIER else 1f).coerceIn(0f, 1f)

    private fun applyVolume() {
        appliedVolume = outputVolume()
        exoPlayer.volume = appliedVolume
    }
    private var isDucked: Boolean = false
    private var pausedByTransientFocusLoss: Boolean = false
    private var audioFocusRequest: AudioFocusRequest? = null

    private val audioFocusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        scope.launch {
            if (disposed) return@launch
            when (focusChange) {
                AudioManager.AUDIOFOCUS_GAIN -> {
                    isDucked = false
                    applyVolume()
                    if (pausedByTransientFocusLoss) {
                        pausedByTransientFocusLoss = false
                        exoPlayer.play()
                    }
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    if (exoPlayer.isPlaying) {
                        isDucked = true
                        applyVolume()
                    }
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    if (exoPlayer.isPlaying) {
                        pausedByTransientFocusLoss = true
                        exoPlayer.pause()
                    }
                }
                AudioManager.AUDIOFOCUS_LOSS -> {
                    pausedByTransientFocusLoss = false
                    isDucked = false
                    applyVolume()
                    exoPlayer.pause()
                }
            }
        }
    }

    private fun requestAudioFocus(): Boolean {
        val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request = audioFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    PlatformAudioAttributes.Builder()
                        .setUsage(PlatformAudioAttributes.USAGE_MEDIA)
                        .setContentType(PlatformAudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener(audioFocusChangeListener)
                .build()
                .also { audioFocusRequest = it }
            audioManager.requestAudioFocus(request)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                audioFocusChangeListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN
            )
        }
        return result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonAudioFocus() {
        isDucked = false
        pausedByTransientFocusLoss = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(audioFocusChangeListener)
        }
    }

    @OptIn(UnstableApi::class)
    private val equalizerProcessor = EqualizerAudioProcessor()

    /** Player urls by playlist period uid, for the renderer to name the track starting. Main thread writes. */
    private val periodUrls = ConcurrentHashMap<Any, String>()

    @Volatile
    private var trackGainSource: TrackGainSource? = null

    /** The renderer started a track it couldn't name yet; the transition listener sets its gain. */
    @Volatile
    private var trackGainMissed = false

    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * How long a crossfade tail takes from `play()` to being heard on this device, learned from each
     * hand-over: it's started that much early so it lines up with the main player.
     */
    @Volatile
    private var tailStartLatencyMs = 100L

    /**
     * The default renderers, with [equalizerProcessor] in the audio sink's processing chain and an
     * audio renderer that sets each track's loudness gain as its audio starts.
     */
    @OptIn(UnstableApi::class)
    private val renderersFactory = object : DefaultRenderersFactory(appContext) {
        override fun buildAudioRenderers(
            context: Context,
            extensionRendererMode: Int,
            mediaCodecSelector: MediaCodecSelector,
            enableDecoderFallback: Boolean,
            audioSink: AudioSink,
            eventHandler: Handler,
            eventListener: AudioRendererEventListener,
            out: ArrayList<Renderer>
        ) {
            out.add(TrackAwareAudioRenderer(
                context, codecAdapterFactory, mediaCodecSelector, enableDecoderFallback,
                eventHandler, eventListener, audioSink) { uid ->
                // Unknown only if the timeline hasn't reached the main thread yet; then the
                // transition listener applies it a moment later.
                val url = periodUrls[uid]
                if (url != null) equalizerProcessor.trackGain = trackGainSource?.gainFor(url) ?: 1f
                trackGainMissed = url == null
            })
        }

        override fun buildAudioSink(
            context: Context,
            enableFloatOutput: Boolean,
            enableAudioOutputPlaybackParams: Boolean
        ): AudioSink = DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
            .setAudioProcessors(arrayOf(equalizerProcessor))
            .build()
    }

    // Streams come from the local proxy, which on a cold start (process killed, then Play from the
    // widget) first has to load the audio plugin and look the track up. ExoPlayer's default 8 s
    // timeout fires before that finishes and fails the item as a source error.
    @OptIn(UnstableApi::class)
    private val exoPlayer: ExoPlayer = ExoPlayer.Builder(appContext, renderersFactory)
        .setMediaSourceFactory(ProtocolAwareMediaSourceFactory(
            DefaultMediaSourceFactory(
                DefaultDataSource.Factory(
                    appContext,
                    DefaultHttpDataSource.Factory()
                        .setConnectTimeoutMs(PROXY_TIMEOUT_MS)
                        .setReadTimeoutMs(PROXY_TIMEOUT_MS)))))
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .setUsage(C.USAGE_MEDIA)
                .build(),
            // Managed explicitly above so transient screen lock/unlock sounds never leave volume
            // stuck or jumping on devices with wired/DAC outputs (#3182).
            false
        )
        .setHandleAudioBecomingNoisy(true)
        .build()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val androidOutputs = AndroidAudioOutputs(audioManager, scope) { device ->
        exoPlayer.setPreferredAudioDevice(device)
    }

    actual override val outputControl: AudioOutputControl? = androidOutputs

    actual override fun setTrackGainSource(source: TrackGainSource?) {
        trackGainSource = source
        // The current track takes it now (heard after ExoPlayer's queued audio, under a second).
        mainHandler.post {
            val url = exoPlayer.currentMediaItem?.mediaId
            equalizerProcessor.trackGain = url?.let { source?.gainFor(it) } ?: 1f
        }
    }

    /** Maps every playlist period to its item's url. Main thread. */
    private fun refreshPeriodUrls(timeline: Timeline) {
        val period = Timeline.Period()
        val window = Timeline.Window()
        val urls = HashMap<Any, String>()
        for (index in 0 until timeline.periodCount) {
            timeline.getPeriod(index, period, true)
            val uid = period.uid ?: continue
            timeline.getWindow(period.windowIndex, window)
            urls[uid] = window.mediaItem.mediaId
        }
        periodUrls.keys.retainAll(urls.keys)
        periodUrls.putAll(urls)
    }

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
                if (playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) {
                    claimFocusForPlay()
                }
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
                syncCurrentItem()
                if (trackGainMissed) {
                    trackGainMissed = false
                    equalizerProcessor.trackGain = mediaItem?.mediaId?.let { trackGainSource?.gainFor(it) } ?: 1f
                }
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                refreshPeriodUrls(timeline)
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
                // Our own ducking isn't the user's volume.
                if (!isDucked && volume != appliedVolume) {
                    userVolume = volume
                    _volume.tryEmit(volume)
                }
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
        exoPlayer.prepare()
    }

    /**
     * A car, a Bluetooth player or a headset starts playback on the raw ExoPlayer, so it never
     * passes through [play] and would play without audio focus. Without focus nothing tells us
     * when a navigation app takes the audio: the song runs on unheard and never comes back.
     */
    private fun claimFocusForPlay() {
        if (disposed) return
        // Android 15+ only grants focus to a foreground app or service.
        PlaybackService.promoteIfRunning("external play")
        if (requestAudioFocus()) {
            isDucked = false
            pausedByTransientFocusLoss = false
            applyVolume()
        } else {
            WidgetTrace.log(appContext, "audio focus refused; pausing")
            exoPlayer.pause()
        }
    }

    private fun syncPlaybackState(playbackState: Int) {
        if (playbackState == Player.STATE_READY) {
            WidgetTrace.log(appContext, "player READY at item ${exoPlayer.currentMediaItemIndex}")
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
            // Also while it loads or after it failed: "buffering" means the user is waiting for
            // sound, and playback recovery starts a track that fails in that state.
            !playWhenReady && exoPlayer.mediaItemCount > 0 -> PlayerState.PAUSED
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
                exoPlayer.prepare()
            }
            if (requestAudioFocus()) {
                isDucked = false
                pausedByTransientFocusLoss = false
                applyVolume()
                if (exoPlayer.playbackState == Player.STATE_IDLE && exoPlayer.mediaItemCount > 0) {
                    exoPlayer.prepare()
                }
                exoPlayer.play()
            }
            WidgetTrace.log(
                appContext,
                "play(): requested, playWhenReady=${exoPlayer.playWhenReady}")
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
            pausedByTransientFocusLoss = false
            exoPlayer.pause()
            saveResumePosition()
            WidgetTrace.log(appContext, "pause() at ${exoPlayer.currentPosition}ms")
        }
    }

    actual override suspend fun stop() {
        withContext(Dispatchers.Main) {
            exoPlayer.stop()
            abandonAudioFocus()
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
                exoPlayer.stop()
                exoPlayer.clearMediaItems()
                abandonAudioFocus()
                _playerState.tryEmit(PlayerState.IDLE)
                _currentMediaItem.tryEmit(null)
                _position.tryEmit(Duration.ZERO)
                _duration.tryEmit(Duration.ZERO)
                _bufferingPosition.tryEmit(Duration.ZERO)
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
                if (requestAudioFocus()) {
                    isDucked = false
                    pausedByTransientFocusLoss = false
                    applyVolume()
                    exoPlayer.playWhenReady = true
                }
            }

            _currentMediaItem.tryEmit(playlist[safeIndex])
        }
    }

    actual override suspend fun addMediaItem(mediaItem: MediaItem) {
        addMediaItems(listOf(mediaItem))
    }

    actual override suspend fun addMediaItems(mediaItems: List<MediaItem>) {
        if (mediaItems.isEmpty()) return
        withContext(Dispatchers.Main) {
            val startIdx = currentPlaylist.size
            currentPlaylist.addAll(mediaItems)
            originalPlaylist.addAll(mediaItems)
            mediaItems.forEachIndexed { offset, item ->
                urlIndexMap[item.url] = startIdx + offset
            }
            _playlist.tryEmit(currentPlaylist.toList())
            exoPlayer.addMediaItems(mediaItems.map { it.toExoMediaItem() })
        }
    }

    actual override suspend fun insertMediaItemAtNextIndex(mediaItem: MediaItem) {
        insertMediaItemsAtNextIndex(listOf(mediaItem))
    }

    actual override suspend fun insertMediaItemsAtNextIndex(mediaItems: List<MediaItem>) {
        if (mediaItems.isEmpty()) return
        withContext(Dispatchers.Main) {
            val currentIndex = exoPlayer.currentMediaItemIndex
            val insertIndex = (currentIndex + 1).coerceAtMost(currentPlaylist.size)

            currentPlaylist.addAll(insertIndex, mediaItems)
            val origCurrent = currentPlaylist.getOrNull(currentIndex)?.let { c -> originalPlaylist.indexOfFirst { it.url == c.url } } ?: -1
            originalPlaylist.addAll((origCurrent + 1).coerceIn(0, originalPlaylist.size), mediaItems)
            urlIndexMap.clear()
            currentPlaylist.forEachIndexed { index, item ->
                urlIndexMap[item.url] = index
            }
            _playlist.tryEmit(currentPlaylist.toList())

            exoPlayer.addMediaItems(insertIndex, mediaItems.map { it.toExoMediaItem() })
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
        Breadcrumbs.playback("Skip to next")
        withContext(Dispatchers.Main) {
            exoPlayer.seekToNextMediaItem()
        }
    }

    actual override suspend fun skipToPrevious() {
        Breadcrumbs.playback("Skip to previous")
        withContext(Dispatchers.Main) {
            exoPlayer.seekToPreviousMediaItem()
        }
    }

    actual override suspend fun jumpTo(index: Int) {
        withContext(Dispatchers.Main) {
            if (index in currentPlaylist.indices) {
                exoPlayer.seekToDefaultPosition(index)
                if (exoPlayer.playbackState == Player.STATE_IDLE) {
                    exoPlayer.prepare()
                }
            }
        }
    }

    override suspend fun jumpTo(index: Int, autoPlay: Boolean) {
        withContext(Dispatchers.Main) {
            if (index !in currentPlaylist.indices) return@withContext
            val needsRePrepare = exoPlayer.playbackState == Player.STATE_IDLE ||
                (exoPlayer.playbackState == Player.STATE_BUFFERING && exoPlayer.currentMediaItemIndex == index)
            if (needsRePrepare) {
                if (exoPlayer.playbackState != Player.STATE_IDLE) {
                    exoPlayer.stop()
                }
                exoPlayer.seekToDefaultPosition(index)
                exoPlayer.prepare()
            } else {
                exoPlayer.seekToDefaultPosition(index)
            }
            if (autoPlay) {
                ensureServiceStarted()
                if (requestAudioFocus()) {
                    isDucked = false
                    pausedByTransientFocusLoss = false
                    applyVolume()
                    exoPlayer.play()
                }
            }
        }
    }

    actual override suspend fun setVolume(volume: Float) {
        withContext(Dispatchers.Main) {
            val clamped = volume.coerceIn(0f, 1f)
            userVolume = clamped
            applyVolume()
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

    @OptIn(UnstableApi::class)
    actual override suspend fun setEqualizer(curve: EqualizerCurve?) {
        equalizerProcessor.setCurve(curve)
    }

    actual override val crossfadeSupport: CrossfadeSupport? = object : CrossfadeSupport {
        override suspend fun mainPosition(): Duration = withContext(Dispatchers.Main) {
            if (disposed) Duration.ZERO else exoPlayer.currentPosition.coerceAtLeast(0).milliseconds
        }

        // Gains are planned by position (planHandOver); live calls only matter to end the crossfade.
        @OptIn(UnstableApi::class)
        override suspend fun setMainFadeGain(gain: Float) {
            if (gain >= 1f) equalizerProcessor.clearEnvelopes()
        }

        override val handOverLead: Duration get() = TAIL_START_LEAD

        /**
         * Gain is applied to decoded audio queued well ahead of what's heard, so the hand-over can't
         * be steered live. Both players must also be heard at the same moment of the track when they
         * cross, or the music jumps by the difference. So the silent tail is first lined up with the
         * main player: parked just ahead of it and started as the main player gets there (by this
         * device's measured start-up delay), then any offset left is closed by briefly changing the
         * tail's speed (it's silent, so that can't be heard) and measured again. Both are then
         * scheduled by position at a point safely ahead of anything already queued: the main player
         * ducks out while the tail ducks in over the same moment.
         */
        @OptIn(UnstableApi::class)
        override suspend fun handOver(
            tail: CrossfadeTailPlayer,
            at: Duration,
            end: Duration,
            fadeIn: Duration,
            fadeOutFrom: Duration,
            fadeInFrom: Duration): Boolean? {
            val exoTail = tail as? ExoTailPlayer ?: return null
            val mainIndex = withContext(Dispatchers.Main) { exoPlayer.currentMediaItemIndex }
            val baseSpeed = withContext(Dispatchers.Main) { exoPlayer.playbackParameters.speed }
            suspend fun mainStillOn(): Boolean = withContext(Dispatchers.Main) {
                !disposed && exoPlayer.currentMediaItemIndex == mainIndex && exoPlayer.isPlaying
            }
            suspend fun mainPositionMs(): Long = withContext(Dispatchers.Main) { exoPlayer.currentPosition }

            // How far ahead (positive) or behind the tail is heard: the median of a few readings.
            suspend fun measureOffset(): Long? {
                val offsets = mutableListOf<Long>()
                repeat(OFFSET_SAMPLES) {
                    if (!mainStillOn() || exoTail.isFinished()) return null
                    offsets += withContext(Dispatchers.Main) { exoTail.player.currentPosition - exoPlayer.currentPosition }
                    delay(OFFSET_SAMPLE_INTERVAL)
                }
                return offsets.sorted()[offsets.size / 2]
            }

            // 1. Park the tail a little ahead of the main player and start it as the main player gets there.
            val parkMs = mainPositionMs() + TAIL_PARK_AHEAD_MS
            if (!exoTail.parkAt(parkMs)) {
                logger.w { "Crossfade hand-over aborted: tail failed to park at $parkMs ms" }
                return false
            }
            while (mainPositionMs() < parkMs - tailStartLatencyMs) {
                if (!mainStillOn()) {
                    logger.w { "Crossfade hand-over aborted: main player stopped or changed track while waiting to start tail" }
                    return false
                }
                delay(FAST_SYNC_POLL)
            }
            tail.resume()
            val started = withTimeoutOrNull(TAIL_START_TIMEOUT) {
                while (exoTail.positionMs() <= parkMs + TAIL_MOVED_MS) {
                    if (!mainStillOn()) return@withTimeoutOrNull false
                    delay(FAST_SYNC_POLL)
                }
                true
            } == true
            if (!started) {
                logger.w { "Crossfade hand-over aborted: tail failed to start past $parkMs ms within $TAIL_START_TIMEOUT" }
                return false
            }
            // ExoPlayer's position settles once the audio output reports timestamps (~0.5 s after starting).
            delay(TAIL_SETTLE)
            var offsetMs = measureOffset() ?: run {
                logger.w { "Crossfade hand-over aborted: failed to measure initial tail offset" }
                return false
            }
            // Started too early when ahead: next time, start it that much later.
            tailStartLatencyMs = (tailStartLatencyMs - offsetMs).coerceIn(0L, MAX_START_LATENCY_MS)

            // 2. Close what's left by running the silent tail a little slower (ahead) or faster (behind).
            var corrections = 0
            while (abs(offsetMs) > ALIGNED_MS && corrections < MAX_SPEED_CORRECTIONS) {
                corrections++
                val factor = (1f - offsetMs.toFloat() / SPEED_CORRECTION_MS).coerceIn(1f - MAX_SPEED_CHANGE, 1f + MAX_SPEED_CHANGE)
                exoTail.setSpeed(baseSpeed * factor)
                delay(SPEED_CORRECTION_MS)
                exoTail.setSpeed(baseSpeed)
                // Speed changes reach the output after the audio already queued.
                delay(SPEED_SETTLE)
                offsetMs = measureOffset() ?: run {
                    logger.w { "Crossfade hand-over aborted: failed to measure tail offset after speed correction #$corrections" }
                    return false
                }
            }
            if (abs(offsetMs) > MAX_CROSSING_OFFSET_MS) {
                logger.w { "Crossfade tail stayed $offsetMs ms off the main player (limit $MAX_CROSSING_OFFSET_MS ms), playing on without a crossfade" }
                return false
            }

            // 3. Cross at the planned point, or as soon as nothing already queued is in the way.
            val scheduledAtMs = mainPositionMs()
            val mainCrossMs = maxOf(at.inWholeMilliseconds, scheduledAtMs + SCHEDULE_AHEAD_MS)
            // Too close to the end (a slow tail on a short fade): the track would end by itself
            // before the crossing, with the next track's fade-in already armed.
            if (mainCrossMs + CROSSFADE_HAND_OVER.inWholeMilliseconds + offsetMs.coerceAtLeast(0) >= end.inWholeMilliseconds) {
                logger.w {
                    "Crossfade hand-over aborted: crossing at $mainCrossMs ms (offset $offsetMs ms) too close to track end ${end.inWholeMilliseconds} ms"
                }
                return false
            }
            val mainCrossUs = mainCrossMs * 1000
            val tailCrossUs = (mainCrossMs + offsetMs) * 1000
            val handOverUs = CROSSFADE_HAND_OVER.inWholeMicroseconds.toFloat()
            // The outgoing track fades from fadeOutFrom (not before the crossing) to its end.
            val fadeOutStartUs = maxOf(tailCrossUs, fadeOutFrom.inWholeMicroseconds)
            val fadeOutUs = (end.inWholeMicroseconds - fadeOutStartUs).toFloat().coerceAtLeast(handOverUs)
            val fadeInUs = fadeIn.inWholeMicroseconds.toFloat().coerceAtLeast(1f)
            val fadeInStartUs = fadeInFrom.inWholeMicroseconds.coerceAtLeast(0)
            // Both carry the same audio while they cross: linear gains add up to exactly 1 (equal-power
            // ones would swell by 3 dB on identical signals).
            exoTail.setEnvelope { position ->
                if (position < tailCrossUs) 0f
                else {
                    val fadingFor = (position - fadeOutStartUs).toFloat().coerceAtLeast(0f)
                    ((position - tailCrossUs) / handOverUs).coerceIn(0f, 1f) * crossfadeOutGain(fadingFor / fadeOutUs)
                }
            }
            equalizerProcessor.setEnvelope { position ->
                if (position < mainCrossUs) 1f else 1f - ((position - mainCrossUs) / handOverUs).coerceIn(0f, 1f)
            }
            // The next track's leading silence passes first; its music fades in.
            equalizerProcessor.armForNextTrack { position -> crossfadeInGain((position - fadeInStartUs).coerceAtLeast(0) / fadeInUs) }
            Log.d("AudioPlayer", "Crossfade hand-over: tail $offsetMs ms off after $corrections speed corrections " +
                "(start-up delay $tailStartLatencyMs ms), crossing at $mainCrossMs ms")
            // Done once the main player has ducked out.
            val doneMs = mainCrossMs + CROSSFADE_HAND_OVER.inWholeMilliseconds
            while (true) {
                val position = mainPositionMs()
                if (position >= doneMs) break
                // Seeked back, or the tail died: the scheduled crossing will never come.
                val stillOn = mainStillOn()
                val tailFinished = exoTail.isFinished()
                if (!stillOn || position < scheduledAtMs - SEEK_BACK_TOLERANCE_MS || tailFinished) {
                    logger.w {
                        "Crossfade hand-over aborted while waiting for crossing: mainStillOn=$stillOn, " +
                            "position=$position ms, scheduledAt=$scheduledAtMs ms, tailFinished=$tailFinished"
                    }
                    return false
                }
                delay(OFFSET_SAMPLE_INTERVAL)
            }
            return true
        }

        @OptIn(UnstableApi::class)
        override suspend fun newTailPlayer(): CrossfadeTailPlayer = withContext(Dispatchers.Main) {
            ExoTailPlayer(equalizerProcessor.curve, exoPlayer.playbackParameters.speed, equalizerProcessor.trackGain)
        }
    }

    /**
     * A second ExoPlayer for the end of a crossfaded track (see `CrossfadeService`). It has its own
     * equalizer and takes no audio focus: the main player holds it. Main thread only.
     */
    @OptIn(UnstableApi::class)
    private inner class ExoTailPlayer(curve: EqualizerCurve?, speed: Float, trackGain: Float) : CrossfadeTailPlayer {
        // The outgoing track keeps the loudness gain it started with.
        private val equalizer = EqualizerAudioProcessor().also {
            it.setCurve(curve)
            it.trackGain = trackGain
        }
        val player: ExoPlayer = ExoPlayer.Builder(
            appContext,
            object : DefaultRenderersFactory(appContext) {
                override fun buildAudioSink(
                    context: Context,
                    enableFloatOutput: Boolean,
                    enableAudioOutputPlaybackParams: Boolean
                ): AudioSink = DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
                    .setAudioProcessors(arrayOf(equalizer))
                    .build()
            })
            .setMediaSourceFactory(ProtocolAwareMediaSourceFactory(
            DefaultMediaSourceFactory(
                DefaultDataSource.Factory(
                    appContext,
                    DefaultHttpDataSource.Factory()
                        .setConnectTimeoutMs(PROXY_TIMEOUT_MS)
                        .setReadTimeoutMs(PROXY_TIMEOUT_MS)))))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .setUsage(C.USAGE_MEDIA)
                    .build(),
                false)
            .build()
            .also {
                it.volume = outputVolume()
                it.setPlaybackSpeed(speed)
                it.setPreferredAudioDevice(androidOutputs.preferredDevice)
            }
        private var released = false

        /** Ready at the start position but never played yet: it stays silent until [resume]. */
        private var parked = true

        override suspend fun start(item: MediaItem, start: Duration) = withContext(Dispatchers.Main) {
            if (released) return@withContext
            // Silent until the hand-over schedules its fade; prepared without playing.
            equalizer.setFixedEnvelope { 0f }
            player.setMediaItem(item.toExoMediaItem(), start.inWholeMilliseconds)
            player.playWhenReady = false
            player.prepare()
        }

        fun setEnvelope(envelope: GainEnvelope) = equalizer.setFixedEnvelope(envelope)

        /** Moves the parked (not yet started) tail to [positionMs] and waits until it can play from there. */
        suspend fun parkAt(positionMs: Long): Boolean {
            withContext(Dispatchers.Main) { if (!released) player.seekTo(positionMs) }
            return withTimeoutOrNull(TAIL_START_TIMEOUT) {
                // seekTo reports BUFFERING at once (until the new position can play), so READY means it's there.
                while (withContext(Dispatchers.Main) { !released && player.playbackState != Player.STATE_READY }) {
                    if (isFinished()) return@withTimeoutOrNull false
                    delay(FAST_SYNC_POLL)
                }
                true
            } == true
        }

        suspend fun setSpeed(speed: Float) = withContext(Dispatchers.Main) {
            if (!released) player.setPlaybackSpeed(speed)
        }

        suspend fun positionMs(): Long = withContext(Dispatchers.Main) { if (released) 0 else player.currentPosition }

        override suspend fun pause() = withContext(Dispatchers.Main) {
            if (!released && !parked) player.pause()
        }

        override suspend fun resume() = withContext(Dispatchers.Main) {
            if (released) return@withContext
            parked = false
            player.play()
        }

        override suspend fun seekTo(position: Duration) = withContext(Dispatchers.Main) {
            if (!released) player.seekTo(position.inWholeMilliseconds)
        }

        override suspend fun position(): Duration = withContext(Dispatchers.Main) {
            if (released) Duration.ZERO else player.currentPosition.coerceAtLeast(0).milliseconds
        }

        override suspend fun isPlaying(): Boolean = withContext(Dispatchers.Main) {
            !released && (player.isPlaying || (parked && player.playbackState == Player.STATE_READY))
        }

        override suspend fun isFinished(): Boolean = withContext(Dispatchers.Main) {
            released || player.playbackState == Player.STATE_ENDED || player.playerError != null
        }

        // The gain is planned by position in start().
        override suspend fun setGain(gain: Float) {}

        override fun release() {
            if (released) return
            released = true
            scope.launch { player.release() }
        }
    }

    actual override fun isDisposed(): Boolean = disposed

    actual override fun dispose() {
        disposed = true
        WidgetTrace.log(appContext, "audio player disposed")
        abandonAudioFocus()
        androidOutputs.close()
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

    private companion object {
        const val DUCK_VOLUME_MULTIPLIER = 0.2f

        /** How early the hand-over begins: time to line the tail up with the main player. */
        val TAIL_START_LEAD = 5.seconds

        /** How far ahead of the main player the tail is parked before it's started. */
        const val TAIL_PARK_AHEAD_MS = 800L
        val FAST_SYNC_POLL = 5.milliseconds
        val TAIL_SETTLE = 600.milliseconds

        /** Offsets this small are inaudible inside the crossing. */
        const val ALIGNED_MS = 4L

        /** Past this, the music would audibly jump at the crossing: no crossfade then. */
        const val MAX_CROSSING_OFFSET_MS = 40L
        const val MAX_SPEED_CORRECTIONS = 3
        const val SPEED_CORRECTION_MS = 1_000L
        const val MAX_SPEED_CHANGE = 0.15f
        val SPEED_SETTLE = 1.seconds
        const val MAX_START_LATENCY_MS = 500L
        val TAIL_START_TIMEOUT = 2.seconds
        const val TAIL_MOVED_MS = 20L
        const val OFFSET_SAMPLES = 15
        val OFFSET_SAMPLE_INTERVAL = 15.milliseconds

        /** Further ahead than ExoPlayer ever queues processed audio (at most ~0.75 s). */
        const val SCHEDULE_AHEAD_MS = 1_000L
        const val SEEK_BACK_TOLERANCE_MS = 500L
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

// Time to wait for the persisted queue to restore before play() gives up and plays anyway.
private const val QUEUE_RESTORE_WAIT_MS = 15_000L

// Play-request diagnostics: how often to sample the audio output, and for how long.
private const val DIAG_INTERVAL_MS = 900L
private const val DIAG_SAMPLES = 6

private const val RESUME_URL_KEY = "url"
private const val RESUME_POSITION_KEY = "position"

// Save the play position every ~4 s of the 250 ms ticker.
private const val RESUME_SAVE_EVERY_TICKS = 16L
