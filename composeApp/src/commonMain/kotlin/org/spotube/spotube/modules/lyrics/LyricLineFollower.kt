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

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.spotube.plugin_interfaces.plugin_apis.lyrics.LyricsLine
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.modules.plugin.PluginManager

/**
 * Follows the playing track's synced lyrics and exposes the line being sung as [line]. Car screens (CarPlay,
 * Android Auto) can only show the text the media session publishes, so each platform copies this line
 * into the metadata slot its car screen displays. It runs only between [start] and [stop], so nothing
 * is fetched while no car is connected. Tracks without synced lyrics (or without a lyrics plugin) keep
 * [line] null.
 */
class LyricLineFollower : KoinComponent {
    private val pluginManager: PluginManager by inject()
    private val player: AudioPlayerInterface by inject()
    private val queue: AudioPlayerQueue by inject()

    private val _window = MutableStateFlow<List<LyricRow>>(emptyList())

    /** The previous, current and next lines (see [windowAt]); empty without synced lyrics. */
    val window: StateFlow<List<LyricRow>> = _window.asStateFlow()

    private val _lines = MutableStateFlow<List<LyricsLine>>(emptyList())

    /** All the synced lines of the playing track (empty without them), for a view that scrolls through them. */
    val lines: StateFlow<List<LyricsLine>> = _lines.asStateFlow()

    private val _index = MutableStateFlow(-1)

    /** The index in [lines] of the line being sung, -1 before the first one or without lyrics. */
    val index: StateFlow<Int> = _index.asStateFlow()

    private val _line = MutableStateFlow<String?>(null)

    /** Just the line being sung, which is what a one-line slot (the media session's artist/album) shows. */
    val line: StateFlow<String?> = _line.asStateFlow()

    private var scope: CoroutineScope? = null

    private companion object {
        const val GAP_GRACE_MS = 2_500L
    }

    fun start() {
        if (scope != null) return
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope = newScope
        newScope.launch {
            queue.currentQueueEntryFlow
                .map { (it as? QueueEntry.StreamingTrack)?.track }
                // The entry can read as "not a streaming track" for a moment (pause, a stream URL refresh): clearing the
                // lines then would refetch them and make the widget redraw its lyrics. A real change outlasts the wait.
                .transformLatest { track ->
                    if (track == null) delay(GAP_GRACE_MS)
                    emit(track)
                }
                .distinctUntilChanged { old, new -> old?.id == new?.id }
                .collectLatest { track ->
                    publish(emptyList())
                    if (track == null) return@collectLatest
                    val lines = runCatching {
                        pluginManager.selectedLyricsPlugin.value?.use {
                            lyricsAPI.getLyrics(track)?.syncedLyrics
                        }
                    }.getOrNull().orEmpty()
                    if (lines.isEmpty()) return@collectLatest
                    player.positionFlow
                        .map { position -> lines.indexOfLast { it.time <= position.inWholeMilliseconds } }
                        .distinctUntilChanged()
                        .collect { i ->
                            _lines.value = lines
                            _index.value = i
                            publish(lines.windowAt(if (i >= 0) lines[i].time else -1L))
                        }
                }
        }
    }

    fun stop() {
        scope?.cancel()
        scope = null
        publish(emptyList())
    }

    private fun publish(rows: List<LyricRow>) {
        _window.value = rows
        if (rows.isEmpty()) {
            _lines.value = emptyList()
            _index.value = -1
        }
        _line.value = rows.firstOrNull { it.current }?.text?.takeIf { it != LYRIC_GAP_TEXT }
    }
}
