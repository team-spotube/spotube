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
import org.spotube.plugin_interfaces.plugin_apis.lyrics.LyricsAttribution
import org.spotube.plugin_interfaces.plugin_apis.lyrics.LyricsLine
import org.spotube.plugin_interfaces.plugin_apis.lyrics.hasWordTiming
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.modules.lyrics.animated.AnimatedLine
import org.spotube.spotube.modules.lyrics.animated.buildAnimatedLines
import org.spotube.spotube.modules.lyrics.animated.animatedActiveIndices
import org.spotube.spotube.modules.lyrics.animated.animatedFocusIndex
import org.spotube.spotube.modules.plugin.PluginManager
import org.spotube.spotube.modules.settings.LYRICS_OFFSET_RANGE
import org.spotube.spotube.modules.settings.LYRICS_SIZE_RANGE
import org.spotube.spotube.modules.settings.LyricsSettings
import org.spotube.spotube.modules.settings.UserSettingsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

@Serializable
enum class LyricType {
    STATIC,
    SYNCED
}

/**
 * Where playback was at [mark]; the word-synced view extrapolates from it every frame, since the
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
        if (!playing) positionMs
        else positionMs + (mark.elapsedNow().inWholeMilliseconds * speed).toLong()
}

data class LyricsUiState(
    /** [LyricType.SYNCED] or [LyricType.STATIC]. */
    val mode: LyricType = LyricType.SYNCED,
    /** Synced lyrics show in the animated word-synced view. */
    val animated: Boolean = true,
    val syncedLyrics: List<LyricsLine>? = null,
    val plainLyrics: String? = null,
    val isLoading: Boolean = false,
    val error: String? = null,
    val currentIndex: Int = -1,
    val trackTitle: String = "",
    val trackArtists: String = "",
    val coverUrl: String = "",
    /** Render model of the word-synced view. */
    val animatedLines: List<AnimatedLine> = emptyList(),
    /** Line of [animatedLines] the word-synced view follows. */
    val focusIndex: Int = -1,
    /** Lines of [animatedLines] being sung right now (overlapping lines are all live). */
    val activeIndices: Set<Int> = emptySet(),
    val hasWordTiming: Boolean = false,
    val songwriters: List<String> = emptyList(),
    val attribution: LyricsAttribution? = null,
    val settings: LyricsSettings = LyricsSettings(),
)

private data class LoadedLyrics(
    val synced: List<LyricsLine>? = null,
    val plain: String? = null,
    val animatedLines: List<AnimatedLine> = emptyList(),
    val hasWordTiming: Boolean = false,
    val songwriters: List<String> = emptyList(),
    val attribution: LyricsAttribution? = null,
    val isLoading: Boolean = false,
    val error: String? = null,
)

private data class TrackHeader(val title: String = "", val artists: String = "", val coverUrl: String = "")

class LyricsViewModel(
    private val pluginManager: PluginManager,
    private val audioPlayer: AudioPlayerInterface,
    private val audioPlayerQueue: AudioPlayerQueue,
    private val settingsStore: UserSettingsStore) : ViewModel() {

    private val loaded = MutableStateFlow(LoadedLyrics())

    /** The lyrics page's Animated switch for this session; null follows the setting. */
    private val animatedOverride = MutableStateFlow<Boolean?>(null)
    private val header = MutableStateFlow(TrackHeader())

    private val lyricsSettings = settingsStore.userSettings
        .map { it.lyrics }
        .distinctUntilChanged()

    /** Lyrics time from the player's last report, offset by the user's setting. */
    private val lyricsPosition = combine(audioPlayer.positionFlow, lyricsSettings) { position, settings ->
        position.inWholeMilliseconds - settings.offsetMs
    }

    /** Clock anchor for frame-accurate highlighting; changes on each position report. */
    val clock: StateFlow<LyricsClockAnchor> = combine(
        lyricsPosition,
        audioPlayer.playerStateFlow,
        audioPlayer.playbackSpeedFlow
    ) { position, state, speed ->
        LyricsClockAnchor(
            positionMs = position,
            mark = TimeSource.Monotonic.markNow(),
            playing = state == PlayerState.PLAYING,
            speed = speed.takeIf { it > 0f } ?: 1f
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), LyricsClockAnchor())

    // Only re-emits when the active line changes, not on every position tick.
    private val currentIndexFlow = combine(
        loaded.map { it.synced }.distinctUntilChanged(),
        lyricsPosition
    ) { lyrics, position -> activeLineIndex(lyrics, position) }
        .distinctUntilChanged()

    private data class AnimatedCursor(val focus: Int = -1, val active: Set<Int> = emptySet())

    private val animatedCursor = combine(
        loaded.map { it.animatedLines }.distinctUntilChanged(),
        lyricsPosition
    ) { lines, position -> AnimatedCursor(animatedFocusIndex(lines, position), animatedActiveIndices(lines, position)) }
        .distinctUntilChanged()

    val uiState: StateFlow<LyricsUiState> = combine(
        combine(loaded, header, lyricsSettings) { l, h, s -> Triple(l, h, s) },
        currentIndexFlow,
        animatedCursor,
        animatedOverride
    ) { (lyrics, head, settings), index, cursor, override ->
        LyricsUiState(
            mode = if (settings.view == LyricType.STATIC) LyricType.STATIC else LyricType.SYNCED,
            animated = override ?: settings.animated,
            syncedLyrics = lyrics.synced,
            plainLyrics = lyrics.plain,
            isLoading = lyrics.isLoading,
            error = lyrics.error,
            currentIndex = index,
            trackTitle = head.title,
            trackArtists = head.artists,
            coverUrl = head.coverUrl,
            animatedLines = lyrics.animatedLines,
            focusIndex = cursor.focus,
            activeIndices = cursor.active,
            hasWordTiming = lyrics.hasWordTiming,
            songwriters = lyrics.songwriters,
            attribution = lyrics.attribution,
            settings = settings
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), LyricsUiState())

    private var currentTrackId: String? = null

    fun setMode(mode: LyricType) = updateLyricsSettings {
        copy(view = if (mode == LyricType.STATIC) LyricType.STATIC else LyricType.SYNCED)
    }

    /** Switches the animated view on or off for this session, without changing the setting. */
    fun toggleAnimated() {
        val current = animatedOverride.value ?: settingsStore.userSettings.value.lyrics.animated
        animatedOverride.value = !current
        if (uiState.value.mode == LyricType.STATIC) setMode(LyricType.SYNCED)
    }

    /** Applies a change to the lyrics preferences (the toggles of the options sheet). */
    fun updateLyricsOptions(transform: LyricsSettings.() -> LyricsSettings) = updateLyricsSettings(transform)

    fun setSizePercent(percent: Int) = updateLyricsSettings {
        copy(sizePercent = percent.coerceIn(LYRICS_SIZE_RANGE))
    }

    fun setBlurInactiveLines(enabled: Boolean) = updateLyricsSettings { copy(blurInactiveLines = enabled) }

    fun setShowRomanization(enabled: Boolean) = updateLyricsSettings { copy(showRomanization = enabled) }

    fun setOffsetMs(offset: Int) = updateLyricsSettings {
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
            val track = when (entry) {
                is QueueEntry.StreamingTrack -> entry.track
                is QueueEntry.LocalTrack -> return@launch
            }

            if (!forceReload && currentTrackId == track.id && loaded.value.synced != null) {
                return@launch
            }

            currentTrackId = track.id
            loaded.update { it.copy(isLoading = true, error = null) }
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
                loaded.value = LoadedLyrics(
                    synced = synced,
                    plain = lyrics?.plainLyrics,
                    animatedLines = buildAnimatedLines(synced.orEmpty(), track.durationMs),
                    hasWordTiming = lyrics?.hasWordTiming == true,
                    songwriters = lyrics?.songwriters.orEmpty(),
                    attribution = lyrics?.attribution,
                )
            } catch (e: Exception) {
                loaded.update { it.copy(isLoading = false, error = e.message) }
            }
        }
    }

    init {
        viewModelScope.launch {
            audioPlayerQueue.currentQueueEntryFlow.collect { entry ->
                val trackId = when (entry) {
                    is QueueEntry.StreamingTrack -> entry.track.id
                    else -> null
                }
                if (entry is QueueEntry.StreamingTrack) {
                    val track = entry.track
                    header.value = TrackHeader(
                        title = track.title,
                        artists = track.artists.joinToString(", ") { artist -> artist.name },
                        coverUrl = (track.album?.thumbnails ?: track.thumbnails)
                            ?.firstOrNull()?.url.orEmpty()
                    )
                }
                if (trackId != null && trackId != currentTrackId) {
                    loadLyrics()
                }
            }
        }
        // Switching the lyrics source reloads the current track's lyrics.
        viewModelScope.launch {
            var first = true
            pluginManager.selectedLyricsPlugin.collect {
                if (first) first = false else if (currentTrackId != null) loadLyrics(forceReload = true)
            }
        }
    }

    fun seekToLine(line: LyricsLine) = seekToMs(line.time)

    /** Seeks to lyrics time [timeMs] (the user's offset is added back). */
    fun seekToMs(timeMs: Long) {
        viewModelScope.launch {
            val offset = settingsStore.userSettings.value.lyrics.offsetMs
            audioPlayer.seekTo((timeMs + offset).coerceAtLeast(0).milliseconds)
        }
    }

    private fun activeLineIndex(lyrics: List<LyricsLine>?, positionMillis: Long): Int {
        if (lyrics.isNullOrEmpty()) return -1
        val index = lyrics.indexOfLast { it.time <= positionMillis }
        return index.coerceAtLeast(0)
    }
}
