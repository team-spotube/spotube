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

import org.spotube.spotube.core.audioplayer.LoopState
import org.spotube.spotube.core.audioplayer.analysis.AudioAnalysis
import org.spotube.spotube.core.audioplayer.MediaItem
import kotlin.math.PI
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.sin
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Crossfade lengths offered in Settings, in seconds; 0 is off. */
val CROSSFADE_SECONDS_OPTIONS: List<Int> = listOf(0, 2, 4, 6, 8, 10, 12)

/** Longest crossfade accepted from stored settings. */
const val CROSSFADE_MAX_SECONDS = 12

/**
 * Hooks a player gives [CrossfadeService]. The main player keeps owning the queue, the media session
 * and every state flow; a crossfade only borrows a short-lived [CrossfadeTailPlayer] that finishes
 * the outgoing track while the main player has already moved on to the next one.
 */
interface CrossfadeSupport {
    /** The main player's position right now, as precisely as the platform knows it. */
    suspend fun mainPosition(): Duration

    /**
     * Scales the main player's output by [gain] (0..1) on top of the user's volume. Never shows up in
     * `volumeFlow`; 1 restores normal playback.
     */
    suspend fun setMainFadeGain(gain: Float)

    /** A new, silent player carrying the current equalizer and speed. The caller releases it. */
    suspend fun newTailPlayer(): CrossfadeTailPlayer

    /** How long before the hand-over point the service calls [handOver]: time to get the tail going. */
    val handOverLead: Duration get() = Duration.ZERO

    /**
     * Runs the hand-over to the parked [tail] (at [at] of a track ending at [end]) for players whose
     * gain can't follow live calls, i.e. Android: it's applied to decoded audio that is queued ahead
     * of what's heard, and the output volume isn't honoured on every device. Such a player lines the
     * tail up with the main player itself, schedules both by position (the tail then fades out to
     * [end] from [fadeOutFrom], the next track fades in over [fadeIn] from its [fadeInFrom]) and
     * only takes `setMainFadeGain(1f)` and `release()` afterwards.
     *
     * Returns null to let the service drive it with live gains (the default), true once the main
     * player is silent and the tail can be heard (the service then moves to the next track), false
     * if it couldn't (the main player plays on as before).
     */
    suspend fun handOver(
        tail: CrossfadeTailPlayer,
        at: Duration,
        end: Duration,
        fadeIn: Duration,
        fadeOutFrom: Duration = at,
        fadeInFrom: Duration = Duration.ZERO): Boolean? = null
}

/** A throwaway player that plays the end of a track while the main player fades the next one in. */
interface CrossfadeTailPlayer {
    /** Opens [item] at [start] and plays it at gain 0 (or, if it can, stays ready there, silent). */
    suspend fun start(item: MediaItem, start: Duration)
    suspend fun pause()
    suspend fun resume()

    /** Only used when the player didn't honour the start offset of [start]. */
    suspend fun seekTo(position: Duration)
    suspend fun position(): Duration
    suspend fun isPlaying(): Boolean

    /** True once the media ended or failed: there is nothing more to hear from it. */
    suspend fun isFinished(): Boolean

    /** 0..1, multiplied by the user's volume. */
    suspend fun setGain(gain: Float)
    fun release()
}

/** Normalizes a stored crossfade length: 0 (off) up to [CROSSFADE_MAX_SECONDS]. */
fun crossfadeDuration(seconds: Int): Duration = seconds.coerceIn(0, CROSSFADE_MAX_SECONDS).seconds

/** Equal-power fade-in: the incoming track's gain [progress] (0..1) of the way through the fade. */
fun crossfadeInGain(progress: Float): Float = sin(progress.coerceIn(0f, 1f) * PI.toFloat() / 2f)

/** Equal-power fade-out, the counterpart of [crossfadeInGain]: together they keep loudness steady. */
fun crossfadeOutGain(progress: Float): Float = cos(progress.coerceIn(0f, 1f) * PI.toFloat() / 2f)

/**
 * libVLC volume that plays at the linear amplitude [gain]. libVLC's volume is perceptual, not
 * linear: its software volume and its PulseAudio output both amplify by volume³. Fading the volume
 * itself with the equal-power curves left a loudness hole mid-fade (0.71 became 0.35) and kept the
 * incoming track near silent until the end, so libVLC players send the cube root of the gain.
 */
fun libVlcVolumeForGain(gain: Float): Float = cbrt(gain.coerceIn(0f, 1f))

/** Most a track's loudness gain may raise the volume: +12 dB, which libVLC's 200 % volume can still do. */
const val MAX_TRACK_GAIN = 4f

/**
 * libVLC volume (1 = 100 %) for the crossfade's [fadeGain] times a track's loudness [trackGain]
 * (`TrackGainSource`), which may go above 1. Same cube-root mapping as [libVlcVolumeForGain].
 */
fun libVlcVolumeFor(fadeGain: Float, trackGain: Float): Float =
    cbrt(fadeGain.coerceIn(0f, 1f) * trackGain.coerceIn(0f, MAX_TRACK_GAIN))

/**
 * The index the player moves to when [current] ends by itself, or null when playback stops there
 * (or repeats the same track, which isn't crossfaded).
 */
fun naturalNextIndex(playlist: List<MediaItem>, current: MediaItem?, loop: LoopState): Int? {
    if (current == null || loop == LoopState.ONE) return null
    // Which occurrence of [current] is playing decides what follows: a queue may hold the same
    // track twice (add to queue again, a playlist with a repeat), and the url is the same for
    // every occurrence. The players emit the current item as the very instance from their
    // playlist, so identity picks the playing one; the url match is only a fallback.
    val index = playlist.indexOfFirst { it === current }
        .takeIf { it >= 0 }
        ?: playlist.indexOfFirst { it.url == current.url }
    if (index < 0) return null
    return when {
        index < playlist.lastIndex -> index + 1
        loop == LoopState.ALL && playlist.size > 1 -> 0
        else -> null
    }
}

/**
 * Whether a track of [duration] is long enough to crossfade into the next one over [fade]: it needs
 * the fade itself plus the time to get the tail player ready, so short clips just play out.
 */
fun canCrossfade(duration: Duration, fade: Duration): Boolean =
    fade > Duration.ZERO && duration >= fade * 2 + CROSSFADE_PREPARE_LEAD

/** How long before the fade starts the tail player is opened. */
val CROSSFADE_PREPARE_LEAD: Duration = 6.seconds

/**
 * The widest lead any platform's [CrossfadeSupport.handOverLead] uses: the main player's crossfade
 * of a track can be in motion this long before the crossing, because the hand-over parks the tail
 * ahead of it. Anything that asks "is a crossfade of this track still coming?" (the loudness ramp
 * guard) must cover this much of the track's end.
 */
val CROSSFADE_HAND_OVER_LEAD: Duration = 5.seconds

/**
 * How long the tail and the main player overlap on the same audio when the tail takes over: the
 * main player ducks under the tail, hiding the small timing difference between them.
 */
val CROSSFADE_HAND_OVER: Duration = 150.milliseconds

/** What smart transitions know about the tracks around a transition (`TrackAnalysisService`). */
interface TransitionHints {
    /** The measured audio of the track at [url], if it was analysed. */
    fun analysis(url: String): AudioAnalysis?

    /** Whether the tracks at [a] and [b] are from the same album (they then play back to back). */
    fun sameAlbum(a: String, b: String): Boolean
}

/**
 * How one crossfade runs, in the outgoing track's time unless said otherwise.
 *
 * The tail takes over at [handOverAt] (the next track starts playing there), the outgoing track
 * fades out from [fadeOutFrom] to [end], and the next track fades in over [fadeIn] from its
 * [fadeInFrom] (after its leading silence).
 */
data class TransitionPlan(
    val handOverAt: Duration,
    val fadeOutFrom: Duration,
    val end: Duration,
    val fadeIn: Duration,
    val fadeInFrom: Duration)

/** Longest trailing silence skipped; more is likely meant (an interlude, a hidden track). */
val MAX_SKIPPED_TRAILING_SILENCE: Duration = 15.seconds

/** Longest leading silence skipped on the next track. */
val MAX_SKIPPED_LEADING_SILENCE: Duration = 5.seconds

/** Longest fade-out of the track's own that a crossfade follows. */
val MAX_FOLLOWED_FADE: Duration = 12.seconds

/**
 * Plans the crossfade from a track of [duration] into the next, with the user's [fade].
 *
 * Without measurements ([current]/[next] null) it is the plain crossfade: the last [fade] of the
 * track. With them (smart transitions): the fade ends where the music does (trailing silence
 * skipped), follows the track's own fade-out when it is longer than [fade], and the next track is
 * started early by its leading silence so its music comes in as the fade-out begins.
 *
 * Returns null when the tracks should play back to back instead ([sameAlbum]: gapless albums).
 */
fun planTransition(
    duration: Duration,
    fade: Duration,
    current: AudioAnalysis?,
    next: AudioAnalysis?,
    sameAlbum: Boolean): TransitionPlan? {
    if (sameAlbum) return null
    val musicEnd = current?.musicEnd
        ?.takeIf { it > Duration.ZERO && it <= duration && duration - it <= MAX_SKIPPED_TRAILING_SILENCE }
        ?: duration
    val ownFade = current?.fadeOutStart?.let { musicEnd - it }?.takeIf { it > fade }?.coerceAtMost(MAX_FOLLOWED_FADE)
    val fadeOut = ownFade ?: fade
    val fadeOutFrom = (musicEnd - fadeOut).coerceAtLeast(Duration.ZERO)
    val lead = next?.musicStart?.takeIf { it > Duration.ZERO }?.coerceAtMost(MAX_SKIPPED_LEADING_SILENCE) ?: Duration.ZERO
    return TransitionPlan(
        handOverAt = (fadeOutFrom - lead).coerceAtLeast(Duration.ZERO),
        fadeOutFrom = fadeOutFrom,
        end = musicEnd,
        fadeIn = fade,
        fadeInFrom = lead)
}

/** `m:ss.s`, for logs. */
fun formatPlaybackTime(time: Duration): String {
    val tenths = time.inWholeMilliseconds.coerceAtLeast(0) / 100
    val seconds = tenths / 10
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}.${tenths % 10}"
}

/**
 * One log line saying what a crossfade [plan] does, so a transition can be checked by ear against
 * it. [currentMeasured]/[nextMeasured] say whether smart transitions had measurements to work with.
 */
fun describeTransition(
    plan: TransitionPlan,
    duration: Duration,
    fade: Duration,
    smart: Boolean,
    currentMeasured: Boolean,
    nextMeasured: Boolean): String = buildString {
    val fadeOut = plan.end - plan.fadeOutFrom
    append("fade out ${formatPlaybackTime(plan.fadeOutFrom)}-${formatPlaybackTime(plan.end)} ($fadeOut")
    if (fadeOut > fade) append(", follows the track's own fade-out")
    if (plan.end < duration) append(", skips ${duration - plan.end} of trailing silence")
    append("), next fades in over ${plan.fadeIn}")
    if (plan.fadeInFrom > Duration.ZERO) append(" from ${formatPlaybackTime(plan.fadeInFrom)} (leading silence skipped)")
    append(", hand-over at ${formatPlaybackTime(plan.handOverAt)}")
    append(
        when {
            !smart -> " [plain crossfade: smart transitions off]"
            !currentMeasured && !nextMeasured -> " [plain crossfade: neither track measured yet]"
            else -> " [smart: this track ${if (currentMeasured) "measured" else "not measured"}, next ${if (nextMeasured) "measured" else "not measured"}]"
        })
}

/**
 * Without a crossfade (smart transitions only): where to cut to the next track (the end of the
 * music) and where to start it (after its leading silence). Null when nothing is worth skipping,
 * or the tracks are of one album.
 */
fun planSilenceSkip(
    duration: Duration,
    current: AudioAnalysis?,
    next: AudioAnalysis?,
    sameAlbum: Boolean): Pair<Duration, Duration>? {
    if (sameAlbum || current == null) return null
    val cut = current.musicEnd.takeIf { it > Duration.ZERO && duration - it in MIN_SKIPPED_SILENCE..MAX_SKIPPED_TRAILING_SILENCE }
    val start = next?.musicStart?.takeIf { it >= MIN_SKIPPED_SILENCE }?.coerceAtMost(MAX_SKIPPED_LEADING_SILENCE) ?: Duration.ZERO
    if (cut == null && start == Duration.ZERO) return null
    return (cut ?: duration) to start
}

/** Shorter silence isn't worth a jump or a seek. */
val MIN_SKIPPED_SILENCE: Duration = 500.milliseconds
