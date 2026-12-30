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

package org.spotube.spotube.modules.offlinebackup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.server.CacheEntry
import org.spotube.spotube.core.server.CacheManager

data class OfflineBackupItemUiState(
    val trackId: String,
    val title: String,
    val artists: String,
    val album: String?,
    val artworkUrl: String?,
    val sizeMB: String,
    val entry: CacheEntry,
    val filePath: String,
)

data class OfflineBackupUiState(
    val items: List<OfflineBackupItemUiState> = emptyList(),
    val totalCount: Int = 0,
    val totalSizeMB: String = "0.0",
    val searchQuery: String = "",
)

class OfflineBackupViewModel(
    private val cacheManager: CacheManager,
    private val audioPlayerQueue: AudioPlayerQueue,
) : ViewModel() {
    private val searchQuery = MutableStateFlow("")

    val uiState: StateFlow<OfflineBackupUiState> =
        combine(
            cacheManager.entriesFlow,
            searchQuery,
        ) { entries, query ->
            val validEntries =
                entries
                    .filter { cacheManager.fileExists(it) }
                    .sortedByDescending { it.createdAtMs }

            val mapped =
                validEntries.map { entry ->
                    val track = entry.track
                    val baseName = entry.filename.substringBeforeLast('.')
                    val title = track?.title ?: baseName.substringAfter(" - ", baseName)
                    val artists =
                        track?.artists?.joinToString(", ") { it.name }
                            ?: baseName.substringBefore(" - ", "").ifBlank { "Unknown Artist" }
                    val artworkUrl =
                        track?.thumbnails?.maxByOrNull { it.width * it.height }?.url
                            ?: track
                                ?.album
                                ?.thumbnails
                                ?.maxByOrNull { it.width * it.height }
                                ?.url
                    val sizeMb = formatMB(entry.sizeBytes)
                    OfflineBackupItemUiState(
                        trackId = entry.trackId,
                        title = title,
                        artists = artists,
                        album = track?.album?.title,
                        artworkUrl = artworkUrl,
                        sizeMB = sizeMb,
                        entry = entry,
                        filePath = cacheManager.resolveFilePath(entry).toString(),
                    )
                }

            val filtered =
                if (query.isBlank()) {
                    mapped
                } else {
                    val q = query.trim().lowercase()
                    mapped.filter {
                        it.title.lowercase().contains(q) ||
                            it.artists.lowercase().contains(q) ||
                            (it.album?.lowercase()?.contains(q) == true)
                    }
                }

            val totalBytes = validEntries.sumOf { it.sizeBytes }
            OfflineBackupUiState(
                items = filtered,
                totalCount = validEntries.size,
                totalSizeMB = formatMB(totalBytes),
                searchQuery = query,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), OfflineBackupUiState())

    fun onSearchQueryChange(query: String) {
        searchQuery.value = query
    }

    fun playAll(shuffle: Boolean = false) {
        val currentItems = uiState.value.items
        if (currentItems.isEmpty()) return
        val list = if (shuffle) currentItems.shuffled() else currentItems
        viewModelScope.launch(Dispatchers.IO) {
            audioPlayerQueue.load(
                entries = list.map { it.toLocalQueueEntry() },
                autoPlay = true,
                startPosition = 0,
            )
        }
    }

    fun playFromItem(item: OfflineBackupItemUiState) {
        val currentItems = uiState.value.items
        if (currentItems.isEmpty()) return
        val startIndex = currentItems.indexOfFirst { it.trackId == item.trackId }.coerceAtLeast(0)
        viewModelScope.launch(Dispatchers.IO) {
            audioPlayerQueue.load(
                entries = currentItems.map { it.toLocalQueueEntry() },
                autoPlay = true,
                startPosition = startIndex,
            )
        }
    }

    fun remove(trackId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            cacheManager.invalidateCacheEntry(trackId)
        }
    }

    fun clearAll() {
        viewModelScope.launch(Dispatchers.IO) {
            cacheManager.clearAllCache()
        }
    }

    private fun OfflineBackupItemUiState.toLocalQueueEntry(): QueueEntry.LocalTrack {
        val track = entry.track
        val artistList =
            track?.artists?.map { it.name }
                ?: artists.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        return QueueEntry.LocalTrack(
            name = title,
            artists = artistList,
            duration = track?.durationMs ?: 0L,
            album = album,
            coverBytes = null,
            url = filePath,
        )
    }
}

private fun formatMB(bytes: Long): String {
    val tenths = (bytes * 10L) / (1024L * 1024L)
    return "${tenths / 10}.${tenths % 10}"
}
