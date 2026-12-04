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
     * [end], the next track fades in over its first [fadeIn]) and only takes `setMainFadeGain(1f)`
     * and `release()` afterwards.
     *
     * Returns null to let the service drive it with live gains (the default), true once the main
     * player is silent and the tail can be heard (the service then moves to the next track), false
     * if it couldn't (the main player plays on as before).
     */
    suspend fun handOver(tail: CrossfadeTailPlayer, at: Duration, end: Duration, fadeIn: Duration): Boolean? = null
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

/**
 * The index the player moves to when [current] ends by itself, or null when playback stops there
 * (or repeats the same track, which isn't crossfaded).
 */
fun naturalNextIndex(playlist: List<MediaItem>, current: MediaItem?, loop: LoopState): Int? {
    if (current == null || loop == LoopState.ONE) return null
    val index = playlist.indexOfFirst { it.url == current.url }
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
 * How long the tail and the main player overlap on the same audio when the tail takes over: the
 * main player ducks under the tail, hiding the small timing difference between them.
 */
val CROSSFADE_HAND_OVER: Duration = 150.milliseconds
