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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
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

    private val _line = MutableStateFlow<String?>(null)

    /** Just the line being sung, which is what a one-line slot (the media session's artist/album) shows. */
    val line: StateFlow<String?> = _line.asStateFlow()

    private var scope: CoroutineScope? = null

    fun start() {
        if (scope != null) return
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope = newScope
        newScope.launch {
            queue.currentQueueEntryFlow
                .map { (it as? QueueEntry.StreamingTrack)?.track }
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
                        .map { lines.windowAt(it.inWholeMilliseconds) }
                        .distinctUntilChanged()
                        .collect { publish(it) }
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
        _line.value = rows.firstOrNull { it.current }?.text?.takeIf { it != LYRIC_GAP_TEXT }
    }
}
