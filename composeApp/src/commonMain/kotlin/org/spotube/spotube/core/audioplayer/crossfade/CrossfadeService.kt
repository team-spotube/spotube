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

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.MediaItem
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.modules.settings.UserSettingsSource
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * Crossfades from one track into the next when a track ends by itself (Koin, created at start).
 *
 * The main player never plays two tracks at once. Instead, shortly before the fade, a muted
 * [CrossfadeTailPlayer] opens the same track at the point where the fade will start and waits there.
 * When the main player reaches that point the tail takes over the outgoing track (a short overlap
 * hides the hand-over), the main player jumps to the next track at gain 0, and the two cross over
 * with equal-power curves: the tail fades out, the main player fades in. Queue, media session, Jam
 * and remote control only ever see an ordinary track change.
 *
 * Only natural track ends crossfade: skips, seeks, pauses and Jam sessions behave as before, and
 * anything unexpected (a skip mid-fade, a seek past the fade, a failing tail) cancels the fade
 * without touching playback. Nothing runs unless crossfade (or smart transitions) is on and the
 * player is playing.
 *
 * Smart transitions ([TransitionHints], from the tracks' measurements) shape each fade with
 * [planTransition]: it ends where the music does, follows a track's own fade-out, skips the next
 * track's leading silence, and tracks of one album play back to back. With crossfade off they
 * still skip the silence between tracks ([planSilenceSkip]).
 */
class CrossfadeService(
    private val audioPlayer: AudioPlayerInterface,
    private val settings: UserSettingsSource,
    /** True while in a Jam room: guests follow the host's clock, so neither side crossfades. */
    jamActive: Flow<Boolean>?,
    private val hints: TransitionHints? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)) {
    private val log = Logger.withTag("CrossfadeService")
    private val support: CrossfadeSupport? = audioPlayer.crossfadeSupport

    /** The running fade; a new one is never prepared while it lasts. */
    private var fadeJob: Job? = null

    private val _outgoing = MutableStateFlow<CrossfadeOutgoing?>(null)

    /**
     * The track fading out, until the incoming one becomes the louder of the two. Display only:
     * player screens keep showing it meanwhile (`NowPlayingDisplay`); everything else follows the
     * main player, which already moved on.
     */
    val outgoing: StateFlow<CrossfadeOutgoing?> = _outgoing.asStateFlow()

    init {
        if (support != null) {
            scope.launch {
                combine(
                    settings.userSettings,
                    jamActive ?: flowOf(false),
                    audioPlayer.playerStateFlow) { s, jam, state ->
                    // Buffering/ready blips (libVLC reports them all the time while playing) must not
                    // restart the watch: that would drop a prepared tail. Only a real stop does.
                    when {
                        jam || state !in RUNNING_STATES -> Mode.OFF
                        else -> Mode(crossfadeDuration(s.crossfadeSeconds), s.smartTransitions && hints != null)
                    }
                }.distinctUntilChanged().collectLatest { mode ->
                    when {
                        mode.fade > Duration.ZERO -> watch(support, mode.fade)
                        mode.smart && hints != null -> watchSilence(support, hints)
                    }
                }
            }
        }
    }

    /** Waits for the current track to near its end, then hands over to [crossfade]. Cancelled on pause. */
    private suspend fun watch(support: CrossfadeSupport, fade: Duration) {
        // A track whose fade was given up on (a seek past it, a tail that never started) just ends.
        // It only applies to this play of that track: on any track change it is forgotten, so
        // playing the track again from its start crossfades as usual.
        var skippedUrl: String? = null
        while (scope.isActive) {
            if (fadeJob?.isActive == true) {
                delay(IDLE_POLL)
                continue
            }
            val current = audioPlayer.currentMediaItemFlow.value
            // The skip applies to this play of that track only: any other track (or an empty
            // player) forgets it, so playing it again from its start crossfades as usual.
            if (current == null || current.url != skippedUrl) skippedUrl = null
            val duration = audioPlayer.durationFlow.value.takeIf { it > Duration.ZERO } ?: current?.duration ?: Duration.ZERO
            val nextIndex = naturalNextIndex(audioPlayer.playlistFlow.value, current, audioPlayer.loopStateFlow.value)
            if (current == null || nextIndex == null || current.url == skippedUrl || !canCrossfade(duration, fade)) {
                delay(IDLE_POLL)
                continue
            }
            // Planned again on every turn until the tail is prepared: the measurements of the next
            // track usually arrive while this one plays.
            val plan = plan(current, audioPlayer.playlistFlow.value.getOrNull(nextIndex), duration, fade)
            if (plan == null) {
                log.i { "Transition ${current.title}: no crossfade, the next track is from the same album (gapless)" }
                skippedUrl = current.url
                continue
            }
            val fadeStart = plan.handOverAt
            val position = support.mainPosition()
            val untilPrepare = fadeStart - CROSSFADE_PREPARE_LEAD - position
            when {
                untilPrepare > Duration.ZERO -> delay(untilPrepare.coerceAtMost(IDLE_POLL))
                position >= fadeStart -> {
                    // Already inside the fade window (e.g. a seek near the end): let it end normally.
                    skippedUrl = current.url
                }
                else -> if (!crossfade(support, current, plan, fade, duration)) skippedUrl = current.url
            }
        }
    }

    /** The transition out of [current]: a smart one when enabled and measured, else the plain fade. */
    private fun plan(current: MediaItem, next: MediaItem?, duration: Duration, fade: Duration): TransitionPlan? {
        val hints = hints?.takeIf { settings.userSettings.value.smartTransitions }
            ?: return planTransition(duration, fade, null, null, sameAlbum = false)
        return planTransition(
            duration, fade,
            current = hints.analysis(current.url),
            next = next?.let { hints.analysis(it.url) },
            sameAlbum = next != null && hints.sameAlbum(current.url, next.url))
    }

    private fun logPlan(current: MediaItem, plan: TransitionPlan, fade: Duration, duration: Duration) {
        val next = resolveNext(current)?.second
        val hints = hints?.takeIf { settings.userSettings.value.smartTransitions }
        log.i {
            "Transition ${current.title} -> ${next?.title ?: "?"}: " + describeTransition(
                plan, duration, fade,
                smart = hints != null,
                currentMeasured = hints?.analysis(current.url) != null,
                nextMeasured = next != null && hints?.analysis(next.url) != null)
        }
    }

    /**
     * Prepares a tail player at the [plan]'s hand-over and, once the main player gets there, starts
     * the fade. Returns false when the fade was given up on for this track.
     */
    private suspend fun crossfade(
        support: CrossfadeSupport,
        current: MediaItem,
        plan: TransitionPlan,
        fade: Duration,
        duration: Duration): Boolean {
        val fadeStart = plan.handOverAt
        logPlan(current, plan, fade, duration)
        val tail = support.newTailPlayer()
        var handedOver = false
        // The tail's gain, for the abort path below: before the hand-over it is silent (a hard
        // release is silent too), and during the hand-over's ramp it is audible (fade it out).
        var tailGain = 0f
        try {
            tail.start(current, fadeStart)
            val ready = withTimeoutOrNull(TAIL_START_TIMEOUT) {
                while (!tail.isPlaying()) {
                    if (tail.isFinished()) return@withTimeoutOrNull false
                    delay(FAST_POLL)
                }
                true
            } == true
            if (!ready) {
                log.w { "Tail player didn't start, playing ${current.title} out without a crossfade" }
                return false
            }
            // "Playing" can come before the start offset shows in the position (libVLC), and a
            // player may ignore the offset altogether: wait for it, seeking there once if needed.
            val inPlace = withTimeoutOrNull(TAIL_START_TIMEOUT) {
                var waited = Duration.ZERO
                var sought = false
                while (tail.position() < fadeStart - SEEK_TOLERANCE) {
                    if (tail.isFinished()) return@withTimeoutOrNull false
                    if (!sought && waited > TAIL_SEEK_AFTER) {
                        tail.seekTo(fadeStart)
                        sought = true
                    }
                    delay(FAST_POLL)
                    waited += FAST_POLL
                }
                true
            } == true
            if (!inPlace) {
                log.w { "Tail player never reached ${fadeStart}, playing ${current.title} out without a crossfade" }
                return false
            }
            tail.pause()
            tail.setGain(0f)
            val handOverAt = tail.position()

            // Wait for the main player to reach the tail (or, for players that need it, to get close).
            val lead = support.handOverLead
            while (true) {
                if (audioPlayer.currentMediaItemFlow.value?.url != current.url) return true
                val position = support.mainPosition()
                if (position >= handOverAt - lead) break
                if (position < fadeStart - CROSSFADE_PREPARE_LEAD - SEEK_TOLERANCE) {
                    log.d { "Seeked back before the crossfade of ${current.title}, preparing again later" }
                    return true
                }
                val remaining = handOverAt - lead - position
                delay(if (remaining > 1.seconds) (remaining - 500.milliseconds).coerceAtMost(IDLE_POLL) else FAST_POLL)
            }
            if (support.mainPosition() > handOverAt + SEEK_TOLERANCE) {
                log.d { "Seeked past the crossfade of ${current.title}" }
                return false
            }

            // Read again: repeat, shuffle or the queue may have changed while the tail was prepared.
            val planned = resolveNext(current)
            if (planned == null) {
                log.d { "${current.title} no longer moves on to another track, playing it out" }
                return false
            }
            // Shown from where the outgoing track really is, not from handOverAt: the hand-over
            // below blocks for seconds (the tail is parked, started and aligned), and jumping the
            // displayed progress to the crossing now would snap it forward and freeze it there.
            // runFade advances it again once the tail is audible at the crossing.
            _outgoing.value = CrossfadeOutgoing(current, support.mainPosition(), duration)
            val next = when (support.handOver(tail, handOverAt, plan.end, plan.fadeIn, plan.fadeOutFrom, plan.fadeInFrom)) {
                null -> handOverTo(support, tail, current, planned) { gain -> tailGain = gain }
                true -> jumpToNext(current, planned)
                false -> {
                    log.w { "Hand-over to the tail failed, playing ${current.title} out without a crossfade" }
                    return false
                }
            }
            handedOver = true
            // The outgoing track fades out over what is left of its music, so it reaches silence
            // right as the music ends even when the tail parked a little late.
            val fadeOutFrom = maxOf(plan.fadeOutFrom, handOverAt)
            val fadeOut = (plan.end - fadeOutFrom).coerceAtLeast(MIN_FADE_OUT)
            fadeJob = scope.launch { runFade(support, tail, next, handOverAt, fadeOutFrom, fadeOut, plan.fadeInFrom, fade) }
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.w(e) { "Crossfade failed, playing on without it" }
            return false
        } finally {
            if (!handedOver) {
                _outgoing.value = null
                // A cancellation inside the hand-over's ramp (or a failed jumpTo after it)
                // finds the tail audible: fade it out instead of cutting it to a click. Before
                // the hand-over it is silent, so releasing it is inaudible.
                withContext(NonCancellable) {
                    if (tailGain > 0f) fadeOutAndRelease(tail, tailGain) else tail.release()
                    // A pause during the hand-over cancels it with the main player partly ducked.
                    support.setMainFadeGain(1f)
                }
            }
        }
    }

    /**
     * The hand-over: both players play the same audio for [CROSSFADE_HAND_OVER] while the main one ducks under
     * the tail, which hides the small timing difference between them; then the main player moves on.
     */
    private suspend fun handOverTo(
        support: CrossfadeSupport,
        tail: CrossfadeTailPlayer,
        current: MediaItem,
        planned: Pair<Int, MediaItem>,
        onTailGain: (Float) -> Unit): MediaItem {
        tail.resume()
        val steps = (CROSSFADE_HAND_OVER / FAST_POLL).toInt().coerceAtLeast(1)
        for (step in 1..steps) {
            val progress = step.toFloat() / steps
            val gain = crossfadeInGain(progress)
            tail.setGain(gain)
            onTailGain(gain)
            support.setMainFadeGain(crossfadeOutGain(progress))
            delay(FAST_POLL)
        }
        return jumpToNext(current, planned)
    }

    /**
     * Where [current] goes when it ends, read now. Null when it doesn't move on (repeat one, or the
     * last track without repeat all).
     */
    private fun resolveNext(current: MediaItem): Pair<Int, MediaItem>? {
        val playlist = audioPlayer.playlistFlow.value
        val index = naturalNextIndex(playlist, current, audioPlayer.loopStateFlow.value) ?: return null
        return playlist.getOrNull(index)?.let { index to it }
    }

    /**
     * Moves the main player on once it is silent and the tail carries the outgoing track. The next
     * track is read once more (the hand-over takes a moment); if nothing follows any more, the
     * planned one still plays, since the main player can't stay silent.
     */
    private suspend fun jumpToNext(current: MediaItem, planned: Pair<Int, MediaItem>): MediaItem {
        val (index, next) = resolveNext(current) ?: planned
        log.d { "Crossfading into ${next.title}" }
        audioPlayer.jumpTo(index)
        return next
    }

    /**
     * Fades the tail out by its own position (from [fadeOutFrom], over [fadeOut]) and the main
     * player in by the new track's position (from [fadeInFrom], over [fade]).
     */
    private suspend fun runFade(
        support: CrossfadeSupport,
        tail: CrossfadeTailPlayer,
        next: MediaItem,
        handOverAt: Duration,
        fadeOutFrom: Duration,
        fadeOut: Duration,
        fadeInFrom: Duration,
        fade: Duration) {
        var tailGain = 1f
        var tailDone = false
        var tailPosition = handOverAt
        // Right after the jump some players still report the old track's position for a moment;
        // the new track counts as started once its position is back near 0 (or after a while,
        // in case the user seeked it straight away).
        var mainStarted = false
        val handedOverAt = TimeSource.Monotonic.markNow()
        var stoppedFor = Duration.ZERO
        try {
            withTimeoutOrNull(fade * 2 + FADE_TIMEOUT_SLACK) {
                while (true) {
                    if (audioPlayer.currentMediaItemFlow.value?.url != next.url) break // skipped mid-fade
                    val state = audioPlayer.playerStateFlow.value
                    // Stopped, or the new track failed or ended: the tail goes too. Players pass
                    // through these states for a moment while they load the next track, so only a
                    // lasting one counts.
                    if (state == PlayerState.IDLE || state == PlayerState.COMPLETED) {
                        if (stoppedFor >= STOP_GRACE) break
                        stoppedFor += FAST_POLL // at least: each turn also waits for the player
                    } else {
                        stoppedFor = Duration.ZERO
                    }
                    if (!tailDone) {
                        when {
                            tail.isFinished() -> tailDone = true
                            state == PlayerState.PAUSED -> if (tail.isPlaying()) tail.pause()
                            else -> {
                                if (!tail.isPlaying()) tail.resume()
                                tailPosition = tail.position()
                                val progress = ((tailPosition - fadeOutFrom) / fadeOut).toFloat()
                                tailGain = crossfadeOutGain(progress)
                                tail.setGain(tailGain)
                                if (progress >= 1f) tailDone = true
                            }
                        }
                        if (tailDone) tail.release()
                    }
                    val mainPosition = support.mainPosition()
                    if (!mainStarted) {
                        mainStarted = mainPosition < (handOverAt - fade).coerceAtLeast(handOverAt / 2) ||
                            handedOverAt.elapsedNow() > MAIN_START_GRACE
                    }
                    val mainProgress = if (mainStarted) ((mainPosition - fadeInFrom) / fade).toFloat().coerceAtLeast(0f) else 0f
                    val mainGain = crossfadeInGain(mainProgress)
                    support.setMainFadeGain(mainGain)
                    _outgoing.value?.let { shown ->
                        _outgoing.value = when {
                            tailDone || mainGain >= tailGain -> null // past the midpoint: show the new track
                            tailPosition - shown.position >= DISPLAY_STEP -> shown.copy(position = tailPosition)
                            else -> shown
                        }
                    }
                    if (tailDone && mainProgress >= 1f) break
                    delay(FAST_POLL)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.w(e) { "Crossfade interrupted" }
        } finally {
            _outgoing.value = null
            withContext(NonCancellable) {
                if (!tailDone) fadeOutAndRelease(tail, tailGain)
                support.setMainFadeGain(1f)
            }
        }
    }

    /**
     * Smart transitions without a crossfade: cuts to the next track where the music ends and starts
     * it after its leading silence ([planSilenceSkip]). Only for tracks that end by themselves.
     */
    private suspend fun watchSilence(support: CrossfadeSupport, hints: TransitionHints) {
        var handledUrl: String? = null
        while (scope.isActive) {
            val current = audioPlayer.currentMediaItemFlow.value
            val playlist = audioPlayer.playlistFlow.value
            val nextIndex = naturalNextIndex(playlist, current, audioPlayer.loopStateFlow.value)
            val next = nextIndex?.let(playlist::getOrNull)
            val duration = audioPlayer.durationFlow.value.takeIf { it > Duration.ZERO } ?: current?.duration ?: Duration.ZERO
            if (current == null || next == null || nextIndex == null || current.url == handledUrl) {
                delay(IDLE_POLL)
                continue
            }
            val plan = planSilenceSkip(duration, hints.analysis(current.url), hints.analysis(next.url), hints.sameAlbum(current.url, next.url))
            if (plan == null) {
                delay(IDLE_POLL)
                continue
            }
            val (cut, start) = plan
            // No trailing silence to cut: the track ends by itself, then the next one's silence is skipped.
            val cuts = cut < duration
            val position = support.mainPosition()
            val remaining = cut - position
            when {
                remaining > 1.seconds -> delay((remaining - 500.milliseconds).coerceAtMost(IDLE_POLL))
                // A seek past the cut lets the track end as it is.
                cuts && remaining < -SEEK_TOLERANCE -> handledUrl = current.url
                cuts && remaining > Duration.ZERO -> delay(FAST_POLL)
                else -> {
                    handledUrl = current.url
                    skipSilence(current, next, nextIndex, cuts, start)
                }
            }
        }
    }

    /** Moves on to [next] (if [cut], the music of [current] is over) and seeks past its leading silence. */
    private suspend fun skipSilence(current: MediaItem, next: MediaItem, nextIndex: Int, cut: Boolean, start: Duration) {
        if (cut) {
            log.i { "Skipping the trailing silence of ${current.title} at ${formatPlaybackTime(audioPlayer.positionFlow.value)}" }
            audioPlayer.jumpTo(nextIndex)
        }
        if (start <= Duration.ZERO) return
        // Wait for the next track to be on and playing, then skip its silence (unless the user moved on).
        val ready = withTimeoutOrNull(NEXT_TRACK_TIMEOUT) {
            while (audioPlayer.currentMediaItemFlow.value?.url != next.url || audioPlayer.playerStateFlow.value != PlayerState.PLAYING) {
                if (audioPlayer.currentMediaItemFlow.value?.url !in setOf(current.url, next.url)) return@withTimeoutOrNull false
                delay(FAST_POLL)
            }
            true
        } == true
        if (!ready) return
        var position = audioPlayer.positionFlow.value
        // The position is polled and not reset by a jump, so right after the switch it can still
        // report the outgoing track's position (which is past the next track's silence, and would
        // silently skip the skip). Only that case is worth waiting for: the first reading of the
        // new track stands, and a reading already inside the silence is as good as a fresh one.
        if (position >= start) {
            val atReady = position
            withTimeoutOrNull(NEXT_TRACK_TIMEOUT) {
                while (audioPlayer.positionFlow.value == atReady) {
                    if (audioPlayer.currentMediaItemFlow.value?.url != next.url) return@withTimeoutOrNull Unit
                    delay(FAST_POLL)
                }
                position = audioPlayer.positionFlow.value
            }
        }
        if (position < start) {
            log.i { "Skipping the leading silence of ${next.title}: seeking to ${formatPlaybackTime(start)}" }
            audioPlayer.seekTo(start)
        }
    }

    /** What the service does: crossfade over [fade] (0 = off), and whether transitions are smart. */
    private data class Mode(val fade: Duration, val smart: Boolean) {
        companion object {
            val OFF = Mode(Duration.ZERO, false)
        }
    }

    /** Ends an interrupted tail with a quick fade instead of a click. */
    private suspend fun fadeOutAndRelease(tail: CrossfadeTailPlayer, from: Float) {
        runCatching {
            val steps = (ABORT_FADE / FAST_POLL).toInt().coerceAtLeast(1)
            for (step in 1..steps) {
                tail.setGain(from * (1f - step.toFloat() / steps))
                delay(FAST_POLL)
            }
        }
        tail.release()
    }

    private companion object {
        val RUNNING_STATES = setOf(PlayerState.PLAYING, PlayerState.BUFFERING, PlayerState.READY)
        val IDLE_POLL = 500.milliseconds
        val FAST_POLL = 25.milliseconds
        val STOP_GRACE = 750.milliseconds
        val ABORT_FADE = 300.milliseconds
        val SEEK_TOLERANCE = 1.seconds
        val TAIL_START_TIMEOUT = 8.seconds
        val MAIN_START_GRACE = 5.seconds
        val TAIL_SEEK_AFTER = 750.milliseconds
        val MIN_FADE_OUT = 1.seconds

        /** How often the outgoing track's shown position moves on; like the players' own updates. */
        val DISPLAY_STEP = 250.milliseconds
        val FADE_TIMEOUT_SLACK = 30.seconds
        val NEXT_TRACK_TIMEOUT = 10.seconds
    }
}

/** The track a crossfade is fading out, as player screens show it: see [CrossfadeService.outgoing]. */
data class CrossfadeOutgoing(val item: MediaItem, val position: Duration, val duration: Duration)
