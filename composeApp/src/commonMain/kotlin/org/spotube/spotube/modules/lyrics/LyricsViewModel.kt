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
import org.spotube.plugin_interfaces.plugin_apis.lyrics.hasWordTiming
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.modules.plugin.PluginAbility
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
    val coverUrl: String = "",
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
    /** Whether to suggest the Spicy Lyrics plugin in the options. */
    val spicyPlugin: SpicyPluginState = SpicyPluginState.ACTIVE,
    val pluginInstalling: Boolean = false,
    val pluginInstallFailed: Boolean = false,
    /** The prompt of an install started from the lyrics options, for the user to confirm. */
    val pendingPlugin: PluginManager.PendingPlugin? = null,
    val isConfirmingInstall: Boolean = false,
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
    val coverUrl: String = "",
)

class LyricsViewModel(
    private val pluginManager: PluginManager,
    private val audioPlayer: AudioPlayerInterface,
    private val audioPlayerQueue: AudioPlayerQueue,
    private val settingsStore: UserSettingsStore,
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

    private data class PluginInstall(
        val requested: Boolean = false,
        val downloading: Boolean = false,
        val confirming: Boolean = false,
        val failed: Boolean = false,
    )

    private val pluginInstall = MutableStateFlow(PluginInstall())

    private data class PluginUi(
        val spicy: SpicyPluginState,
        val install: PluginInstall,
        val pending: PluginManager.PendingPlugin?,
    )

    private val pluginUi =
        combine(pluginManager.state, pluginManager.pendingPlugin, pluginInstall) { state, pending, install ->
            PluginUi(spicyPluginState(state), install, pending.takeIf { install.requested })
        }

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
                coverUrl = head.coverUrl,
                focusIndex = cursor.focus,
                activeIndices = cursor.active,
                hasWordTiming = lyrics.hasWordTiming,
                songwriters = lyrics.songwriters,
                attribution = lyrics.attribution,
                canvasUrl = lyrics.canvasUrl,
                nowPlayingCanvasUrl = lyrics.canvasUrl.takeIf { showsCanvas },
                settings = settings,
            )
        }.combine(pluginUi) { ui, plugin ->
            ui.copy(
                spicyPlugin = plugin.spicy,
                pluginInstalling = plugin.install.downloading,
                pluginInstallFailed = plugin.install.failed,
                pendingPlugin = plugin.pending,
                isConfirmingInstall = plugin.install.confirming,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), LyricsUiState())

    private var currentTrackId: String? = null

    /** Downloads the Spicy Lyrics plugin; the user then confirms it in the usual install prompt. */
    fun installSpicyPlugin() {
        if (pluginInstall.value.downloading) return
        pluginInstall.value = PluginInstall(requested = true, downloading = true)
        viewModelScope.launch {
            try {
                pluginManager.addPluginFromURL(SPICY_PLUGIN_URL)
                pluginInstall.update { it.copy(downloading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                co.touchlab.kermit.Logger
                    .withTag("Lyrics")
                    .e(e) { "Could not download the Spicy Lyrics plugin" }
                pluginInstall.value = PluginInstall(failed = true)
            }
        }
    }

    /** Installs the prompted plugin and, since the user asked for it here, uses it for lyrics. */
    fun confirmPluginInstall() {
        if (pluginInstall.value.confirming) return
        val task = pluginManager.confirmInstall() ?: return
        pluginInstall.update { it.copy(confirming = true) }
        viewModelScope.launch {
            task.join()
            pluginInstall.value = PluginInstall()
            activateSpicyPlugin()
        }
    }

    fun dismissPluginInstall() {
        pluginManager.dismissInstall()
        pluginInstall.value = PluginInstall()
    }

    /** Makes the installed Spicy Lyrics plugin the lyrics source. */
    fun activateSpicyPlugin() {
        val plugin = installedSpicyPlugin(pluginManager.state.value) ?: return
        pluginManager.setSelectedPlugin(PluginAbility.LYRICS, plugin)
    }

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
                        showNoLyricsForLocalTrack(entry)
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
                    loaded.value = LoadedLyrics()
                    return@launch
                }
                val lyrics = plugin.use { lyricsAPI.getLyrics(track) }
                // A newer track started while this one loaded: drop the stale answer.
                if (currentTrackId != track.id) return@launch
                val synced = lyrics?.syncedLyrics?.sortedBy { it.time }
                val lines =
                    buildLyricsLines(
                        synced = synced,
                        plain = lyrics?.plainLyrics,
                        trackDurationMs = track.durationMs,
                    )
                loaded.value =
                    LoadedLyrics(
                        trackId = track.id,
                        hasLyrics = lines.isNotEmpty(),
                        lines = lines,
                        isSynced = lines.any { it is LyricsViewLine.Timed },
                        hasWordTiming = lyrics?.hasWordTiming == true,
                        songwriters = lyrics?.songwriters.orEmpty(),
                        attribution = lyrics?.attribution,
                        canvasUrl = safeCanvasUrl(lyrics?.canvasUrl),
                    )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                co.touchlab.kermit.Logger
                    .withTag("Lyrics")
                    .e(e) { "Lyrics lookup failed for ${track.id} (durationMs=${track.durationMs})" }
                if (currentTrackId == track.id) loaded.value = LoadedLyrics(trackId = track.id, error = e.message)
            }
        }
    }

    private fun showNoLyricsForLocalTrack(entry: QueueEntry.LocalTrack) {
        currentTrackId = "local:${entry.url}"
        header.value =
            TrackHeader(
                title = entry.name,
                artists = entry.artists.joinToString(", "),
            )
        loaded.value = LoadedLyrics()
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
                        showNoLyricsForLocalTrack(entry)
                    }

                    is QueueEntry.StreamingTrack -> {
                        val track = entry.track
                        header.value =
                            TrackHeader(
                                title = track.title,
                                artists = track.artists.joinToString(", ") { artist -> artist.name },
                                coverUrl =
                                    (track.album?.thumbnails ?: track.thumbnails)
                                        ?.firstOrNull()
                                        ?.url
                                        .orEmpty(),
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
