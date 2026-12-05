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

package org.spotube.spotube.core.audioplayer.crossfade

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.LoopState
import org.spotube.spotube.core.audioplayer.MediaItem
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.analysis.AudioAnalysis
import org.spotube.spotube.core.audioplayer.equalizer.EqualizerCurve
import org.spotube.spotube.modules.settings.UserSettings
import org.spotube.spotube.modules.settings.UserSettingsSource
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class CrossfadeTest {
    // ---- Pure helpers ----

    @Test
    fun equalPowerCurvesKeepLoudnessSteady() {
        for (step in 0..20) {
            val p = step / 20f
            val inGain = crossfadeInGain(p)
            val outGain = crossfadeOutGain(p)
            assertTrue(abs(inGain * inGain + outGain * outGain - 1f) < 1e-4f, "power at $p")
        }
        assertEquals(0f, crossfadeInGain(-1f))
        assertEquals(1f, crossfadeInGain(2f), 1e-6f)
        assertEquals(1f, crossfadeOutGain(0f))
    }

    @Test
    fun libVlcVolumeUndoesItsCubicCurve() {
        // libVLC plays volume v at amplitude v³: the half-way point must still be 0.71 of each track.
        val mid = crossfadeInGain(0.5f)
        val v = libVlcVolumeForGain(mid)
        assertTrue(abs(v * v * v - mid) < 1e-4f)
        assertEquals(0f, libVlcVolumeForGain(0f))
        assertEquals(1f, libVlcVolumeForGain(1f), 1e-6f)
        assertEquals(1f, libVlcVolumeForGain(3f), 1e-6f)
    }

    @Test
    fun nextIndexFollowsLoopMode() {
        val list = listOf(item("a"), item("b"), item("c"))
        assertEquals(1, naturalNextIndex(list, list[0], LoopState.NONE))
        assertNull(naturalNextIndex(list, list[2], LoopState.NONE))
        assertEquals(0, naturalNextIndex(list, list[2], LoopState.ALL))
        assertNull(naturalNextIndex(list, list[0], LoopState.ONE))
        assertNull(naturalNextIndex(listOf(list[0]), list[0], LoopState.ALL))
        assertNull(naturalNextIndex(list, item("missing"), LoopState.NONE))
    }

    @Test
    fun shortTracksAndZeroFadeDontCrossfade() {
        assertTrue(canCrossfade(60.seconds, 6.seconds))
        assertTrue(!canCrossfade(15.seconds, 6.seconds))
        assertTrue(!canCrossfade(60.seconds, Duration.ZERO))
        assertEquals(12.seconds, crossfadeDuration(99))
        assertEquals(Duration.ZERO, crossfadeDuration(-3))
    }

    // ---- Smart transitions ----

    @Test
    fun withoutMeasurementsThePlanIsThePlainFade() {
        val plan = planTransition(60.seconds, 6.seconds, null, null, sameAlbum = false)!!
        assertEquals(TransitionPlan(54.seconds, 54.seconds, 60.seconds, 6.seconds, Duration.ZERO), plan)
    }

    @Test
    fun theFadeEndsWhereTheMusicDoes() {
        val plan = planTransition(60.seconds, 6.seconds, analysis(musicEnd = 52.seconds), null, sameAlbum = false)!!
        assertEquals(52.seconds, plan.end)
        assertEquals(46.seconds, plan.fadeOutFrom)
        // A long silence is kept: it is probably meant (a hidden track).
        val hidden = planTransition(120.seconds, 6.seconds, analysis(120.seconds, musicEnd = 60.seconds), null, sameAlbum = false)!!
        assertEquals(120.seconds, hidden.end)
    }

    @Test
    fun aTracksOwnFadeOutIsFollowedUpToALimit() {
        val own = planTransition(60.seconds, 4.seconds, analysis(musicEnd = 58.seconds, fadeOutStart = 50.seconds), null, false)!!
        assertEquals(50.seconds, own.fadeOutFrom)
        assertEquals(4.seconds, own.fadeIn, "the next track still fades in over the user's fade")
        val long = planTransition(60.seconds, 4.seconds, analysis(musicEnd = 58.seconds, fadeOutStart = 30.seconds), null, false)!!
        assertEquals(58.seconds - MAX_FOLLOWED_FADE, long.fadeOutFrom)
        // A fade shorter than the user's changes nothing.
        val short = planTransition(60.seconds, 6.seconds, analysis(musicEnd = 60.seconds, fadeOutStart = 57.seconds), null, false)!!
        assertEquals(54.seconds, short.fadeOutFrom)
    }

    @Test
    fun theNextTrackStartsEarlyByItsLeadingSilence() {
        val plan = planTransition(60.seconds, 6.seconds, null, analysis(musicStart = 2.seconds), sameAlbum = false)!!
        assertEquals(52.seconds, plan.handOverAt)
        assertEquals(54.seconds, plan.fadeOutFrom)
        assertEquals(2.seconds, plan.fadeInFrom)
        val long = planTransition(60.seconds, 6.seconds, null, analysis(musicStart = 30.seconds), sameAlbum = false)!!
        assertEquals(MAX_SKIPPED_LEADING_SILENCE, long.fadeInFrom)
    }

    @Test
    fun tracksOfOneAlbumPlayBackToBack() {
        assertNull(planTransition(60.seconds, 6.seconds, analysis(musicEnd = 50.seconds), null, sameAlbum = true))
        assertNull(planSilenceSkip(60.seconds, analysis(musicEnd = 50.seconds), null, sameAlbum = true))
    }

    @Test
    fun silenceSkipCutsAndStartsAfterSilence() {
        assertEquals(55.seconds to 2.seconds, planSilenceSkip(60.seconds, analysis(musicEnd = 55.seconds), analysis(musicStart = 2.seconds), false))
        assertEquals(60.seconds to 2.seconds, planSilenceSkip(60.seconds, analysis(musicEnd = 60.seconds), analysis(musicStart = 2.seconds), false))
        assertEquals(55.seconds to Duration.ZERO, planSilenceSkip(60.seconds, analysis(musicEnd = 55.seconds), null, false))
        // Too little silence to bother, or the current track was never measured.
        assertNull(planSilenceSkip(60.seconds, analysis(musicEnd = 59.8.seconds), analysis(musicStart = 100.milliseconds), false))
        assertNull(planSilenceSkip(60.seconds, null, analysis(musicStart = 2.seconds), false))
    }

    @Test
    fun smartCrossfadeSkipsTrailingSilence() = runTest {
        val hints = SimHints(mapOf("test://a" to analysis(musicEnd = 50.seconds)))
        val sim = Sim(this, fadeSeconds = 6, hints = hints)
        sim.player.startPlaying(listOf(item("a"), item("b")))
        advanceTimeBy(46.seconds)
        assertEquals(listOf(1), sim.player.jumps)
        assertEquals(44.seconds, sim.tails.single().startedAt)
        advanceTimeBy(10.seconds)
        assertTrue(sim.tails.single().released)
        assertEquals(1f, sim.player.fadeGain)
    }

    @Test
    fun smartTransitionsOffIgnoreMeasurements() = runTest {
        val hints = SimHints(mapOf("test://a" to analysis(musicEnd = 50.seconds)))
        val sim = Sim(this, fadeSeconds = 6, hints = hints, smart = false)
        sim.player.startPlaying(listOf(item("a"), item("b")))
        advanceTimeBy(56.seconds)
        assertEquals(54.seconds, sim.tails.single().startedAt)
    }

    @Test
    fun noCrossfadeWithinAnAlbum() = runTest {
        val sim = Sim(this, fadeSeconds = 6, hints = SimHints(emptyMap(), sameAlbum = true))
        sim.player.startPlaying(listOf(item("a"), item("b")))
        advanceTimeBy(59.seconds)
        assertTrue(sim.tails.isEmpty())
        assertTrue(sim.player.jumps.isEmpty())
    }

    @Test
    fun withoutCrossfadeSilenceIsStillSkipped() = runTest {
        val hints = SimHints(mapOf("test://a" to analysis(musicEnd = 55.seconds), "test://b" to analysis(musicStart = 2.seconds)))
        val sim = Sim(this, fadeSeconds = 0, hints = hints)
        sim.player.startPlaying(listOf(item("a"), item("b")))
        advanceTimeBy(54.seconds)
        assertTrue(sim.player.jumps.isEmpty())
        advanceTimeBy(2.seconds)
        assertEquals(listOf(1), sim.player.jumps)
        assertTrue(sim.player.jumpTimes.single() in 55_000L..55_300L, "cut at ${sim.player.jumpTimes.single()} ms")
        assertEquals(listOf(2.seconds), sim.player.seeks)
        assertTrue(sim.tails.isEmpty())
    }

    @Test
    fun aShortTrackHandingOverEarlyStillFadesTheNextOneIn() = runTest {
        // Hands over at 4 s (own 12 s fade from 8 s, next track's 4 s of leading silence): no
        // more than the fade itself, so "the new track's position is back near 0" must still work.
        val hints = SimHints(mapOf(
            "test://a" to analysis(duration = 20.seconds, fadeOutStart = 8.seconds),
            "test://b" to analysis(musicStart = 4.seconds)))
        val sim = Sim(this, fadeSeconds = 4, hints = hints)
        sim.player.startPlaying(listOf(item("a", 20.seconds), item("b")))
        advanceTimeBy(8.5.seconds) // the next track is 4.5 s in: 0.5 s past its leading silence
        assertEquals(listOf(1), sim.player.jumps)
        assertTrue(sim.player.fadeGain > 0.1f, "next track still muted: ${sim.player.fadeGain}")
    }

    private fun analysis(
        duration: Duration = 60.seconds,
        musicStart: Duration = Duration.ZERO,
        musicEnd: Duration = duration,
        fadeOutStart: Duration? = null) = AudioAnalysis(
        durationMs = duration.inWholeMilliseconds,
        integratedLufs = -14.0,
        samplePeakDb = -1.0,
        musicStartMs = musicStart.inWholeMilliseconds,
        musicEndMs = musicEnd.inWholeMilliseconds,
        fadeOutStartMs = fadeOutStart?.inWholeMilliseconds)

    private class SimHints(private val analyses: Map<String, AudioAnalysis>, private val sameAlbum: Boolean = false) : TransitionHints {
        override fun analysis(url: String): AudioAnalysis? = analyses[url]
        override fun sameAlbum(a: String, b: String): Boolean = sameAlbum
    }

    // ---- The service, on virtual time ----

    @Test
    fun crossfadesIntoTheNextTrack() = runTest {
        val sim = Sim(this, fadeSeconds = 6)
        sim.player.startPlaying(listOf(item("a"), item("b")))

        advanceTimeBy(53.seconds)
        assertTrue(sim.player.jumps.isEmpty(), "no jump before the fade")
        assertEquals(1, sim.tails.size, "tail prepared ahead of the fade")
        assertEquals(0f, sim.tails.single().gain)

        advanceTimeBy(2.seconds) // 55 s: the fade is under way
        assertEquals(listOf(1), sim.player.jumps)
        val tail = sim.tails.single()
        assertTrue(tail.gain in 0.6f..1f, "tail still loud early on, was ${tail.gain}")
        assertTrue(sim.player.fadeGain in 0.05f..0.6f, "next track fading in, was ${sim.player.fadeGain}")

        advanceTimeBy(2.seconds) // 57 s: half-way, where equal-power curves cross
        assertTrue(abs(tail.gain - sim.player.fadeGain) < 0.25f, "half-way ${tail.gain} vs ${sim.player.fadeGain}")

        advanceTimeBy(6.seconds) // past the fade
        assertTrue(tail.released)
        assertEquals(1f, sim.player.fadeGain)
        assertEquals(1, sim.tails.size, "no second crossfade started meanwhile")
    }

    @Test
    fun theOutgoingTrackStaysOnScreenUntilTheMidpoint() = runTest {
        val sim = Sim(this, fadeSeconds = 6)
        sim.player.startPlaying(listOf(item("a"), item("b")))
        advanceTimeBy(53.seconds)
        assertNull(sim.service.outgoing.value)

        advanceTimeBy(2.seconds) // 55 s: player already on b, screen still on a
        assertEquals("b", sim.player.currentMediaItemFlow.value?.title)
        val shown = sim.service.outgoing.value
        assertEquals("a", shown?.item?.title)
        assertTrue(shown!!.position in 54.seconds..55.5.seconds, "shows a's position, was ${shown.position}")
        assertEquals(60.seconds, shown.duration)

        advanceTimeBy(3.seconds) // 58 s: b is now the louder one
        assertNull(sim.service.outgoing.value)
    }

    @Test
    fun aSkipMidFadeShowsTheNewTrackAtOnce() = runTest {
        val sim = Sim(this, fadeSeconds = 6)
        sim.player.startPlaying(listOf(item("a"), item("b"), item("c")))
        advanceTimeBy(55.seconds)
        sim.player.userJump(2)
        advanceTimeBy(100.milliseconds)
        assertNull(sim.service.outgoing.value)
    }

    @Test
    fun handOverStartsWhereTheTailWaits() = runTest {
        val sim = Sim(this, fadeSeconds = 6)
        sim.player.startPlaying(listOf(item("a"), item("b")))
        advanceTimeBy(56.seconds)
        val tail = sim.tails.single()
        assertEquals(54.seconds, tail.startedAt)
        // The main player jumped once it reached the tail's paused position (plus the overlap).
        val jumpAt = sim.player.jumpTimes.single()
        assertTrue(jumpAt in 54_000L..54_500L, "jumped at $jumpAt ms")
    }

    @Test
    fun aTailThatIgnoresTheStartOffsetIsSeekedThere() = runTest {
        // libVLC reports "playing" at 0 s before (or instead of) applying :start-time.
        val sim = Sim(this, fadeSeconds = 6, tailHonoursStart = false)
        sim.player.startPlaying(listOf(item("a"), item("b")))
        advanceTimeBy(56.seconds)
        assertEquals(listOf(1), sim.player.jumps)
        val jumpAt = sim.player.jumpTimes.single()
        assertTrue(jumpAt in 54_000L..54_500L, "jumped at $jumpAt ms")
    }

    @Test
    fun offLastTrackLoopOneAndJamDontCrossfade() = runTest {
        val off = Sim(this, fadeSeconds = 0)
        off.player.startPlaying(listOf(item("a"), item("b")))
        val last = Sim(this, fadeSeconds = 6)
        last.player.startPlaying(listOf(item("a")))
        val loopOne = Sim(this, fadeSeconds = 6, loop = LoopState.ONE)
        loopOne.player.startPlaying(listOf(item("a"), item("b")))
        val jam = Sim(this, fadeSeconds = 6, jam = true)
        jam.player.startPlaying(listOf(item("a"), item("b")))

        advanceTimeBy(59.seconds)
        for (sim in listOf(off, last, loopOne, jam)) {
            assertTrue(sim.tails.isEmpty())
            assertTrue(sim.player.jumps.isEmpty())
            assertEquals(1f, sim.player.fadeGain)
        }
    }

    @Test
    fun loopAllWrapsToTheFirstTrack() = runTest {
        val sim = Sim(this, fadeSeconds = 4, loop = LoopState.ALL)
        sim.player.startPlaying(listOf(item("a"), item("b")), index = 1)
        advanceTimeBy(58.seconds)
        assertEquals(listOf(0), sim.player.jumps)
    }

    @Test
    fun aSkipMidFadeEndsItCleanly() = runTest {
        val sim = Sim(this, fadeSeconds = 6)
        sim.player.startPlaying(listOf(item("a"), item("b"), item("c")))
        advanceTimeBy(56.seconds)
        sim.player.userJump(2)
        advanceTimeBy(1.seconds)
        assertTrue(sim.tails.single().released)
        assertEquals(1f, sim.player.fadeGain)
    }

    @Test
    fun pausingBeforeTheFadeDropsTheTail() = runTest {
        val sim = Sim(this, fadeSeconds = 6)
        sim.player.startPlaying(listOf(item("a"), item("b")))
        advanceTimeBy(52.seconds)
        sim.player.setPaused(true)
        advanceTimeBy(1.seconds)
        assertTrue(sim.tails.single().released)
        assertTrue(sim.player.jumps.isEmpty())
        assertEquals(1f, sim.player.fadeGain)

        // Resuming prepares a new tail and still crossfades.
        sim.player.setPaused(false)
        advanceTimeBy(5.seconds)
        assertEquals(2, sim.tails.size)
        assertEquals(listOf(1), sim.player.jumps)
    }

    @Test
    fun aTailThatNeverStartsLeavesPlaybackAlone() = runTest {
        val sim = Sim(this, fadeSeconds = 6, tailStarts = false)
        sim.player.startPlaying(listOf(item("a"), item("b")))
        advanceTimeBy(59.seconds)
        assertTrue(sim.tails.single().released)
        assertTrue(sim.player.jumps.isEmpty())
        assertEquals(1f, sim.player.fadeGain)
    }

    @Test
    fun repeatOneTurnedOnBeforeTheFadeIsHonoured() = runTest {
        val sim = Sim(this, fadeSeconds = 6)
        sim.player.startPlaying(listOf(item("a"), item("b")))
        advanceTimeBy(51.seconds) // the tail is being prepared
        assertEquals(1, sim.tails.size)
        sim.player.setLoop(LoopState.ONE)
        advanceTimeBy(8.seconds)
        assertTrue(sim.player.jumps.isEmpty(), "repeat one plays the track out, jumped to ${sim.player.jumps}")
        assertTrue(sim.tails.single().released)
        assertEquals(1f, sim.player.fadeGain)
    }

    @Test
    fun aQueueReorderedBeforeTheFadeCrossfadesIntoTheNewNextTrack() = runTest {
        val sim = Sim(this, fadeSeconds = 6)
        val (a, b, c) = listOf(item("a"), item("b"), item("c"))
        sim.player.startPlaying(listOf(a, b, c))
        advanceTimeBy(51.seconds)
        sim.player.reorder(listOf(c, a, b)) // a moved to index 1: what follows it is now index 2
        advanceTimeBy(4.seconds)
        assertEquals(listOf(2), sim.player.jumps)
        assertEquals("b", sim.player.currentMediaItemFlow.value?.title)
    }

    @Test
    fun stoppingMidFadeEndsTheTail() = runTest {
        val sim = Sim(this, fadeSeconds = 6)
        sim.player.startPlaying(listOf(item("a"), item("b")))
        advanceTimeBy(55.seconds)
        assertEquals(listOf(1), sim.player.jumps)
        sim.player.stopPlayback()
        advanceTimeBy(500.milliseconds)
        assertTrue(!sim.tails.single().released, "a moment of idle (a player loading) doesn't end it")
        advanceTimeBy(1.seconds)
        assertTrue(sim.tails.single().released, "the tail doesn't play on after a stop")
        assertEquals(1f, sim.player.fadeGain)
    }

    private fun item(name: String, length: Duration = 60.seconds) =
        MediaItem(title = name, artist = "", album = "", duration = length, coverURL = "", url = "test://$name")

    /** A player, its tails and a [CrossfadeService], all on [scope]'s virtual clock. */
    private class Sim(
        scope: TestScope,
        fadeSeconds: Int,
        loop: LoopState = LoopState.NONE,
        jam: Boolean = false,
        tailStarts: Boolean = true,
        tailHonoursStart: Boolean = true,
        hints: TransitionHints? = null,
        smart: Boolean = true) {
        val tails = mutableListOf<SimTail>()
        val player = SimPlayer({ scope.testScheduler.currentTime }, loop) { now ->
            SimTail(now, tailStarts, tailHonoursStart).also { tails += it }
        }

        val service: CrossfadeService

        init {
            service = CrossfadeService(
                player,
                object : UserSettingsSource {
                    override val userSettings: StateFlow<UserSettings> = MutableStateFlow(UserSettings(crossfadeSeconds = fadeSeconds, smartTransitions = smart))
                },
                MutableStateFlow(jam),
                hints = hints,
                scope = scope.backgroundScope)
        }
    }

    private class SimTail(
        private val now: () -> Long,
        private val starts: Boolean,
        private val honoursStart: Boolean) : CrossfadeTailPlayer {
        var gain = 0f
        var released = false
        var startedAt: Duration = Duration.ZERO
        private var item: MediaItem? = null
        private var basePosMs = 0L
        private var playingSince: Long? = null
        private var openAt = Long.MAX_VALUE

        private fun posMs(): Long = basePosMs + (playingSince?.let { now() - it } ?: 0L)

        private fun open() {
            if (playingSince == null && item != null && now() >= openAt && !released) {
                playingSince = openAt
                openAt = Long.MAX_VALUE
            }
        }

        override suspend fun start(item: MediaItem, start: Duration) {
            this.item = item
            startedAt = start
            basePosMs = if (honoursStart) start.inWholeMilliseconds else 0L
            if (starts) openAt = now() + 300 // opening latency
        }

        override suspend fun pause() {
            open()
            basePosMs = posMs()
            playingSince = null
        }

        override suspend fun resume() {
            if (playingSince == null) playingSince = now()
        }

        override suspend fun seekTo(position: Duration) {
            open()
            basePosMs = position.inWholeMilliseconds
            if (playingSince != null) playingSince = now()
        }

        override suspend fun position(): Duration {
            open()
            return posMs().milliseconds
        }

        override suspend fun isPlaying(): Boolean {
            open()
            return !released && playingSince != null && !isFinished()
        }

        override suspend fun isFinished(): Boolean =
            released || (item?.let { posMs() >= it.duration.inWholeMilliseconds } ?: false)

        override suspend fun setGain(gain: Float) {
            this.gain = gain
        }

        override fun release() {
            released = true
        }
    }

    private class SimPlayer(
        private val now: () -> Long,
        loop: LoopState,
        private val newTail: (() -> Long) -> CrossfadeTailPlayer) : AudioPlayerInterface {
        val jumps = mutableListOf<Int>()
        val jumpTimes = mutableListOf<Long>()
        val seeks = mutableListOf<Duration>()
        var fadeGain = 1f
        private var basePosMs = 0L
        private var playingSince: Long? = null

        private val state = MutableStateFlow(PlayerState.IDLE)
        private val current = MutableStateFlow<MediaItem?>(null)
        private val playlist = MutableStateFlow<List<MediaItem>>(emptyList())
        private val duration = MutableStateFlow(Duration.ZERO)

        override val playerStateFlow: StateFlow<PlayerState> = state
        override val currentMediaItemFlow: StateFlow<MediaItem?> = current
        override val playlistFlow: StateFlow<List<MediaItem>> = playlist
        override val durationFlow: StateFlow<Duration> = duration
        override val positionFlow: StateFlow<Duration> = MutableStateFlow(Duration.ZERO)
        override val bufferingPositionFlow: StateFlow<Duration> = MutableStateFlow(Duration.ZERO)
        private val loopState = MutableStateFlow(loop)
        override val loopStateFlow: StateFlow<LoopState> = loopState
        override val shuffleModeFlow: StateFlow<Boolean> = MutableStateFlow(false)
        override val playbackSpeedFlow: StateFlow<Float> = MutableStateFlow(1f)
        override val volumeFlow: StateFlow<Float> = MutableStateFlow(1f)
        override val completionFlow: Flow<Unit> = emptyFlow()
        override val errorFlow: Flow<Throwable> = emptyFlow()

        private fun posMs(): Long = basePosMs + (playingSince?.let { now() - it } ?: 0L)

        fun startPlaying(items: List<MediaItem>, index: Int = 0) {
            playlist.value = items
            select(index)
            state.value = PlayerState.PLAYING
        }

        fun setPaused(paused: Boolean) {
            basePosMs = posMs()
            playingSince = if (paused) null else now()
            state.value = if (paused) PlayerState.PAUSED else PlayerState.PLAYING
        }

        fun setLoop(loop: LoopState) {
            loopState.value = loop
        }

        /** The queue reordered (or shuffled) by the user: same current item, new order. */
        fun reorder(items: List<MediaItem>) {
            playlist.value = items
        }

        /** Stopped: like the real players, the current item stays while the state goes idle. */
        fun stopPlayback() {
            basePosMs = posMs()
            playingSince = null
            state.value = PlayerState.IDLE
        }

        /** A skip by the user, which isn't recorded as a crossfade jump. */
        fun userJump(index: Int) = select(index)

        private fun select(index: Int) {
            current.value = playlist.value[index]
            duration.value = playlist.value[index].duration
            basePosMs = 0L
            playingSince = now()
        }

        override val crossfadeSupport: CrossfadeSupport = object : CrossfadeSupport {
            override suspend fun mainPosition(): Duration = posMs().milliseconds
            override suspend fun setMainFadeGain(gain: Float) {
                fadeGain = gain
            }
            override suspend fun newTailPlayer(): CrossfadeTailPlayer = newTail(now)
        }

        override suspend fun jumpTo(index: Int) {
            jumps += index
            jumpTimes += now()
            select(index)
        }

        override suspend fun play() = Unit
        override suspend fun pause() = Unit
        override suspend fun stop() = Unit
        override suspend fun seekTo(position: Duration) {
            seeks += position
            basePosMs = position.inWholeMilliseconds
            if (playingSince != null) playingSince = now()
        }
        override suspend fun loop(state: LoopState) = Unit
        override suspend fun shuffle(enabled: Boolean) = Unit
        override suspend fun load(playlist: List<MediaItem>, autoPlay: Boolean, startPosition: Int) = Unit
        override suspend fun addMediaItem(mediaItem: MediaItem) = Unit
        override suspend fun insertMediaItemAtNextIndex(mediaItem: MediaItem) = Unit
        override suspend fun removeMediaItem(mediaItem: MediaItem) = Unit
        override suspend fun moveMediaItem(fromIndex: Int, toIndex: Int) = Unit
        override suspend fun skipToNext() = Unit
        override suspend fun skipToPrevious() = Unit
        override suspend fun setVolume(volume: Float) = Unit
        override suspend fun setPlaybackSpeed(speed: Float) = Unit
        override suspend fun setEqualizer(curve: EqualizerCurve?) = Unit
        override fun isDisposed(): Boolean = false
        override fun dispose() = Unit
    }
}
