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

package org.spotube.spotube.modules.lyrics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.spotube.plugin_interfaces.plugin_apis.lyrics.LyricsAttribution
import org.spotube.plugin_interfaces.plugin_apis.lyrics.LyricsResponse
import org.spotube.plugin_interfaces.plugin_apis.lyrics.hasWordTiming
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.modules.plugin.PluginManager
import org.spotube.spotube.modules.settings.LYRICS_OFFSET_RANGE
import org.spotube.spotube.modules.settings.LYRICS_SIZE_RANGE
import org.spotube.spotube.modules.settings.LyricsSettings
import org.spotube.spotube.modules.settings.UserSettingsStore
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * Where playback was at [mark]; the lyrics view extrapolates from it every frame, since the
 * players only report the position a few times a second.
 *
 * @property positionMs lyrics time at [mark] (playback position minus the user's offset).
 */
data class LyricsClockAnchor(
    val positionMs: Long = 0L,
    val mark: TimeSource.Monotonic.ValueTimeMark = TimeSource.Monotonic.markNow(),
    val playing: Boolean = false,
    val speed: Float = 1f,
) {
    /** Lyrics time now. */
    fun nowMs(): Long =
        if (!playing) {
            positionMs
        } else {
            positionMs + (mark.elapsedNow().inWholeMilliseconds * speed).toLong()
        }
}

data class LyricsUiState(
    /** Render model of the lyrics view (word-synced, line-synced, and/or plain lines). */
    val lines: List<LyricsViewLine> = emptyList(),
    val isSynced: Boolean = false,
    val isLoading: Boolean = false,
    val error: String? = null,
    /** Whose lyrics (and canvas) these are; during a crossfade that may not be the track the player shows. */
    val trackId: String? = null,
    /** Whether to keep room for lyrics: also while a track's are loading, if the one before it had some. */
    val hasLyrics: Boolean = false,
    val trackTitle: String = "",
    val trackArtists: String = "",
    /** A web address for streamed tracks, the embedded picture's bytes for files on the device. */
    val cover: Any? = null,
    /** Line of [lines] the lyrics view follows (-1 for plain lyrics). */
    val focusIndex: Int = -1,
    /** Lines of [lines] being sung right now (overlapping lines are all live). */
    val activeIndices: Set<Int> = emptySet(),
    val hasWordTiming: Boolean = false,
    val songwriters: List<String> = emptyList(),
    val attribution: LyricsAttribution? = null,
    /** Canvas video of the current track (https only), shown according to [settings]. */
    val canvasUrl: String? = null,
    /** The same video for the players' Now Playing, or null while the user has it switched off there. */
    val nowPlayingCanvasUrl: String? = null,
    val settings: LyricsSettings = LyricsSettings(),
)

private data class LoadedLyrics(
    val trackId: String? = null,
    val hasLyrics: Boolean = false,
    val lines: List<LyricsViewLine> = emptyList(),
    val isSynced: Boolean = false,
    val hasWordTiming: Boolean = false,
    val songwriters: List<String> = emptyList(),
    val attribution: LyricsAttribution? = null,
    val canvasUrl: String? = null,
    val isLoading: Boolean = false,
    val error: String? = null,
)

private data class TrackHeader(
    val title: String = "",
    val artists: String = "",
    val cover: Any? = null,
)

class LyricsViewModel(
    private val pluginManager: PluginManager,
    private val audioPlayer: AudioPlayerInterface,
    private val audioPlayerQueue: AudioPlayerQueue,
    private val settingsStore: UserSettingsStore,
    private val offlineLyrics: OfflineLyricsStore,
) : ViewModel() {
    private val loaded = MutableStateFlow(LoadedLyrics())
    private val header = MutableStateFlow(TrackHeader())

    private val lyricsSettings =
        settingsStore.userSettings
            .map { it.lyrics }
            .distinctUntilChanged()

    private val showsNowPlayingCanvas =
        settingsStore.userSettings
            .map { it.nowPlayingCanvas }
            .distinctUntilChanged()

    /** Lyrics time from the player's last report, offset by the user's setting. */
    private val lyricsPosition =
        combine(audioPlayer.positionFlow, lyricsSettings) { position, settings ->
            position.inWholeMilliseconds - settings.offsetMs
        }

    /** Clock anchor for frame-accurate highlighting; changes on each position report. */
    val clock: StateFlow<LyricsClockAnchor> =
        combine(
            lyricsPosition,
            audioPlayer.playerStateFlow,
            audioPlayer.playbackSpeedFlow,
        ) { position, state, speed ->
            LyricsClockAnchor(
                positionMs = position,
                mark = TimeSource.Monotonic.markNow(),
                playing = state == PlayerState.PLAYING,
                speed = speed.takeIf { it > 0f } ?: 1f,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), LyricsClockAnchor())

    private data class LyricsCursor(
        val focus: Int = -1,
        val active: Set<Int> = emptySet(),
    )

    // Only re-emits when the focused or active lines change, not on every position tick.
    private val cursor =
        combine(
            loaded.map { it.lines }.distinctUntilChanged(),
            lyricsPosition,
        ) { lines, position -> LyricsCursor(lyricsFocusIndex(lines, position), lyricsActiveIndices(lines, position)) }
            .distinctUntilChanged()

    val uiState: StateFlow<LyricsUiState> =
        combine(
            loaded,
            header,
            lyricsSettings,
            cursor,
            showsNowPlayingCanvas,
        ) { lyrics, head, settings, cursor, showsCanvas ->
            LyricsUiState(
                lines = lyrics.lines,
                trackId = lyrics.trackId,
                hasLyrics = lyrics.hasLyrics,
                isSynced = lyrics.isSynced,
                isLoading = lyrics.isLoading,
                error = lyrics.error,
                trackTitle = head.title,
                trackArtists = head.artists,
                cover = head.cover,
                focusIndex = cursor.focus,
                activeIndices = cursor.active,
                hasWordTiming = lyrics.hasWordTiming,
                songwriters = lyrics.songwriters,
                attribution = lyrics.attribution,
                canvasUrl = lyrics.canvasUrl,
                nowPlayingCanvasUrl = lyrics.canvasUrl.takeIf { showsCanvas },
                settings = settings,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), LyricsUiState())

    private var currentTrackId: String? = null

    /** Applies a change to the lyrics preferences (the toggles of the options sheet). */
    fun updateLyricsOptions(transform: LyricsSettings.() -> LyricsSettings) = updateLyricsSettings(transform)

    fun setSizePercent(percent: Int) =
        updateLyricsSettings {
            copy(sizePercent = percent.coerceIn(LYRICS_SIZE_RANGE))
        }

    fun setBlurInactiveLines(enabled: Boolean) = updateLyricsSettings { copy(blurInactiveLines = enabled) }

    fun setShowRomanization(enabled: Boolean) = updateLyricsSettings { copy(showRomanization = enabled) }

    fun setOffsetMs(offset: Int) =
        updateLyricsSettings {
            copy(offsetMs = offset.coerceIn(LYRICS_OFFSET_RANGE))
        }

    private fun updateLyricsSettings(transform: LyricsSettings.() -> LyricsSettings) {
        viewModelScope.launch {
            val current = settingsStore.userSettings.value
            val next = current.lyrics.transform()
            if (next != current.lyrics) settingsStore.updateSettings(current.copy(lyrics = next))
        }
    }

    fun loadLyrics(forceReload: Boolean = false) {
        viewModelScope.launch {
            val entry = audioPlayerQueue.currentQueueEntryFlow.value ?: return@launch
            val track =
                when (entry) {
                    is QueueEntry.StreamingTrack -> {
                        entry.track
                    }

                    is QueueEntry.LocalTrack -> {
                        showLocalTrack(entry)
                        return@launch
                    }
                }

            if (!forceReload && currentTrackId == track.id && loaded.value.lines.isNotEmpty()) {
                return@launch
            }

            currentTrackId = track.id
            // Start from nothing: the previous track's lines must not stay around while this one
            // loads or if loading it fails.
            loaded.update { LoadedLyrics(trackId = track.id, hasLyrics = it.hasLyrics, isLoading = true) }
            try {
                val plugin = pluginManager.selectedLyricsPlugin.value
                if (plugin == null) {
                    val saved = offlineLyrics.findByTrackId(track.id)
                    if (currentTrackId == track.id) {
                        loaded.value = saved?.toLoaded(track.id, track.durationMs) ?: LoadedLyrics()
                    }
                    return@launch
                }
                val lyrics = plugin.use { lyricsAPI.getLyrics(track) }
                // A newer track started while this one loaded: drop the stale answer.
                if (currentTrackId != track.id) return@launch
                loaded.value = lyrics.toLoaded(track.id, track.durationMs)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                co.touchlab.kermit.Logger
                    .withTag("Lyrics")
                    .e(e) { "Lyrics lookup failed for ${track.id} (durationMs=${track.durationMs})" }
                // Offline: a track that was downloaded before still has its lyrics.
                val saved = offlineLyrics.findByTrackId(track.id)
                if (currentTrackId == track.id) {
                    loaded.value =
                        saved?.toLoaded(track.id, track.durationMs)
                            ?: LoadedLyrics(trackId = track.id, error = e.message)
                }
            }
        }
    }

    private fun LyricsResponse?.toLoaded(trackId: String, durationMs: Long): LoadedLyrics {
        val lines =
            buildLyricsLines(
                synced = this?.syncedLyrics?.sortedBy { it.time },
                plain = this?.plainLyrics,
                trackDurationMs = durationMs,
            )
        return LoadedLyrics(
            trackId = trackId,
            hasLyrics = lines.isNotEmpty(),
            lines = lines,
            isSynced = lines.any { it is LyricsViewLine.Timed },
            hasWordTiming = this?.hasWordTiming == true,
            songwriters = this?.songwriters.orEmpty(),
            attribution = this?.attribution,
            canvasUrl = safeCanvasUrl(this?.canvasUrl),
        )
    }

    /** A file on the device has the lyrics saved when it was downloaded, or none. */
    private suspend fun showLocalTrack(entry: QueueEntry.LocalTrack) {
        val id = "local:${entry.url}"
        currentTrackId = id
        header.value =
            TrackHeader(
                title = entry.name,
                artists = entry.artists.joinToString(", "),
                cover = entry.artworkModel,
            )
        loaded.value = LoadedLyrics()
        val saved =
            offlineLyrics.findForLocalFile(entry.url, entry.name, entry.artists, entry.duration) ?: return
        // The canvas is a streamed video, so it is left out of offline lyrics.
        if (currentTrackId == id) loaded.value = saved.copy(canvasUrl = null).toLoaded(id, entry.duration)
    }

    init {
        viewModelScope.launch {
            audioPlayerQueue.currentQueueEntryFlow.collect { entry ->
                when (entry) {
                    null -> {
                        currentTrackId = null
                        header.value = TrackHeader()
                        loaded.value = LoadedLyrics()
                    }

                    is QueueEntry.LocalTrack -> {
                        showLocalTrack(entry)
                    }

                    is QueueEntry.StreamingTrack -> {
                        val track = entry.track
                        header.value =
                            TrackHeader(
                                title = track.title,
                                artists = track.artists.joinToString(", ") { artist -> artist.name },
                                cover =
                                    (track.album?.thumbnails ?: track.thumbnails)
                                        ?.firstOrNull()
                                        ?.url,
                            )
                        if (track.id != currentTrackId) {
                            loadLyrics()
                        }
                    }
                }
            }
        }
        // Switching the lyrics source reloads the current track's lyrics.
        viewModelScope.launch {
            var first = true
            pluginManager.selectedLyricsPlugin.collect {
                if (first) {
                    first = false
                } else if (currentTrackId != null) {
                    loadLyrics(forceReload = true)
                }
            }
        }
    }

    /** Seeks to lyrics time [timeMs] (the user's offset is added back). */
    fun seekToMs(timeMs: Long) {
        viewModelScope.launch {
            val offset = settingsStore.userSettings.value.lyrics.offsetMs
            audioPlayer.seekTo((timeMs + offset).coerceAtLeast(0).milliseconds)
        }
    }
}
