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

@file:OptIn(ExperimentalCoroutinesApi::class)

package org.spotube.spotube.core.audioplayer.recovery

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.MediaItem
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.network.connectivity.NetworkMonitor
import org.spotube.spotube.core.network.connectivity.NetworkStatus
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

sealed interface PlaybackRecoveryState {
    data object Idle : PlaybackRecoveryState
    data class WaitingForNetwork(val trackTitle: String?, val resumePosition: Duration) : PlaybackRecoveryState
    data class Retrying(val attempt: Int, val maxAttempts: Int, val trackTitle: String?) : PlaybackRecoveryState
    data class Failed(val trackTitle: String?, val message: String?) : PlaybackRecoveryState
}

class PlaybackRecoveryService(
    private val audioPlayer: AudioPlayerInterface,
    private val networkMonitor: NetworkMonitor,
    private val invalidateStreamUrl: suspend (trackId: String) -> Unit,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val settleDelay: Duration = 1500.milliseconds,
    private val retryDelays: List<Duration> = listOf(2.seconds, 4.seconds, 8.seconds, 15.seconds),
    private val healthyPlaybackDuration: Duration = 3.seconds,
) {
    private val logger = Logger.withTag("PlaybackRecoveryService")

    private val _state = MutableStateFlow<PlaybackRecoveryState>(PlaybackRecoveryState.Idle)
    val state: StateFlow<PlaybackRecoveryState> = _state.asStateFlow()

    private val internalErrors = MutableSharedFlow<Throwable>(extraBufferCapacity = 16)

    private var lastActiveItem: MediaItem? = null
    private var lastActiveIndex: Int = -1
    private var lastGoodPosition: Duration = Duration.ZERO
    private var userPausedOrStopped: Boolean = false
    private var pendingRecovery: PendingRecovery? = null
    private var recoveryJob: Job? = null
    private var isApplyingRecovery: Boolean = false

    private data class PendingRecovery(
        val mediaItem: MediaItem,
        val trackId: String?,
        val playlistIndex: Int,
        val resumePosition: Duration,
    )

    private sealed interface ResumeResult {
        data object Success : ResumeResult
        data object Cancelled : ResumeResult
        data class Error(val error: Throwable) : ResumeResult
    }

    init {
        observeCurrentMediaItem()
        observePlaylist()
        observePosition()
        observePlayerState()
        observeErrors()
        observeNetworkRecoveryFromFailed()
    }

    fun retryNow() {
        val currentState = _state.value
        val canRetry = currentState is PlaybackRecoveryState.Failed ||
            currentState is PlaybackRecoveryState.WaitingForNetwork ||
            (audioPlayer.playerStateFlow.value == PlayerState.IDLE && pendingRecovery != null)
        if (!canRetry) return

        val target = pendingRecovery ?: buildPendingFromCurrent() ?: return
        pendingRecovery = target
        userPausedOrStopped = false
        networkMonitor.refresh()

        recoveryJob?.cancel()
        recoveryJob = scope.launch {
            runImmediateAttempt(target)
        }
    }

    fun dismiss() {
        cancelRecovery(clearPending = true)
    }

    fun dispose() {
        scope.cancel()
    }

    private fun observeCurrentMediaItem() {
        scope.launch {
            audioPlayer.currentMediaItemFlow.collect { item ->
                val activePending = pendingRecovery
                if (activePending != null && item != null && item.url != activePending.mediaItem.url) {
                    logger.d { "User switched track during recovery, cancelling" }
                    cancelRecovery(clearPending = true)
                }

                if (item != null) {
                    if (item.url != lastActiveItem?.url && !isApplyingRecovery) {
                        lastGoodPosition = Duration.ZERO
                    }
                    lastActiveItem = item
                    val idx = audioPlayer.playlistFlow.value.indexOfFirst { it.url == item.url }
                    if (idx >= 0) {
                        lastActiveIndex = idx
                    }
                }
            }
        }
    }

    private fun observePlaylist() {
        scope.launch {
            audioPlayer.playlistFlow.collect { playlist ->
                if (playlist.isEmpty()) {
                    cancelRecovery(clearPending = true)
                    lastActiveItem = null
                    lastActiveIndex = -1
                    lastGoodPosition = Duration.ZERO
                } else {
                    val currentUrl = (audioPlayer.currentMediaItemFlow.value ?: lastActiveItem)?.url
                    if (currentUrl != null) {
                        val idx = playlist.indexOfFirst { it.url == currentUrl }
                        if (idx >= 0) {
                            lastActiveIndex = idx
                        }
                    }
                }
            }
        }
    }

    private fun observePosition() {
        scope.launch {
            audioPlayer.positionFlow.collect { position ->
                if (position > Duration.ZERO && !isApplyingRecovery && recoveryJob?.isActive != true) {
                    lastGoodPosition = position
                }
            }
        }
    }

    private fun observePlayerState() {
        scope.launch {
            audioPlayer.playerStateFlow.collect { playerState ->
                when (playerState) {
                    PlayerState.PAUSED -> {
                        userPausedOrStopped = true
                        if (recoveryJob?.isActive == true || _state.value !is PlaybackRecoveryState.Idle) {
                            logger.d { "User paused playback during recovery, cancelling" }
                            cancelRecovery(clearPending = true)
                        }
                    }
                    PlayerState.PLAYING, PlayerState.BUFFERING, PlayerState.READY -> {
                        userPausedOrStopped = false
                    }
                    PlayerState.COMPLETED -> {
                        lastGoodPosition = Duration.ZERO
                    }
                    PlayerState.IDLE -> Unit
                }
            }
        }
    }

    private fun observeErrors() {
        scope.launch {
            audioPlayer.errorFlow.collect { error ->
                internalErrors.tryEmit(error)

                if (recoveryJob?.isActive == true) {
                    return@collect
                }
                if (userPausedOrStopped) {
                    return@collect
                }

                val pending = buildPendingFromCurrent() ?: return@collect
                pendingRecovery = pending
                networkMonitor.refresh()
                startRecovery(pending, initialError = error)
            }
        }
    }

    private fun observeNetworkRecoveryFromFailed() {
        scope.launch {
            var previousStatus = networkMonitor.status.value
            networkMonitor.status.collect { currentStatus ->
                val cameOnline = previousStatus == NetworkStatus.Offline && currentStatus == NetworkStatus.Online
                previousStatus = currentStatus

                if (cameOnline &&
                    _state.value is PlaybackRecoveryState.Failed &&
                    recoveryJob?.isActive != true &&
                    !userPausedOrStopped
                ) {
                    val target = pendingRecovery ?: return@collect
                    recoveryJob = scope.launch {
                        delay(settleDelay)
                        if (!networkMonitor.isOnline) {
                            runRecoveryLoop(target, initialError = null)
                            return@launch
                        }
                        runImmediateAttempt(target)
                    }
                }
            }
        }
    }

    private fun buildPendingFromCurrent(): PendingRecovery? {
        val item = audioPlayer.currentMediaItemFlow.value ?: lastActiveItem ?: return null
        if (!isNetworkBackedUrl(item.url)) return null

        val playlist = audioPlayer.playlistFlow.value
        val index = playlist.indexOfFirst { it.url == item.url }
            .takeIf { it >= 0 }
            ?: lastActiveIndex.takeIf { it in playlist.indices }
            ?: return null

        val currentPos = audioPlayer.positionFlow.value
        val resumePos = if (currentPos > Duration.ZERO) currentPos else lastGoodPosition

        return PendingRecovery(
            mediaItem = item,
            trackId = extractTrackId(item.url),
            playlistIndex = index,
            resumePosition = resumePos,
        )
    }

    private fun startRecovery(pending: PendingRecovery, initialError: Throwable?) {
        recoveryJob?.cancel()
        recoveryJob = scope.launch {
            runRecoveryLoop(pending, initialError)
        }
    }

    private suspend fun runImmediateAttempt(pending: PendingRecovery) {
        val maxAttempts = retryDelays.size.coerceAtLeast(1)
        pending.trackId?.let { trackId ->
            runCatching { invalidateStreamUrl(trackId) }
                .onFailure { logger.w(it) { "Failed to invalidate stream URL for $trackId" } }
        }
        _state.value = PlaybackRecoveryState.Retrying(
            attempt = 1,
            maxAttempts = maxAttempts,
            trackTitle = pending.mediaItem.title,
        )
        when (val result = attemptResume(pending)) {
            ResumeResult.Success -> {
                pendingRecovery = null
                _state.value = PlaybackRecoveryState.Idle
            }
            ResumeResult.Cancelled -> {
                pendingRecovery = null
                _state.value = PlaybackRecoveryState.Idle
            }
            is ResumeResult.Error -> {
                networkMonitor.refresh()
                if (!networkMonitor.isOnline) {
                    runRecoveryLoop(pending, initialError = result.error)
                } else {
                    _state.value = PlaybackRecoveryState.Failed(
                        trackTitle = pending.mediaItem.title,
                        message = result.error.message,
                    )
                }
            }
        }
    }

    private suspend fun runRecoveryLoop(pending: PendingRecovery, initialError: Throwable?) {
        var lastError: Throwable? = initialError
        val maxAttempts = retryDelays.size.coerceAtLeast(1)

        while (true) {
            var waitedForNetwork = false

            if (!networkMonitor.isOnline) {
                _state.value = PlaybackRecoveryState.WaitingForNetwork(
                    trackTitle = pending.mediaItem.title,
                    resumePosition = pending.resumePosition,
                )
                logger.i { "Offline during playback of '${pending.mediaItem.title}', waiting for network" }
                networkMonitor.status.first { it == NetworkStatus.Online }
                delay(settleDelay)
                if (!networkMonitor.isOnline) continue

                waitedForNetwork = true
                pending.trackId?.let { trackId ->
                    runCatching { invalidateStreamUrl(trackId) }
                        .onFailure { logger.w(it) { "Failed to invalidate stream URL for $trackId" } }
                }

                _state.value = PlaybackRecoveryState.Retrying(
                    attempt = 1,
                    maxAttempts = maxAttempts,
                    trackTitle = pending.mediaItem.title,
                )
                when (val result = attemptResume(pending)) {
                    ResumeResult.Success -> {
                        pendingRecovery = null
                        _state.value = PlaybackRecoveryState.Idle
                        logger.i { "Playback recovered after network return for '${pending.mediaItem.title}'" }
                        return
                    }
                    ResumeResult.Cancelled -> {
                        pendingRecovery = null
                        _state.value = PlaybackRecoveryState.Idle
                        return
                    }
                    is ResumeResult.Error -> {
                        lastError = result.error
                        networkMonitor.refresh()
                        if (!networkMonitor.isOnline) continue
                    }
                }
            }

            val startAttempt = if (waitedForNetwork) 2 else 1
            var wentOffline = false

            for (attempt in startAttempt..retryDelays.size) {
                if (!networkMonitor.isOnline) {
                    wentOffline = true
                    break
                }

                _state.value = PlaybackRecoveryState.Retrying(
                    attempt = attempt,
                    maxAttempts = maxAttempts,
                    trackTitle = pending.mediaItem.title,
                )

                val droppedOffline = withTimeoutOrNull(retryDelays[attempt - 1]) {
                    networkMonitor.status.first { it == NetworkStatus.Offline }
                } != null

                if (droppedOffline || !networkMonitor.isOnline) {
                    wentOffline = true
                    break
                }

                if (attempt >= 2 || waitedForNetwork) {
                    pending.trackId?.let { trackId ->
                        runCatching { invalidateStreamUrl(trackId) }
                            .onFailure { logger.w(it) { "Failed to invalidate stream URL for $trackId" } }
                    }
                }

                when (val result = attemptResume(pending)) {
                    ResumeResult.Success -> {
                        pendingRecovery = null
                        _state.value = PlaybackRecoveryState.Idle
                        logger.i { "Playback recovered on attempt $attempt for '${pending.mediaItem.title}'" }
                        return
                    }
                    ResumeResult.Cancelled -> {
                        pendingRecovery = null
                        _state.value = PlaybackRecoveryState.Idle
                        return
                    }
                    is ResumeResult.Error -> {
                        lastError = result.error
                        networkMonitor.refresh()
                        if (!networkMonitor.isOnline) {
                            wentOffline = true
                            break
                        }
                    }
                }
            }

            if (wentOffline || !networkMonitor.isOnline) {
                continue
            }

            _state.value = PlaybackRecoveryState.Failed(
                trackTitle = pending.mediaItem.title,
                message = lastError?.message,
            )
            logger.w(lastError) {
                "Playback recovery failed after $maxAttempts attempts for '${pending.mediaItem.title}'"
            }
            return
        }
    }

    private suspend fun attemptResume(pending: PendingRecovery): ResumeResult = coroutineScope {
        val playlist = audioPlayer.playlistFlow.value
        val index = playlist.indexOfFirst { it.url == pending.mediaItem.url }
            .takeIf { it >= 0 }
            ?: pending.playlistIndex.takeIf { it in playlist.indices }
            ?: return@coroutineScope ResumeResult.Cancelled

        val errorDeferred = CompletableDeferred<Throwable>()
        val errorWatcher = launch(start = CoroutineStart.UNDISPATCHED) {
            internalErrors.collect { err ->
                errorDeferred.complete(err)
            }
        }

        isApplyingRecovery = true
        try {
            try {
                audioPlayer.jumpTo(index, autoPlay = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                return@coroutineScope ResumeResult.Error(e)
            }

            if (errorDeferred.isCompleted) {
                return@coroutineScope ResumeResult.Error(errorDeferred.getCompleted())
            }

            if (pending.resumePosition > 1.seconds) {
                val readyReached = waitForStateOrError(
                    errorDeferred = errorDeferred,
                    timeout = READY_TIMEOUT,
                ) { it == PlayerState.PLAYING || it == PlayerState.READY }

                if (errorDeferred.isCompleted) {
                    return@coroutineScope ResumeResult.Error(errorDeferred.getCompleted())
                }

                if (readyReached) {
                    try {
                        audioPlayer.seekTo(pending.resumePosition)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        return@coroutineScope ResumeResult.Error(e)
                    }
                }
            }

            val errorDuringHealthy = withTimeoutOrNull(healthyPlaybackDuration) {
                errorDeferred.await()
            }
            if (errorDuringHealthy != null) {
                return@coroutineScope ResumeResult.Error(errorDuringHealthy)
            }

            when (audioPlayer.playerStateFlow.value) {
                PlayerState.PLAYING -> ResumeResult.Success
                PlayerState.BUFFERING -> {
                    val playingReached = waitForStateOrError(
                        errorDeferred = errorDeferred,
                        timeout = READY_TIMEOUT,
                    ) { it == PlayerState.PLAYING }
                    if (errorDeferred.isCompleted) {
                        ResumeResult.Error(errorDeferred.getCompleted())
                    } else if (playingReached) {
                        ResumeResult.Success
                    } else {
                        ResumeResult.Error(IllegalStateException("Playback stalled while buffering"))
                    }
                }
                else -> ResumeResult.Error(
                    IllegalStateException("Playback did not reach PLAYING state (${audioPlayer.playerStateFlow.value})")
                )
            }
        } finally {
            isApplyingRecovery = false
            errorWatcher.cancel()
        }
    }

    private suspend fun waitForStateOrError(
        errorDeferred: CompletableDeferred<Throwable>,
        timeout: Duration,
        predicate: (PlayerState) -> Boolean,
    ): Boolean = coroutineScope {
        if (errorDeferred.isCompleted) return@coroutineScope false
        val stateJob = launch(start = CoroutineStart.UNDISPATCHED) {
            audioPlayer.playerStateFlow.first(predicate)
        }
        val outcome = withTimeoutOrNull(timeout) {
            select<Boolean> {
                errorDeferred.onAwait { false }
                stateJob.onJoin { true }
            }
        }
        stateJob.cancel()
        outcome == true && !errorDeferred.isCompleted
    }

    private fun cancelRecovery(clearPending: Boolean) {
        recoveryJob?.cancel()
        recoveryJob = null
        if (clearPending) {
            pendingRecovery = null
        }
        _state.value = PlaybackRecoveryState.Idle
    }

    companion object {
        private val READY_TIMEOUT = 5.seconds

        internal fun isNetworkBackedUrl(url: String): Boolean =
            url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

        internal fun extractTrackId(url: String): String? {
            val clean = url.substringBefore('?').substringBefore('#')
            for (prefix in listOf("/stream/", "/manifest/")) {
                val idx = clean.indexOf(prefix)
                if (idx >= 0) {
                    val segment = clean.substring(idx + prefix.length).substringBefore('/')
                    if (segment.isNotBlank()) return segment
                }
            }
            return null
        }
    }
}
