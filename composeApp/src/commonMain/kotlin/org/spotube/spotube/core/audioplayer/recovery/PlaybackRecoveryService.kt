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
import kotlinx.coroutines.isActive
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
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1)),
    private val settleDelay: Duration = 1500.milliseconds,
    private val retryDelays: List<Duration> = listOf(2.seconds, 4.seconds, 8.seconds, 15.seconds),
    private val healthyPlaybackDuration: Duration = 3.seconds,
    private val stallTimeout: Duration = 18.seconds,
    private val slowRetryInterval: Duration = 30.seconds,
    private val maxSlowRetries: Int = 10,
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
    private var failedWatcherJob: Job? = null
    private var stallWatchdogJob: Job? = null
    private var stallWatchdogTrackUrl: String? = null
    private var healthyPlaybackJob: Job? = null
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

    private enum class FailedWakeReason {
        CameOnline,
        NetworkChanged,
        SlowProbe,
    }

    init {
        observeCurrentMediaItem()
        observePlaylist()
        observePosition()
        observePlayerState()
        observeErrors()
    }

    fun retryNow() {
        scope.launch {
            val currentState = _state.value
            val canRetry = currentState is PlaybackRecoveryState.Failed ||
                currentState is PlaybackRecoveryState.WaitingForNetwork ||
                (audioPlayer.playerStateFlow.value == PlayerState.IDLE && pendingRecovery != null)
            if (!canRetry) return@launch

            val target = pendingRecovery ?: buildPendingFromCurrent() ?: return@launch
            pendingRecovery = target
            userPausedOrStopped = false
            networkMonitor.refresh()

            cancelStallWatchdog()
            cancelHealthyPlaybackWatcher()
            failedWatcherJob?.cancel()
            failedWatcherJob = null
            recoveryJob?.cancel()
            recoveryJob = scope.launch {
                runImmediateAttempt(target)
            }
        }
    }

    fun dismiss() {
        _state.value = PlaybackRecoveryState.Idle
        scope.launch {
            cancelRecovery(clearPending = true)
        }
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

                if (item?.url != stallWatchdogTrackUrl) {
                    cancelStallWatchdog()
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
                    if (audioPlayer.playerStateFlow.value == PlayerState.BUFFERING) {
                        maybeStartStallWatchdog()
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
                if (position > Duration.ZERO &&
                    !isApplyingRecovery &&
                    recoveryJob?.isActive != true &&
                    failedWatcherJob?.isActive != true
                ) {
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
                        cancelStallWatchdog()
                        cancelHealthyPlaybackWatcher()
                        if (recoveryJob?.isActive == true ||
                            failedWatcherJob?.isActive == true ||
                            _state.value !is PlaybackRecoveryState.Idle
                        ) {
                            logger.d { "User paused playback during recovery, cancelling" }
                            cancelRecovery(clearPending = true)
                        }
                    }
                    PlayerState.PLAYING -> {
                        userPausedOrStopped = false
                        cancelStallWatchdog()
                        if (!isApplyingRecovery &&
                            (_state.value is PlaybackRecoveryState.WaitingForNetwork ||
                                _state.value is PlaybackRecoveryState.Failed)
                        ) {
                            startHealthyPlaybackWatcher()
                        }
                    }
                    PlayerState.BUFFERING -> {
                        userPausedOrStopped = false
                        cancelHealthyPlaybackWatcher()
                        maybeStartStallWatchdog()
                    }
                    PlayerState.READY -> {
                        userPausedOrStopped = false
                        cancelStallWatchdog()
                        cancelHealthyPlaybackWatcher()
                    }
                    PlayerState.COMPLETED -> {
                        lastGoodPosition = Duration.ZERO
                        cancelStallWatchdog()
                        cancelHealthyPlaybackWatcher()
                        if (recoveryJob?.isActive == true ||
                            failedWatcherJob?.isActive == true ||
                            _state.value !is PlaybackRecoveryState.Idle
                        ) {
                            logger.d { "Track completed naturally, cancelling recovery" }
                            cancelRecovery(clearPending = true)
                        }
                    }
                    PlayerState.IDLE -> {
                        cancelStallWatchdog()
                        cancelHealthyPlaybackWatcher()
                    }
                }
            }
        }
    }

    private fun observeErrors() {
        scope.launch {
            audioPlayer.errorFlow.collect { error ->
                internalErrors.tryEmit(error)

                if (recoveryJob?.isActive == true || isApplyingRecovery) {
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

    private fun maybeStartStallWatchdog() {
        if (audioPlayer.playerStateFlow.value != PlayerState.BUFFERING) return
        if (userPausedOrStopped) return
        if (recoveryJob?.isActive == true || isApplyingRecovery) return

        val item = audioPlayer.currentMediaItemFlow.value ?: return
        if (!isNetworkBackedUrl(item.url)) return
        if (stallWatchdogJob?.isActive == true && stallWatchdogTrackUrl == item.url) return

        startStallWatchdog(item.url)
    }

    private fun startStallWatchdog(trackUrl: String) {
        stallWatchdogJob?.cancel()
        stallWatchdogTrackUrl = trackUrl
        stallWatchdogJob = scope.launch {
            var maxPos = audioPlayer.positionFlow.value
            var maxBuf = audioPlayer.bufferingPositionFlow.value

            while (isActive) {
                val progressed = withTimeoutOrNull(stallTimeout) {
                    coroutineScope {
                        val progress = CompletableDeferred<Unit>()
                        val posJob = launch(start = CoroutineStart.UNDISPATCHED) {
                            audioPlayer.positionFlow.collect { pos ->
                                if (pos > maxPos) {
                                    maxPos = pos
                                    progress.complete(Unit)
                                }
                            }
                        }
                        val bufJob = launch(start = CoroutineStart.UNDISPATCHED) {
                            audioPlayer.bufferingPositionFlow.collect { buf ->
                                if (buf > maxBuf) {
                                    maxBuf = buf
                                    progress.complete(Unit)
                                }
                            }
                        }
                        try {
                            progress.await()
                        } finally {
                            posJob.cancel()
                            bufJob.cancel()
                        }
                    }
                } != null

                val stillBufferingSameTrack =
                    audioPlayer.playerStateFlow.value == PlayerState.BUFFERING &&
                        audioPlayer.currentMediaItemFlow.value?.url == trackUrl &&
                        !userPausedOrStopped &&
                        recoveryJob?.isActive != true &&
                        !isApplyingRecovery

                if (!stillBufferingSameTrack) {
                    return@launch
                }

                if (progressed) {
                    continue
                }

                logger.w { "Playback stalled in BUFFERING for $stallTimeout; triggering recovery" }
                val pending = buildPendingFromCurrent() ?: return@launch
                pendingRecovery = pending
                networkMonitor.refresh()
                // Detach our own job reference before startRecovery cancels any stall watchdog
                stallWatchdogJob = null
                stallWatchdogTrackUrl = null
                startRecovery(
                    pending = pending,
                    initialError = IllegalStateException("Playback stalled while buffering"),
                    invalidateBeforeFirstAttempt = true,
                )
                return@launch
            }
        }
    }

    private fun cancelStallWatchdog() {
        stallWatchdogJob?.cancel()
        stallWatchdogJob = null
        stallWatchdogTrackUrl = null
    }

    private fun startHealthyPlaybackWatcher() {
        if (healthyPlaybackJob?.isActive == true) return
        healthyPlaybackJob = scope.launch {
            delay(healthyPlaybackDuration)
            if (audioPlayer.playerStateFlow.value == PlayerState.PLAYING &&
                !isApplyingRecovery &&
                (_state.value is PlaybackRecoveryState.WaitingForNetwork ||
                    _state.value is PlaybackRecoveryState.Failed)
            ) {
                logger.i { "Playback recovered externally after $healthyPlaybackDuration of healthy playback" }
                healthyPlaybackJob = null
                cancelRecovery(clearPending = true)
            }
        }
    }

    private fun cancelHealthyPlaybackWatcher() {
        healthyPlaybackJob?.cancel()
        healthyPlaybackJob = null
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

    private fun startRecovery(
        pending: PendingRecovery,
        initialError: Throwable?,
        invalidateBeforeFirstAttempt: Boolean = false,
    ) {
        cancelStallWatchdog()
        cancelHealthyPlaybackWatcher()
        failedWatcherJob?.cancel()
        failedWatcherJob = null
        recoveryJob?.cancel()
        recoveryJob = scope.launch {
            runRecoveryLoop(pending, initialError, invalidateBeforeFirstAttempt)
        }
    }

    private fun enterFailedState(pending: PendingRecovery, lastError: Throwable?) {
        _state.value = PlaybackRecoveryState.Failed(
            trackTitle = pending.mediaItem.title,
            message = lastError?.message,
        )
        startFailedWatcher(pending, lastError)
    }

    private fun startFailedWatcher(pending: PendingRecovery, initialError: Throwable?) {
        failedWatcherJob?.cancel()
        failedWatcherJob = scope.launch {
            var slowAttempts = 0
            var lastError = initialError

            while (isActive && _state.value is PlaybackRecoveryState.Failed && !userPausedOrStopped) {
                val wakeReason = awaitFailedWakeTrigger(allowSlowProbe = slowAttempts < maxSlowRetries)

                if (!isActive || _state.value !is PlaybackRecoveryState.Failed || userPausedOrStopped) {
                    return@launch
                }

                if (wakeReason == FailedWakeReason.CameOnline || wakeReason == FailedWakeReason.NetworkChanged) {
                    delay(settleDelay)
                    if (!isActive || _state.value !is PlaybackRecoveryState.Failed || userPausedOrStopped) {
                        return@launch
                    }
                }

                networkMonitor.refresh()
                if (!networkMonitor.isOnline) {
                    logger.i { "Network offline while in Failed state; entering WaitingForNetwork" }
                    failedWatcherJob = null
                    startRecovery(pending, initialError = lastError)
                    return@launch
                }

                if (wakeReason == FailedWakeReason.SlowProbe) {
                    slowAttempts++
                }

                logger.i {
                    "Attempting recovery from Failed state (reason=$wakeReason, slowAttempt=$slowAttempts/$maxSlowRetries) " +
                        "for '${pending.mediaItem.title}'"
                }

                pending.trackId?.let { trackId ->
                    runCatching { invalidateStreamUrl(trackId) }
                        .onFailure { logger.w(it) { "Failed to invalidate stream URL for $trackId" } }
                }

                val maxAttempts = retryDelays.size.coerceAtLeast(1)
                _state.value = PlaybackRecoveryState.Retrying(
                    attempt = 1,
                    maxAttempts = maxAttempts,
                    trackTitle = pending.mediaItem.title,
                )

                when (val result = attemptResume(pending)) {
                    ResumeResult.Success -> {
                        pendingRecovery = null
                        _state.value = PlaybackRecoveryState.Idle
                        logger.i { "Playback recovered from Failed state (reason=$wakeReason) for '${pending.mediaItem.title}'" }
                        return@launch
                    }
                    ResumeResult.Cancelled -> {
                        pendingRecovery = null
                        _state.value = PlaybackRecoveryState.Idle
                        return@launch
                    }
                    is ResumeResult.Error -> {
                        lastError = result.error
                        networkMonitor.refresh()
                        if (!networkMonitor.isOnline) {
                            failedWatcherJob = null
                            startRecovery(pending, initialError = lastError)
                            return@launch
                        }
                        _state.value = PlaybackRecoveryState.Failed(
                            trackTitle = pending.mediaItem.title,
                            message = lastError?.message,
                        )
                    }
                }
            }
        }
    }

    private suspend fun awaitFailedWakeTrigger(allowSlowProbe: Boolean): FailedWakeReason = coroutineScope {
        val result = CompletableDeferred<FailedWakeReason>()

        val statusJob = launch(start = CoroutineStart.UNDISPATCHED) {
            var sawOffline = networkMonitor.status.value == NetworkStatus.Offline
            networkMonitor.status.collect { status ->
                if (status == NetworkStatus.Offline) {
                    sawOffline = true
                } else if (sawOffline && status == NetworkStatus.Online) {
                    result.complete(FailedWakeReason.CameOnline)
                }
            }
        }

        val changeJob = launch(start = CoroutineStart.UNDISPATCHED) {
            networkMonitor.networkChanges.collect {
                result.complete(FailedWakeReason.NetworkChanged)
            }
        }

        val timerJob = if (allowSlowProbe) {
            launch {
                delay(slowRetryInterval)
                result.complete(FailedWakeReason.SlowProbe)
            }
        } else {
            null
        }

        try {
            result.await()
        } finally {
            statusJob.cancel()
            changeJob.cancel()
            timerJob?.cancel()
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
                    enterFailedState(pending, result.error)
                }
            }
        }
    }

    private suspend fun runRecoveryLoop(
        pending: PendingRecovery,
        initialError: Throwable?,
        invalidateBeforeFirstAttempt: Boolean = false,
    ) {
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

                if (attempt >= 2 || waitedForNetwork || invalidateBeforeFirstAttempt) {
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

            logger.w(lastError) {
                "Playback recovery failed after $maxAttempts attempts for '${pending.mediaItem.title}'"
            }
            enterFailedState(pending, lastError)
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

            var needsSeek = pending.resumePosition > 1.seconds
            if (needsSeek) {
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
                        needsSeek = false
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
                PlayerState.PLAYING -> {
                    if (needsSeek) {
                        try {
                            audioPlayer.seekTo(pending.resumePosition)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            return@coroutineScope ResumeResult.Error(e)
                        }
                    }
                    ResumeResult.Success
                }
                PlayerState.BUFFERING -> {
                    val playingReached = waitForStateOrError(
                        errorDeferred = errorDeferred,
                        timeout = READY_TIMEOUT,
                    ) { it == PlayerState.PLAYING }
                    if (errorDeferred.isCompleted) {
                        ResumeResult.Error(errorDeferred.getCompleted())
                    } else if (playingReached) {
                        if (needsSeek) {
                            try {
                                audioPlayer.seekTo(pending.resumePosition)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Throwable) {
                                return@coroutineScope ResumeResult.Error(e)
                            }
                        }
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
        cancelStallWatchdog()
        cancelHealthyPlaybackWatcher()
        recoveryJob?.cancel()
        recoveryJob = null
        failedWatcherJob?.cancel()
        failedWatcherJob = null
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
