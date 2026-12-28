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

package org.spotube.spotube.core.audioplayer.recovery

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.LoopState
import org.spotube.spotube.core.audioplayer.MediaItem
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.equalizer.EqualizerCurve
import org.spotube.spotube.core.network.connectivity.NetworkMonitor
import org.spotube.spotube.core.network.connectivity.NetworkStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackRecoveryTest {

    @Test
    fun errorWhileOfflineWaitsForNetworkAndResumesAtSavedPosition() = runTest {
        val player = FakeRecoveryAudioPlayer()
        val network = FakeNetworkMonitor(NetworkStatus.Offline)
        val invalidated = mutableListOf<String>()
        val track = mediaItem(title = "Song A", url = "http://127.0.0.1:8080/stream/track-123")

        player.setPlaylist(listOf(track))
        player.setCurrentItem(track)
        player.setPlayerState(PlayerState.PLAYING)
        player.setPosition(42.seconds)

        val service = PlaybackRecoveryService(
            audioPlayer = player,
            networkMonitor = network,
            invalidateStreamUrl = { invalidated += it },
            scope = backgroundScope,
        )
        runCurrent()

        player.emitError(RuntimeException("Connection refused"))
        runCurrent()

        assertEquals(
            PlaybackRecoveryState.WaitingForNetwork(trackTitle = "Song A", resumePosition = 42.seconds),
            service.state.value,
        )
        assertTrue(player.jumpToCalls.isEmpty())
        assertTrue(network.refreshCount >= 1)

        // Come back online
        network.setStatus(NetworkStatus.Online)
        runCurrent()

        // Still within settleDelay (1500ms)
        advanceTimeBy(1000.milliseconds)
        runCurrent()
        assertTrue(player.jumpToCalls.isEmpty())

        // Past settleDelay -> invalidates URL, jumps to index 0 with autoPlay, seeks to 42s
        advanceTimeBy(600.milliseconds)
        runCurrent()
        assertEquals(listOf("track-123"), invalidated)
        assertEquals(listOf(0 to true), player.jumpToCalls)
        assertEquals(listOf(42.seconds), player.seekCalls)

        // Past healthyPlaybackDuration (3s) -> Idle
        advanceTimeBy(3.seconds)
        runCurrent()
        assertEquals(PlaybackRecoveryState.Idle, service.state.value)
    }

    @Test
    fun errorOfTrackThatWasNeverPlayedOrIsPausedDoesNotStartIt() = runTest {
        for (state in listOf(PlayerState.IDLE, PlayerState.PAUSED)) {
            val player = FakeRecoveryAudioPlayer()
            val track = mediaItem(title = "Restored", url = "http://127.0.0.1:8080/stream/track-1")
            player.setPlaylist(listOf(track))
            player.setCurrentItem(track)
            player.setPlayerState(state)
            val service = PlaybackRecoveryService(
                audioPlayer = player,
                networkMonitor = FakeNetworkMonitor(NetworkStatus.Online),
                invalidateStreamUrl = {},
                scope = backgroundScope,
            )
            runCurrent()

            player.emitError(RuntimeException("Connection refused"))
            advanceTimeBy(60.seconds)
            runCurrent()

            assertTrue(player.jumpToCalls.isEmpty(), "started while $state")
            assertEquals(PlaybackRecoveryState.Idle, service.state.value)
        }
    }

    @Test
    fun transientErrorWhileOnlineRetriesWithBackoffAndSucceedsOnSecondAttempt() = runTest {
        val player = FakeRecoveryAudioPlayer()
        val network = FakeNetworkMonitor(NetworkStatus.Online)
        val invalidated = mutableListOf<String>()
        val track0 = mediaItem(title = "Track 0", url = "http://127.0.0.1:8080/stream/track-0")
        val track1 = mediaItem(title = "Song B", url = "http://127.0.0.1:8080/manifest/track-456")

        player.setPlaylist(listOf(track0, track1))
        player.setCurrentItem(track1)
        player.setPlayerState(PlayerState.PLAYING)
        player.setPosition(15.seconds)

        var jumpAttempt = 0
        player.onJumpTo = { index, _ ->
            jumpAttempt++
            if (jumpAttempt == 1) {
                player.emitError(RuntimeException("Temporary 502"))
            } else {
                player.setCurrentItem(player.playlistFlow.value[index])
                player.setPlayerState(PlayerState.PLAYING)
            }
        }

        val service = PlaybackRecoveryService(
            audioPlayer = player,
            networkMonitor = network,
            invalidateStreamUrl = { invalidated += it },
            scope = backgroundScope,
        )
        runCurrent()

        player.emitError(RuntimeException("Stream interrupted"))
        runCurrent()

        assertEquals(
            PlaybackRecoveryState.Retrying(attempt = 1, maxAttempts = 4, trackTitle = "Song B"),
            service.state.value,
        )

        // Attempt 1 runs after 2s delay and fails
        advanceTimeBy(2.seconds)
        runCurrent()
        assertEquals(1, player.jumpToCalls.size)
        assertTrue(invalidated.isEmpty(), "Attempt 1 does not invalidate stream URL before trying")
        assertEquals(
            PlaybackRecoveryState.Retrying(attempt = 2, maxAttempts = 4, trackTitle = "Song B"),
            service.state.value,
        )

        // Attempt 2 runs after 4s delay, invalidates stream URL, and succeeds
        advanceTimeBy(4.seconds)
        runCurrent()
        assertEquals(listOf("track-456"), invalidated)
        assertEquals(listOf(1 to true, 1 to true), player.jumpToCalls)
        assertEquals(listOf(15.seconds), player.seekCalls)

        // Past healthyPlaybackDuration (3s) -> Idle
        advanceTimeBy(3.seconds)
        runCurrent()
        assertEquals(PlaybackRecoveryState.Idle, service.state.value)
    }

    @Test
    fun onlineErrorTransitionsToOfflineMidRetrySwitchesToWaitingForNetworkAndRecovers() = runTest {
        val player = FakeRecoveryAudioPlayer()
        val network = FakeNetworkMonitor(NetworkStatus.Online)
        val invalidated = mutableListOf<String>()
        val track = mediaItem(title = "Song C", url = "http://127.0.0.1:8080/stream/track-789")

        player.setPlaylist(listOf(track))
        player.setCurrentItem(track)
        player.setPlayerState(PlayerState.PLAYING)
        player.setPosition(30.seconds)

        val service = PlaybackRecoveryService(
            audioPlayer = player,
            networkMonitor = network,
            invalidateStreamUrl = { invalidated += it },
            scope = backgroundScope,
        )
        runCurrent()

        player.emitError(RuntimeException("Socket timeout"))
        runCurrent()
        assertEquals(
            PlaybackRecoveryState.Retrying(attempt = 1, maxAttempts = 4, trackTitle = "Song C"),
            service.state.value,
        )

        // Network drops offline mid-backoff
        advanceTimeBy(500.milliseconds)
        runCurrent()
        network.setStatus(NetworkStatus.Offline)
        runCurrent()

        assertEquals(
            PlaybackRecoveryState.WaitingForNetwork(trackTitle = "Song C", resumePosition = 30.seconds),
            service.state.value,
        )
        assertTrue(player.jumpToCalls.isEmpty())

        // Network comes back online
        network.setStatus(NetworkStatus.Online)
        advanceTimeBy(1500.milliseconds)
        runCurrent()

        assertEquals(listOf("track-789"), invalidated)
        assertEquals(listOf(0 to true), player.jumpToCalls)
        assertEquals(listOf(30.seconds), player.seekCalls)

        advanceTimeBy(3.seconds)
        runCurrent()
        assertEquals(PlaybackRecoveryState.Idle, service.state.value)
    }

    @Test
    fun userPauseWhileWaitingForNetworkCancelsRecovery() = runTest {
        val player = FakeRecoveryAudioPlayer()
        val network = FakeNetworkMonitor(NetworkStatus.Offline)
        val track = mediaItem(title = "Song P", url = "http://127.0.0.1:8080/stream/track-p")

        player.setPlaylist(listOf(track))
        player.setCurrentItem(track)
        player.setPlayerState(PlayerState.PLAYING)
        player.setPosition(20.seconds)

        val service = PlaybackRecoveryService(
            audioPlayer = player,
            networkMonitor = network,
            invalidateStreamUrl = {},
            scope = backgroundScope,
        )
        runCurrent()

        player.emitError(RuntimeException("Offline"))
        runCurrent()
        assertIs<PlaybackRecoveryState.WaitingForNetwork>(service.state.value)

        // User pauses
        player.setPlayerState(PlayerState.PAUSED)
        runCurrent()
        assertEquals(PlaybackRecoveryState.Idle, service.state.value)

        // Network returns -> must NOT resume
        network.setStatus(NetworkStatus.Online)
        advanceTimeBy(10.seconds)
        runCurrent()
        assertTrue(player.jumpToCalls.isEmpty())
        assertEquals(PlaybackRecoveryState.Idle, service.state.value)
    }

    @Test
    fun userTrackSwitchWhileWaitingForNetworkCancelsRecovery() = runTest {
        val player = FakeRecoveryAudioPlayer()
        val network = FakeNetworkMonitor(NetworkStatus.Offline)
        val track1 = mediaItem(title = "Track 1", url = "http://127.0.0.1:8080/stream/track-1")
        val track2 = mediaItem(title = "Track 2", url = "http://127.0.0.1:8080/stream/track-2")

        player.setPlaylist(listOf(track1, track2))
        player.setCurrentItem(track1)
        player.setPlayerState(PlayerState.PLAYING)
        player.setPosition(25.seconds)

        val service = PlaybackRecoveryService(
            audioPlayer = player,
            networkMonitor = network,
            invalidateStreamUrl = {},
            scope = backgroundScope,
        )
        runCurrent()

        player.emitError(RuntimeException("Offline"))
        runCurrent()
        assertIs<PlaybackRecoveryState.WaitingForNetwork>(service.state.value)

        // User switches to Track 2
        player.setCurrentItem(track2)
        runCurrent()
        assertEquals(PlaybackRecoveryState.Idle, service.state.value)

        // Network returns -> must NOT resume Track 1
        network.setStatus(NetworkStatus.Online)
        advanceTimeBy(10.seconds)
        runCurrent()
        assertTrue(player.jumpToCalls.isEmpty())
        assertEquals(PlaybackRecoveryState.Idle, service.state.value)
    }

    @Test
    fun localFileTrackErrorIsIgnored() = runTest {
        val player = FakeRecoveryAudioPlayer()
        val network = FakeNetworkMonitor(NetworkStatus.Offline)
        val invalidated = mutableListOf<String>()
        val localTrack = mediaItem(title = "Local Track", url = "file:///music/local.flac")

        player.setPlaylist(listOf(localTrack))
        player.setCurrentItem(localTrack)
        player.setPlayerState(PlayerState.PLAYING)
        player.setPosition(10.seconds)

        val service = PlaybackRecoveryService(
            audioPlayer = player,
            networkMonitor = network,
            invalidateStreamUrl = { invalidated += it },
            scope = backgroundScope,
        )
        runCurrent()

        player.emitError(RuntimeException("Corrupt local file"))
        advanceTimeBy(10.seconds)
        runCurrent()

        assertEquals(PlaybackRecoveryState.Idle, service.state.value)
        assertTrue(player.jumpToCalls.isEmpty())
        assertTrue(invalidated.isEmpty())
    }

    @Test
    fun retryNowFromFailedRecoversAndDismissResetsToIdle() = runTest {
        val player = FakeRecoveryAudioPlayer()
        val network = FakeNetworkMonitor(NetworkStatus.Online)
        val invalidated = mutableListOf<String>()
        val track = mediaItem(title = "Song D", url = "http://127.0.0.1:8080/stream/track-d")

        player.setPlaylist(listOf(track))
        player.setCurrentItem(track)
        player.setPlayerState(PlayerState.PLAYING)
        player.setPosition(50.seconds)

        var shouldFail = true
        player.onJumpTo = { index, _ ->
            if (shouldFail) {
                player.emitError(RuntimeException("Upstream 503"))
            } else {
                player.setCurrentItem(player.playlistFlow.value[index])
                player.setPlayerState(PlayerState.PLAYING)
            }
        }

        val service = PlaybackRecoveryService(
            audioPlayer = player,
            networkMonitor = network,
            invalidateStreamUrl = { invalidated += it },
            scope = backgroundScope,
            retryDelays = listOf(1.seconds, 2.seconds),
        )
        runCurrent()

        player.emitError(RuntimeException("Upstream 503"))
        runCurrent()

        // Exhaust both retries
        advanceTimeBy(1.seconds)
        runCurrent()
        advanceTimeBy(2.seconds)
        runCurrent()

        val failedState = assertIs<PlaybackRecoveryState.Failed>(service.state.value)
        assertEquals("Song D", failedState.trackTitle)
        assertEquals("Upstream 503", failedState.message)

        // Manual retryNow() succeeds
        shouldFail = false
        service.retryNow()
        runCurrent()
        assertEquals(listOf(50.seconds), player.seekCalls)

        advanceTimeBy(3.seconds)
        runCurrent()
        assertEquals(PlaybackRecoveryState.Idle, service.state.value)

        // Trigger WaitingForNetwork and dismiss()
        network.setStatus(NetworkStatus.Offline)
        player.emitError(RuntimeException("Lost connection"))
        runCurrent()
        assertIs<PlaybackRecoveryState.WaitingForNetwork>(service.state.value)

        val jumpsBeforeDismiss = player.jumpToCalls.size
        service.dismiss()
        assertEquals(PlaybackRecoveryState.Idle, service.state.value)

        network.setStatus(NetworkStatus.Online)
        advanceTimeBy(10.seconds)
        runCurrent()
        assertEquals(jumpsBeforeDismiss, player.jumpToCalls.size)
        assertEquals(PlaybackRecoveryState.Idle, service.state.value)
    }

    @Test
    fun bufferingStallTriggersRecoveryInvalidatesUrlAndResumesAtSavedPosition() = runTest {
        val player = FakeRecoveryAudioPlayer()
        val network = FakeNetworkMonitor(NetworkStatus.Online)
        val invalidated = mutableListOf<String>()
        val track = mediaItem(title = "Stalled Song", url = "http://127.0.0.1:8080/stream/track-stall")

        player.setPlaylist(listOf(track))
        player.setCurrentItem(track)
        player.setPlayerState(PlayerState.PLAYING)
        player.setPosition(25.seconds)
        player.setBufferingPosition(28.seconds)

        val service = PlaybackRecoveryService(
            audioPlayer = player,
            networkMonitor = network,
            invalidateStreamUrl = { invalidated += it },
            scope = backgroundScope,
            stallTimeout = 18.seconds,
        )
        runCurrent()

        // Enter BUFFERING with frozen position & bufferingPosition
        player.setPlayerState(PlayerState.BUFFERING)
        runCurrent()

        // Not yet past stallTimeout
        advanceTimeBy(17.seconds)
        runCurrent()
        assertEquals(PlaybackRecoveryState.Idle, service.state.value)
        assertTrue(player.jumpToCalls.isEmpty())

        // Past stallTimeout -> triggers recovery
        advanceTimeBy(1.seconds)
        runCurrent()
        assertEquals(
            PlaybackRecoveryState.Retrying(attempt = 1, maxAttempts = 4, trackTitle = "Stalled Song"),
            service.state.value,
        )

        // First retry runs after 2s, invalidates stalled stream URL, and resumes at 25s
        advanceTimeBy(2.seconds)
        runCurrent()
        assertEquals(listOf("track-stall"), invalidated)
        assertEquals(listOf(0 to true), player.jumpToCalls)
        assertEquals(listOf(25.seconds), player.seekCalls)

        // Past healthyPlaybackDuration (3s) -> Idle
        advanceTimeBy(3.seconds)
        runCurrent()
        assertEquals(PlaybackRecoveryState.Idle, service.state.value)
    }

    @Test
    fun slowButProgressingBufferingDoesNotTriggerStallRecovery() = runTest {
        val player = FakeRecoveryAudioPlayer()
        val network = FakeNetworkMonitor(NetworkStatus.Online)
        val invalidated = mutableListOf<String>()
        val track = mediaItem(title = "Slow 3G Song", url = "http://127.0.0.1:8080/stream/track-slow")

        player.setPlaylist(listOf(track))
        player.setCurrentItem(track)
        player.setPlayerState(PlayerState.BUFFERING)
        player.setPosition(10.seconds)
        player.setBufferingPosition(12.seconds)

        val service = PlaybackRecoveryService(
            audioPlayer = player,
            networkMonitor = network,
            invalidateStreamUrl = { invalidated += it },
            scope = backgroundScope,
            stallTimeout = 18.seconds,
        )
        runCurrent()

        // Advance 40s total (> 18s stallTimeout) while bufferingPosition keeps progressing every 10s
        for (step in 1..4) {
            advanceTimeBy(10.seconds)
            runCurrent()
            player.setBufferingPosition((12 + step * 3).seconds)
            runCurrent()
        }

        assertEquals(PlaybackRecoveryState.Idle, service.state.value)
        assertTrue(player.jumpToCalls.isEmpty())
        assertTrue(invalidated.isEmpty())
    }

    @Test
    fun userPauseWhileBufferingCancelsStallWatchdog() = runTest {
        val player = FakeRecoveryAudioPlayer()
        val network = FakeNetworkMonitor(NetworkStatus.Online)
        val invalidated = mutableListOf<String>()
        val track = mediaItem(title = "Paused Buffering Song", url = "http://127.0.0.1:8080/stream/track-pause")

        player.setPlaylist(listOf(track))
        player.setCurrentItem(track)
        player.setPlayerState(PlayerState.BUFFERING)
        player.setPosition(14.seconds)

        val service = PlaybackRecoveryService(
            audioPlayer = player,
            networkMonitor = network,
            invalidateStreamUrl = { invalidated += it },
            scope = backgroundScope,
            stallTimeout = 18.seconds,
        )
        runCurrent()

        advanceTimeBy(10.seconds)
        runCurrent()

        // User pauses while still buffering
        player.setPlayerState(PlayerState.PAUSED)
        runCurrent()

        // Long after stallTimeout would have elapsed -> no recovery triggered
        advanceTimeBy(30.seconds)
        runCurrent()
        assertEquals(PlaybackRecoveryState.Idle, service.state.value)
        assertTrue(player.jumpToCalls.isEmpty())
        assertTrue(invalidated.isEmpty())
    }

    @Test
    fun networkInterfaceSwitchWhileFailedAndOnlineImmediatelyRetriesAndRecovers() = runTest {
        val player = FakeRecoveryAudioPlayer()
        val network = FakeNetworkMonitor(NetworkStatus.Online)
        val invalidated = mutableListOf<String>()
        val track = mediaItem(title = "Handoff Song", url = "http://127.0.0.1:8080/stream/track-handoff")

        player.setPlaylist(listOf(track))
        player.setCurrentItem(track)
        player.setPlayerState(PlayerState.PLAYING)
        player.setPosition(35.seconds)

        var shouldFail = true
        player.onJumpTo = { index, _ ->
            if (shouldFail) {
                player.emitError(RuntimeException("Stale route"))
            } else {
                player.setCurrentItem(player.playlistFlow.value[index])
                player.setPlayerState(PlayerState.PLAYING)
            }
        }

        val service = PlaybackRecoveryService(
            audioPlayer = player,
            networkMonitor = network,
            invalidateStreamUrl = { invalidated += it },
            scope = backgroundScope,
            retryDelays = listOf(1.seconds, 2.seconds),
            slowRetryInterval = 30.seconds,
        )
        runCurrent()

        player.emitError(RuntimeException("Stale route"))
        runCurrent()

        // Exhaust fast retries -> Failed
        advanceTimeBy(1.seconds)
        runCurrent()
        advanceTimeBy(2.seconds)
        runCurrent()
        assertIs<PlaybackRecoveryState.Failed>(service.state.value)

        val jumpsBeforeSwitch = player.jumpToCalls.size

        // Simulate Wi-Fi -> 5G handoff while OS status remains Online
        shouldFail = false
        network.emitNetworkChange()
        runCurrent()

        // Retries right after settleDelay (1500ms), long before slowRetryInterval (30s)
        advanceTimeBy(1500.milliseconds)
        runCurrent()
        assertEquals(jumpsBeforeSwitch + 1, player.jumpToCalls.size)
        assertTrue(invalidated.contains("track-handoff"))
        assertEquals(listOf(35.seconds), player.seekCalls)

        // Past healthyPlaybackDuration (3s) -> Idle
        advanceTimeBy(3.seconds)
        runCurrent()
        assertEquals(PlaybackRecoveryState.Idle, service.state.value)
    }

    @Test
    fun slowBackgroundRetryOnZombieOnlineNetworkRecoversAutomatically() = runTest {
        val player = FakeRecoveryAudioPlayer()
        val network = FakeNetworkMonitor(NetworkStatus.Online)
        val invalidated = mutableListOf<String>()
        val track = mediaItem(title = "Zombie Song", url = "http://127.0.0.1:8080/stream/track-zombie")

        player.setPlaylist(listOf(track))
        player.setCurrentItem(track)
        player.setPlayerState(PlayerState.PLAYING)
        player.setPosition(48.seconds)

        var shouldFail = true
        player.onJumpTo = { index, _ ->
            if (shouldFail) {
                player.emitError(RuntimeException("Zombie timeout"))
            } else {
                player.setCurrentItem(player.playlistFlow.value[index])
                player.setPlayerState(PlayerState.PLAYING)
            }
        }

        val service = PlaybackRecoveryService(
            audioPlayer = player,
            networkMonitor = network,
            invalidateStreamUrl = { invalidated += it },
            scope = backgroundScope,
            retryDelays = listOf(1.seconds, 2.seconds),
            slowRetryInterval = 30.seconds,
            maxSlowRetries = 5,
        )
        runCurrent()

        player.emitError(RuntimeException("Zombie timeout"))
        runCurrent()

        // Exhaust fast retries -> Failed
        advanceTimeBy(1.seconds)
        runCurrent()
        advanceTimeBy(2.seconds)
        runCurrent()
        assertIs<PlaybackRecoveryState.Failed>(service.state.value)

        // First slow probe after 30s still fails -> remains Failed
        advanceTimeBy(30.seconds)
        runCurrent()
        assertIs<PlaybackRecoveryState.Failed>(service.state.value)

        // Zombie network silently recovers (no status change or networkChanges event)
        shouldFail = false

        // Second slow probe after another 30s succeeds and resumes at 48s
        advanceTimeBy(30.seconds)
        runCurrent()
        assertTrue(invalidated.contains("track-zombie"))
        assertEquals(listOf(48.seconds), player.seekCalls)

        // Past healthyPlaybackDuration (3s) -> Idle
        advanceTimeBy(3.seconds)
        runCurrent()
        assertEquals(PlaybackRecoveryState.Idle, service.state.value)
    }

    @Test
    fun slowInitialBufferingStillSeeksToSavedPositionWhenPlayingStarts() = runTest {
        val player = FakeRecoveryAudioPlayer()
        val network = FakeNetworkMonitor(NetworkStatus.Online)
        val track = mediaItem(title = "Slow Buffer Song", url = "http://127.0.0.1:8080/stream/track-slow-buf")

        player.setPlaylist(listOf(track))
        player.setCurrentItem(track)
        player.setPlayerState(PlayerState.PLAYING)
        player.setPosition(65.seconds)

        // jumpTo enters BUFFERING instead of immediately PLAYING
        player.onJumpTo = { index, _ ->
            player.setCurrentItem(player.playlistFlow.value[index])
            player.setPlayerState(PlayerState.BUFFERING)
        }

        val service = PlaybackRecoveryService(
            audioPlayer = player,
            networkMonitor = network,
            invalidateStreamUrl = {},
            scope = backgroundScope,
            retryDelays = listOf(1.seconds),
        )
        runCurrent()

        player.emitError(RuntimeException("Transient drop"))
        runCurrent()

        // Attempt 1 starts at 1s -> player is BUFFERING
        advanceTimeBy(1.seconds)
        runCurrent()
        assertEquals(listOf(0 to true), player.jumpToCalls)
        assertTrue(player.seekCalls.isEmpty())

        // Buffering takes 6s (> READY_TIMEOUT of 5s) before reaching PLAYING
        advanceTimeBy(6.seconds)
        runCurrent()
        player.setPlayerState(PlayerState.PLAYING)
        runCurrent()

        // Finish remaining healthyPlaybackDuration -> must seek to 65s and reach Idle
        advanceTimeBy(3.seconds)
        runCurrent()
        assertEquals(listOf(65.seconds), player.seekCalls)
        assertEquals(PlaybackRecoveryState.Idle, service.state.value)
    }

    @Test
    fun manualResumeDuringRetryingBackoffCancelsRecovery() = runTest {
        val player = FakeRecoveryAudioPlayer()
        val network = FakeNetworkMonitor(NetworkStatus.Online)
        val track = mediaItem(title = "Manual Resume Song", url = "http://127.0.0.1:8080/stream/track-manual")

        player.setPlaylist(listOf(track))
        player.setCurrentItem(track)
        player.setPlayerState(PlayerState.PLAYING)
        player.setPosition(40.seconds)

        val service = PlaybackRecoveryService(
            audioPlayer = player,
            networkMonitor = network,
            invalidateStreamUrl = {},
            scope = backgroundScope,
            retryDelays = listOf(10.seconds),
            healthyPlaybackDuration = 3.seconds,
        )
        runCurrent()

        player.emitError(RuntimeException("Transient error"))
        runCurrent()
        assertIs<PlaybackRecoveryState.Retrying>(service.state.value)

        // User manually presses Play during the 10s backoff delay
        advanceTimeBy(1.seconds)
        runCurrent()
        player.setPlayerState(PlayerState.PLAYING)
        runCurrent()

        // After 3s of healthy playback, recovery cancels before the 10s retry fires
        advanceTimeBy(3.seconds)
        runCurrent()
        assertEquals(PlaybackRecoveryState.Idle, service.state.value)

        // Past the original 10s backoff -> must NOT jumpTo or rewind
        advanceTimeBy(10.seconds)
        runCurrent()
        assertTrue(player.jumpToCalls.isEmpty())
        assertTrue(player.seekCalls.isEmpty())
    }

    private fun mediaItem(title: String, url: String) = MediaItem(
        title = title,
        artist = "Artist",
        album = "Album",
        duration = 180.seconds,
        coverURL = "",
        url = url,
    )

    private class FakeNetworkMonitor(initial: NetworkStatus) : NetworkMonitor {
        private val _status = MutableStateFlow(initial)
        override val status: StateFlow<NetworkStatus> = _status.asStateFlow()

        private val _networkChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
        override val networkChanges: Flow<Unit> = _networkChanges.asSharedFlow()

        var refreshCount = 0

        override fun refresh() {
            refreshCount++
        }

        fun setStatus(newStatus: NetworkStatus) {
            _status.value = newStatus
        }

        fun emitNetworkChange() {
            _networkChanges.tryEmit(Unit)
        }
    }

    private class FakeRecoveryAudioPlayer : AudioPlayerInterface {
        private val _playerStateFlow = MutableStateFlow(PlayerState.IDLE)
        override val playerStateFlow: StateFlow<PlayerState> = _playerStateFlow.asStateFlow()

        private val _currentMediaItemFlow = MutableStateFlow<MediaItem?>(null)
        override val currentMediaItemFlow: StateFlow<MediaItem?> = _currentMediaItemFlow.asStateFlow()

        private val _playlistFlow = MutableStateFlow<List<MediaItem>>(emptyList())
        override val playlistFlow: StateFlow<List<MediaItem>> = _playlistFlow.asStateFlow()

        private val _durationFlow = MutableStateFlow(180.seconds)
        override val durationFlow: StateFlow<Duration> = _durationFlow.asStateFlow()

        private val _positionFlow = MutableStateFlow(Duration.ZERO)
        override val positionFlow: StateFlow<Duration> = _positionFlow.asStateFlow()

        private val _bufferingPositionFlow = MutableStateFlow(Duration.ZERO)
        override val bufferingPositionFlow: StateFlow<Duration> = _bufferingPositionFlow.asStateFlow()

        private val _loopStateFlow = MutableStateFlow(LoopState.NONE)
        override val loopStateFlow: StateFlow<LoopState> = _loopStateFlow.asStateFlow()

        private val _shuffleModeFlow = MutableStateFlow(false)
        override val shuffleModeFlow: StateFlow<Boolean> = _shuffleModeFlow.asStateFlow()

        private val _playbackSpeedFlow = MutableStateFlow(1f)
        override val playbackSpeedFlow: StateFlow<Float> = _playbackSpeedFlow.asStateFlow()

        private val _volumeFlow = MutableStateFlow(1f)
        override val volumeFlow: StateFlow<Float> = _volumeFlow.asStateFlow()

        private val _completionFlow = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
        override val completionFlow: Flow<Unit> = _completionFlow.asSharedFlow()

        private val _errorFlow = MutableSharedFlow<Throwable>(extraBufferCapacity = 8)
        override val errorFlow: Flow<Throwable> = _errorFlow.asSharedFlow()

        val jumpToCalls = mutableListOf<Pair<Int, Boolean>>()
        val seekCalls = mutableListOf<Duration>()

        var onJumpTo: (index: Int, autoPlay: Boolean) -> Unit = { index, autoPlay ->
            _currentMediaItemFlow.value = _playlistFlow.value.getOrNull(index)
            _playerStateFlow.value = if (autoPlay) PlayerState.PLAYING else PlayerState.READY
        }

        fun setPlaylist(items: List<MediaItem>) {
            _playlistFlow.value = items
        }

        fun setCurrentItem(item: MediaItem?) {
            _currentMediaItemFlow.value = item
        }

        fun setPlayerState(state: PlayerState) {
            _playerStateFlow.value = state
        }

        fun setPosition(position: Duration) {
            _positionFlow.value = position
        }

        fun setBufferingPosition(position: Duration) {
            _bufferingPositionFlow.value = position
        }

        fun emitError(error: Throwable) {
            _playerStateFlow.value = PlayerState.IDLE
            _positionFlow.value = Duration.ZERO
            _errorFlow.tryEmit(error)
        }

        override suspend fun play() {
            _playerStateFlow.value = PlayerState.PLAYING
        }

        override suspend fun pause() {
            _playerStateFlow.value = PlayerState.PAUSED
        }

        override suspend fun stop() {
            _playerStateFlow.value = PlayerState.IDLE
        }

        override suspend fun seekTo(position: Duration) {
            seekCalls += position
            _positionFlow.value = position
        }

        override suspend fun loop(state: LoopState) {
            _loopStateFlow.value = state
        }

        override suspend fun shuffle(enabled: Boolean) {
            _shuffleModeFlow.value = enabled
        }

        override suspend fun load(playlist: List<MediaItem>, autoPlay: Boolean, startPosition: Int) {
            _playlistFlow.value = playlist
            _currentMediaItemFlow.value = playlist.getOrNull(startPosition)
            _playerStateFlow.value = if (autoPlay) PlayerState.PLAYING else PlayerState.READY
        }

        override suspend fun addMediaItem(mediaItem: MediaItem) {
            _playlistFlow.value = _playlistFlow.value + mediaItem
        }

        override suspend fun insertMediaItemAtNextIndex(mediaItem: MediaItem) {
            _playlistFlow.value = _playlistFlow.value + mediaItem
        }

        override suspend fun removeMediaItem(mediaItem: MediaItem) {
            _playlistFlow.value = _playlistFlow.value.filter { it.url != mediaItem.url }
        }

        override suspend fun moveMediaItem(fromIndex: Int, toIndex: Int) = Unit
        override suspend fun skipToNext() = Unit
        override suspend fun skipToPrevious() = Unit

        override suspend fun jumpTo(index: Int) {
            jumpTo(index, autoPlay = true)
        }

        override suspend fun jumpTo(index: Int, autoPlay: Boolean) {
            jumpToCalls += index to autoPlay
            onJumpTo(index, autoPlay)
        }

        override suspend fun setVolume(volume: Float) {
            _volumeFlow.value = volume
        }

        override suspend fun setPlaybackSpeed(speed: Float) {
            _playbackSpeedFlow.value = speed
        }

        override suspend fun setEqualizer(curve: EqualizerCurve?) = Unit
        override fun isDisposed(): Boolean = false
        override fun dispose() = Unit
    }
}
