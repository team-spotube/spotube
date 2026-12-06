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
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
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
import org.koin.core.context.GlobalContext
import org.spotube.spotube.media.PlaybackService
import org.spotube.spotube.modules.settings.SettingsProvider
import kotlin.math.pow
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
actual class AudioPlayer actual constructor(context: Any) : AudioPlayerInterface {

    actual val context: Any = context

    private val appContext: Context = (context as Context).applicationContext

    private fun ensureServiceStarted() {
        try {
            appContext.startService(Intent(appContext, PlaybackService::class.java))
        } catch (e: Exception) {
            Log.w("AudioPlayer", "Failed to start playback service", e)
        }
    }

    private fun buildFastStartExoPlayer(handleAudioFocus: Boolean): ExoPlayer {
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 15_000,
                /* maxBufferMs = */ 50_000,
                /* bufferForPlaybackMs = */ 250,
                /* bufferForPlaybackAfterRebufferMs = */ 500
            )
            .build()

        return ExoPlayer.Builder(appContext)
            .setLoadControl(loadControl)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .setUsage(C.USAGE_MEDIA)
                    .build(),
                handleAudioFocus
            )
            .setHandleAudioBecomingNoisy(handleAudioFocus)
            .build()
    }

    // exoPlayer siempre toca la canción actual (sin clonarla nunca = 0 eco)
    private val exoPlayer: ExoPlayer = buildFastStartExoPlayer(handleAudioFocus = true)
    // incomingPlayer pre-carga y reproduce únicamente la canción nueva durante el fundido
    private var incomingPlayer: ExoPlayer? = null
    private var prebufferedUrl: String? = null

    private var crossfadeJob: Job? = null
    private var isCrossfading: Boolean = false
    private var userVolume: Float = 1.0f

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

    internal val player: ExoPlayer get() = exoPlayer

    private var lastPlaybackState = Player.STATE_IDLE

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
                if (isCrossfading) {
                    cancelCrossfade(restoreVolume = true)
                }
                _error.tryEmit(error)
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
                if (!isCrossfading) {
                    _volume.tryEmit(volume)
                }
            }
        })

        scope.launch {
            while (isActive && !disposed) {
                val active = incomingPlayer?.takeIf { isCrossfading && it.isPlaying } ?: exoPlayer
                val pos = active.currentPosition.coerceAtLeast(0L)
                val dur = active.duration.let { if (it > 0) it else 0L }
                _position.tryEmit(pos.milliseconds)
                _duration.tryEmit(dur.milliseconds)
                _bufferingPosition.tryEmit(active.bufferedPosition.coerceAtLeast(0L).milliseconds)

                if (!isCrossfading) {
                    evaluateCrossfade(exoPlayer.currentPosition.coerceAtLeast(0L), exoPlayer.duration.let { if (it > 0) it else 0L })
                }
                delay(60)
            }
        }
    }

    private fun getCrossfadeSeconds(): Int {
        return runCatching {
            GlobalContext.getOrNull()?.getOrNull<SettingsProvider>()?.settingsState?.value?.crossfadeSeconds ?: 0
        }.getOrDefault(0).coerceIn(0, 15)
    }

    private fun resolveNextIndex(): Int? {
        if (currentPlaylist.isEmpty()) return null
        if (exoPlayer.repeatMode == Player.REPEAT_MODE_ONE) return null
        val currentIdx = exoPlayer.currentMediaItemIndex
        if (currentIdx < 0) return null
        return when {
            currentIdx + 1 < currentPlaylist.size -> currentIdx + 1
            exoPlayer.repeatMode == Player.REPEAT_MODE_ALL -> 0
            else -> null
        }
    }

    private fun evaluateCrossfade(positionMs: Long, durationMs: Long) {
        val cfSeconds = getCrossfadeSeconds()
        if (cfSeconds <= 0 || !exoPlayer.isPlaying || durationMs <= 0L) return

        val nextIdx = resolveNextIndex() ?: return
        val nextItem = currentPlaylist.getOrNull(nextIdx) ?: return
        val remainingMs = durationMs - positionMs
        val cfDurationMs = cfSeconds * 1000L

        // Pre-cargar la siguiente canción en incomingPlayer 15s antes del fundido (a volumen 0)
        if (remainingMs <= cfDurationMs + 15_000L && remainingMs > cfDurationMs && prebufferedUrl != nextItem.url) {
            prepareIncomingFor(nextItem)
        }

        if (durationMs > cfDurationMs + 2000L && remainingMs in 300L..cfDurationMs) {
            val fadeMs = (remainingMs - 150L).coerceIn(700L, cfDurationMs)
            triggerCrossfadeTo(nextIdx, fadeMs)
        }
    }

    private fun prepareIncomingFor(nextItem: MediaItem) {
        releaseIncoming()
        prebufferedUrl = nextItem.url
        try {
            val p = buildFastStartExoPlayer(handleAudioFocus = false)
            p.volume = 0f
            p.setPlaybackSpeed(exoPlayer.playbackParameters.speed)
            p.setMediaItem(nextItem.toExoMediaItem())
            p.playWhenReady = false
            p.prepare()
            incomingPlayer = p
        } catch (_: Exception) {
            releaseIncoming()
        }
    }

    private fun releaseIncoming() {
        prebufferedUrl = null
        try {
            incomingPlayer?.stop()
            incomingPlayer?.release()
        } catch (_: Exception) {
        }
        incomingPlayer = null
    }

    private fun triggerCrossfadeTo(nextIdx: Int, requestedFadeMs: Long) {
        if (isCrossfading) return
        val incomingItem = currentPlaylist.getOrNull(nextIdx) ?: return
        val outgoingDurMs = exoPlayer.duration.coerceAtLeast(0L)

        // Si incomingPlayer no estaba pre-cargado para esta pista (ej. pulsaste Siguiente), prepararlo ahora
        if (prebufferedUrl != incomingItem.url || incomingPlayer == null) {
            prepareIncomingFor(incomingItem)
        }
        val inPlayer = incomingPlayer ?: return

        isCrossfading = true
        crossfadeJob?.cancel()

        crossfadeJob = scope.launch {
            try {
                // Esperar a que la canción entrante tenga audio listo en RAM antes de empezar a bajar la actual (evita cortes)
                var readyWait = 0L
                while (inPlayer.playbackState != Player.STATE_READY && readyWait < 3000L && isActive && !disposed) {
                    delay(20)
                    readyWait += 20
                }

                if (disposed || inPlayer.playbackState != Player.STATE_READY) {
                    cancelCrossfade(restoreVolume = true)
                    exoPlayer.seekTo(nextIdx, 0L)
                    return@launch
                }

                // La canción actual sigue sonando en exoPlayer (sin duplicar ni hacer seekTo = 0 eco)
                val outRemaining = if (outgoingDurMs > 0L) {
                    (outgoingDurMs - exoPlayer.currentPosition - 120L).coerceAtLeast(700L)
                } else {
                    requestedFadeMs
                }
                val totalFadeMs = requestedFadeMs.coerceAtMost(outRemaining).coerceAtLeast(700L)
                val stepMs = 16L
                val steps = (totalFadeMs / stepMs).coerceAtLeast(25L)
                val entryThreshold = 0.35f
                var incomingStarted = false

                for (step in 1..steps) {
                    if (!isActive || disposed) break
                    val t = (step.toFloat() / steps.toFloat()).coerceIn(0f, 1f)

                    val outEnded = exoPlayer.playbackState == Player.STATE_ENDED || exoPlayer.playbackState == Player.STATE_IDLE
                    val outCurve = if (outEnded) 0f else (1.0f - t).pow(2.35f)
                    exoPlayer.volume = (outCurve * userVolume).coerceIn(0f, 1f)

                    // Cuando la canción actual ya está bajita (t >= 0.35), arranca la nueva y sube exponencialmente rápido
                    if (t >= entryThreshold || outEnded) {
                        if (!incomingStarted) {
                            inPlayer.volume = 0f
                            inPlayer.playWhenReady = true
                            incomingStarted = true
                            _currentMediaItem.tryEmit(incomingItem)
                        }
                        val baseT = if (outEnded && t < entryThreshold) t else entryThreshold
                        val inProgress = ((t - baseT) / (1.0f - baseT).coerceAtLeast(0.1f)).coerceIn(0f, 1f)
                        // Curva exponencial rápida y envolvente: entra suave pero coge presencia rápido sin picos
                        val expBoost = ((kotlin.math.exp(3.2 * inProgress) - 1.0) / (kotlin.math.exp(3.2) - 1.0)).toFloat()
                        val safeInCurve = expBoost.coerceAtMost((1.02f - outCurve * 0.85f).coerceIn(0f, 1f))
                        inPlayer.volume = (safeInCurve * userVolume).coerceIn(0f, 1f)
                    } else {
                        inPlayer.volume = 0f
                    }

                    delay(stepMs)
                }

                // Al acabar el desvanecimiento, pasar exoPlayer a nextIdx compensando cualquier ms de espera para 0 eco y 0 cortes
                exoPlayer.volume = 0f
                val t0 = android.os.SystemClock.elapsedRealtime()
                val basePos = inPlayer.currentPosition.coerceAtLeast(0L)
                exoPlayer.seekTo(nextIdx, basePos + 40L)
                exoPlayer.playWhenReady = true
                _currentMediaItem.tryEmit(incomingItem)

                var handoffWait = 0L
                while ((exoPlayer.playbackState != Player.STATE_READY || !exoPlayer.isPlaying) && handoffWait < 1200L && isActive && !disposed) {
                    delay(10)
                    handoffWait += 10
                }

                // Alinear posición exacta descontando el tiempo que tardó el buffer del relevo
                val elapsedHandoff = android.os.SystemClock.elapsedRealtime() - t0
                val exactAlignedPos = (basePos + elapsedHandoff + 15L).coerceAtLeast(0L)
                exoPlayer.seekTo(exactAlignedPos)
                delay(15)

                // Relevo atómico en un mismo frame (sin superponer ambos canales = 0 eco y 0 silencio)
                inPlayer.volume = 0f
                exoPlayer.volume = userVolume

                releaseIncoming()
                isCrossfading = false
                syncPlayWhenReady(exoPlayer.playWhenReady)
            } catch (e: Exception) {
                Log.w("AudioPlayer", "Crossfade interrumpido", e)
                exoPlayer.volume = userVolume
                releaseIncoming()
                isCrossfading = false
                syncPlayWhenReady(exoPlayer.playWhenReady)
            }
        }
    }

    private fun cancelCrossfade(restoreVolume: Boolean) {
        crossfadeJob?.cancel()
        crossfadeJob = null
        isCrossfading = false
        releaseIncoming()
        if (restoreVolume && !disposed) {
            exoPlayer.volume = userVolume
        }
    }

    private fun syncPlaybackState(playbackState: Int) {
        if (isCrossfading) return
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
        if (isCrossfading) return
        val state = when {
            exoPlayer.playbackState == Player.STATE_IDLE -> PlayerState.IDLE
            exoPlayer.playbackState == Player.STATE_BUFFERING -> PlayerState.BUFFERING
            playWhenReady -> PlayerState.PLAYING
            else -> PlayerState.PAUSED
        }
        _playerState.tryEmit(state)
    }

    private fun syncCurrentItem() {
        if (isCrossfading) return
        val index = exoPlayer.currentMediaItemIndex
        _currentMediaItem.tryEmit(
            if (index in currentPlaylist.indices) currentPlaylist[index] else null
        )
    }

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
            exoPlayer.play()
        }
    }

    actual override suspend fun pause() {
        withContext(Dispatchers.Main) {
            cancelCrossfade(restoreVolume = true)
            exoPlayer.pause()
        }
    }

    actual override suspend fun stop() {
        withContext(Dispatchers.Main) {
            cancelCrossfade(restoreVolume = false)
            exoPlayer.stop()
            _playerState.tryEmit(PlayerState.IDLE)
        }
    }

    actual override suspend fun seekTo(position: Duration) {
        withContext(Dispatchers.Main) {
            cancelCrossfade(restoreVolume = true)
            val duration = exoPlayer.duration
            val targetMs = if (duration > 0) {
                position.inWholeMilliseconds.coerceIn(0, duration)
            } else {
                position.inWholeMilliseconds.coerceAtLeast(0)
            }
            exoPlayer.seekTo(targetMs)
            _position.tryEmit(targetMs.milliseconds)

            val cfSeconds = getCrossfadeSeconds()
            if (cfSeconds > 0 && duration > 0 && exoPlayer.isPlaying) {
                val remainingMs = duration - targetMs
                val cfDurationMs = cfSeconds * 1000L
                val nextIdx = resolveNextIndex()
                if (nextIdx != null && remainingMs in 300L..cfDurationMs) {
                    triggerCrossfadeTo(nextIdx, (remainingMs - 150L).coerceAtLeast(700L))
                }
            }
        }
    }

    actual override suspend fun loop(state: LoopState) {
        withContext(Dispatchers.Main) {
            cancelCrossfade(restoreVolume = true)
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
            cancelCrossfade(restoreVolume = true)

            val currentIndex = exoPlayer.currentMediaItemIndex
            val current = currentPlaylist.getOrNull(currentIndex) ?: return@withContext

            val rest = if (enabled) {
                originalPlaylist.filterNot { it.url == current.url }.shuffled()
            } else {
                originalPlaylist.filterNot { it.url == current.url }
            }
            val before = if (enabled) emptyList() else originalPlaylist.takeWhile { it.url != current.url }
            val after = if (enabled) rest else originalPlaylist.dropWhile { it.url != current.url }.drop(1)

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
            cancelCrossfade(restoreVolume = true)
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
            cancelCrossfade(restoreVolume = true)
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
            cancelCrossfade(restoreVolume = true)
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
            cancelCrossfade(restoreVolume = true)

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
            val nextIdx = resolveNextIndex() ?: return@withContext
            val cfSeconds = getCrossfadeSeconds()
            if (cfSeconds > 0 && exoPlayer.isPlaying && !isCrossfading) {
                triggerCrossfadeTo(nextIdx, cfSeconds * 1000L)
            } else {
                cancelCrossfade(restoreVolume = true)
                exoPlayer.seekToNextMediaItem()
            }
        }
    }

    actual override suspend fun skipToPrevious() {
        withContext(Dispatchers.Main) {
            cancelCrossfade(restoreVolume = true)
            exoPlayer.seekToPreviousMediaItem()
        }
    }

    actual override suspend fun jumpTo(index: Int) {
        withContext(Dispatchers.Main) {
            if (index in currentPlaylist.indices) {
                cancelCrossfade(restoreVolume = true)
                exoPlayer.seekToDefaultPosition(index)
            }
        }
    }

    actual override suspend fun setVolume(volume: Float) {
        withContext(Dispatchers.Main) {
            val clamped = volume.coerceIn(0f, 1f)
            userVolume = clamped
            if (!isCrossfading) {
                exoPlayer.setVolume(clamped)
            }
            _volume.tryEmit(clamped)
        }
    }

    actual override suspend fun setPlaybackSpeed(speed: Float) {
        withContext(Dispatchers.Main) {
            val clamped = speed.coerceIn(0.25f, 4f)
            exoPlayer.setPlaybackSpeed(clamped)
            incomingPlayer?.setPlaybackSpeed(clamped)
            _playbackSpeed.tryEmit(clamped)
        }
    }

    actual override fun isDisposed(): Boolean = disposed

    actual override fun dispose() {
        disposed = true
        crossfadeJob?.cancel()
        releaseIncoming()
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
