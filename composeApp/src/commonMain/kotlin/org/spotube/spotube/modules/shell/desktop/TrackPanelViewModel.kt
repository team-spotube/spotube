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

package org.spotube.spotube.modules.shell.desktop

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import org.spotube.plugin_interfaces.plugin_apis.audio.AudioStream
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.audioplayer.crossfade.NowPlayingDisplay
import org.spotube.spotube.core.playback.PlayerController
import org.spotube.spotube.core.playback.PlayerEvent
import org.spotube.spotube.core.playback.albumRoute
import org.spotube.spotube.core.server.StreamingUrlRepository
import org.spotube.spotube.core.server.TrackSourceRepository
import org.spotube.spotube.modules.plugin.AudioPluginSource
import org.spotube.spotube.modules.shell.PlayerArtist
import org.spotube.spotube.modules.shell.formatPlayerTime
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds

/** What the audio of an online track is played from. */
data class TrackPanelSource(
    val title: String,
    val artist: String?,
    val quality: StreamQuality?,
)

sealed interface StreamQuality {
    data class Lossy(
        val codec: String,
        val kbps: Int,
    ) : StreamQuality

    data class Lossless(
        val codec: String,
        val kiloHertz: String,
    ) : StreamQuality
}

enum class TrackPanelDetail { Released, TrackNumber, Length, Genres }

internal data class TrackPanelUiState(
    val hasTrack: Boolean = false,
    val title: String = "",
    val artists: List<PlayerArtist> = emptyList(),
    val album: String? = null,
    val canOpenAlbum: Boolean = false,
    val artwork: Any? = null,
    val isLocal: Boolean = false,
    /** Null for on-device tracks, and until a source was matched. */
    val source: TrackPanelSource? = null,
    val details: List<Pair<TrackPanelDetail, String>> = emptyList(),
)

@OptIn(ExperimentalCoroutinesApi::class)
internal class TrackPanelViewModel(
    nowPlaying: NowPlayingDisplay,
    player: AudioPlayerInterface,
    shell: DesktopShellState,
    private val controller: PlayerController,
    private val sources: TrackSourceRepository,
    private val streams: StreamingUrlRepository,
    private val plugins: AudioPluginSource,
) : ViewModel() {
    val uiState: StateFlow<TrackPanelUiState> =
        combine(
            nowPlaying.entry,
            // A source is matched, and its stream chosen, by the time the track is heard or another one was picked.
            player.playerStateFlow.map { it == PlayerState.PLAYING }.distinctUntilChanged(),
            shell.uiState.map { it.layout.panelTab }.distinctUntilChanged(),
        ) { entry, _, _ -> entry }
            .flatMapLatest { entry -> stateOf(entry) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TrackPanelUiState())

    private fun stateOf(entry: QueueEntry?): Flow<TrackPanelUiState> =
        flow {
            val state = entry?.toPanelState() ?: TrackPanelUiState()
            val track = (entry as? QueueEntry.StreamingTrack)?.track
            if (track == null) {
                emit(state)
                return@flow
            }
            val known = uiState.value.takeIf { it.title == state.title && it.artists == state.artists }?.source
            emit(state.copy(source = known))
            emit(state.copy(source = findSource(track)))
        }

    private suspend fun findSource(track: MetadataTrack): TrackPanelSource? =
        runCatching {
            val pluginId = plugins.selectedAudioPlugin.value?.pluginId ?: return null
            val source = sources.getTrackSource(track, pluginId) ?: return null
            val stream = streams.getCachedStreamUrlEntry(track.id)?.takeIf { it.source?.id == source.id }?.selectedStream
            TrackPanelSource(source.title, source.artist, stream?.quality())
        }.getOrNull()

    fun openAlbum() = controller.onEvent(PlayerEvent.OpenAlbum)

    fun openArtist(id: String) = controller.onEvent(PlayerEvent.OpenArtist(id))
}

private fun QueueEntry.toPanelState(): TrackPanelUiState =
    when (this) {
        is QueueEntry.StreamingTrack -> {
            TrackPanelUiState(
                hasTrack = true,
                title = track.title,
                artists = track.artists.map { PlayerArtist(it.id.takeIf(String::isNotBlank), it.name) },
                album = track.album?.title?.takeIf { it.isNotBlank() },
                canOpenAlbum = albumRoute() != null,
                artwork = artworkModel,
                details =
                    listOf(
                        TrackPanelDetail.Released to track.album?.releaseDate,
                        TrackPanelDetail.TrackNumber to track.trackNumber?.takeIf { it > 0 }?.toString(),
                        TrackPanelDetail.Length to track.durationMs.lengthLabel(),
                        TrackPanelDetail.Genres to
                            track.album
                                ?.genres
                                ?.take(3)
                                ?.joinToString(", "),
                    ).withValues(),
            )
        }

        is QueueEntry.LocalTrack -> {
            TrackPanelUiState(
                hasTrack = true,
                title = name,
                artists = artists.map { PlayerArtist(id = null, name = it) },
                album = album?.takeIf { it.isNotBlank() },
                canOpenAlbum = albumRoute() != null,
                artwork = artworkModel,
                isLocal = true,
                details = listOf(TrackPanelDetail.Length to duration.lengthLabel()).withValues(),
            )
        }
    }

private fun List<Pair<TrackPanelDetail, String?>>.withValues(): List<Pair<TrackPanelDetail, String>> = mapNotNull { (detail, value) -> value?.takeIf { it.isNotBlank() }?.let { detail to it } }

private fun Long.lengthLabel(): String? = takeIf { it > 0 }?.let { formatPlayerTime(it.milliseconds) }

private fun AudioStream.quality(): StreamQuality =
    when (this) {
        is AudioStream.Lossy -> {
            StreamQuality.Lossy(codec.uppercase(), if (bitrate >= 1_000) bitrate / 1_000 else bitrate)
        }

        is AudioStream.Lossless -> {
            val tenths = (sampleRate / 100f).roundToInt()
            StreamQuality.Lossless(codec.uppercase(), if (tenths % 10 == 0) "${tenths / 10}" else "${tenths / 10}.${tenths % 10}")
        }
    }
