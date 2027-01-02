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

package org.spotube.spotube.core.playback

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.audioplayer.crossfade.NowPlayingDisplay
import org.spotube.spotube.core.jam.JamRole
import org.spotube.spotube.core.jam.JamRoomService
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.core.ui.component.TrackOptionsAction
import kotlin.time.Duration

/** Everything a player screen can ask for. All of them (bar, mini player, Now Playing, mini window) send these. */
sealed interface PlayerEvent {
    data object TogglePlay : PlayerEvent

    data object Next : PlayerEvent

    data object Previous : PlayerEvent

    data object ToggleShuffle : PlayerEvent

    data object CycleLoop : PlayerEvent

    data object ToggleMute : PlayerEvent

    /** [fraction] of the track, 0..1. */
    data class Seek(
        val fraction: Float,
    ) : PlayerEvent

    data class SetVolume(
        val volume: Float,
    ) : PlayerEvent

    data object OpenAlbum : PlayerEvent

    data class OpenArtist(
        val id: String,
    ) : PlayerEvent

    /** A track-menu action on the track being shown; ignored for on-device tracks. */
    data class Track(
        val action: TrackOptionsAction,
    ) : PlayerEvent
}

/** What the player screens may offer right now. */
data class PlayerControls(
    val hasTrack: Boolean = false,
    /** The shown track, when it is an online one: on-device files can't be liked, downloaded or shared. */
    val track: MetadataTrack? = null,
    /** False for a jam guest: skipping, seeking, shuffle and repeat are the host's. */
    val canControlQueue: Boolean = true,
    val canOpenAlbum: Boolean = false,
)

/** The single place player controls act through (Koin single). */
class PlayerController(
    private val player: AudioPlayerInterface,
    private val nowPlaying: NowPlayingDisplay,
    private val jam: JamRoomService,
    private val navigation: NavigationCommands,
    private val trackActions: TrackActionHandler,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private var lastAudibleVolume = DEFAULT_VOLUME

    val controls: StateFlow<PlayerControls> =
        combine(nowPlaying.entry, jam.role) { entry, role ->
            PlayerControls(
                hasTrack = entry != null,
                track = (entry as? QueueEntry.StreamingTrack)?.track,
                canControlQueue = role != JamRole.Guest,
                canOpenAlbum = entry?.albumRoute() != null,
            )
        }.stateIn(scope, SharingStarted.Eagerly, PlayerControls())

    fun onEvent(event: PlayerEvent) {
        when (event) {
            PlayerEvent.TogglePlay -> {
                scope.launch {
                    when (player.playerStateFlow.value) {
                        PlayerState.PLAYING, PlayerState.BUFFERING -> player.pause()
                        else -> player.play()
                    }
                }
            }

            PlayerEvent.Next -> {
                nowPlaying.onSkip(back = false)
                queueControl { player.skipToNext() }
            }

            PlayerEvent.Previous -> {
                nowPlaying.onSkip(back = true)
                queueControl { player.skipToPrevious() }
            }

            PlayerEvent.ToggleShuffle -> {
                queueControl { player.shuffle(!player.shuffleModeFlow.value) }
            }

            PlayerEvent.CycleLoop -> {
                queueControl { player.loop(player.loopStateFlow.value.next()) }
            }

            is PlayerEvent.Seek -> {
                val duration = nowPlaying.duration.value
                if (duration > Duration.ZERO) {
                    queueControl { player.seekTo(duration * event.fraction.coerceIn(0f, 1f).toDouble()) }
                }
            }

            is PlayerEvent.SetVolume -> {
                setVolume(event.volume)
            }

            PlayerEvent.ToggleMute -> {
                val volume = player.volumeFlow.value
                if (volume > 0f) {
                    lastAudibleVolume = volume
                    setVolume(0f)
                } else {
                    setVolume(lastAudibleVolume)
                }
            }

            PlayerEvent.OpenAlbum -> {
                nowPlaying.entry.value
                    ?.albumRoute()
                    ?.let(navigation::navigateTo)
            }

            is PlayerEvent.OpenArtist -> {
                navigation.navigateTo(Routes.Artist(event.id))
            }

            is PlayerEvent.Track -> {
                controls.value.track?.let { trackActions.handle(it, event.action) }
            }
        }
    }

    private fun setVolume(volume: Float) {
        scope.launch { player.setVolume(volume.coerceIn(0f, 1f)) }
    }

    private fun queueControl(block: suspend () -> Unit) {
        if (jam.role.value != JamRole.Guest) scope.launch { block() }
    }

    private companion object {
        const val DEFAULT_VOLUME = 0.6f
    }
}

/** The page of the entry's album; on-device albums are addressed by their normalized name. */
internal fun QueueEntry.albumRoute(): Routes? =
    when (this) {
        is QueueEntry.StreamingTrack -> {
            track.album
                ?.id
                ?.takeIf { it.isNotBlank() }
                ?.let { Routes.Album(it) }
        }

        is QueueEntry.LocalTrack -> {
            album
                ?.trim()
                ?.lowercase()
                ?.takeIf { it.isNotEmpty() }
                ?.let { Routes.LocalAlbum(it) }
        }
    }
