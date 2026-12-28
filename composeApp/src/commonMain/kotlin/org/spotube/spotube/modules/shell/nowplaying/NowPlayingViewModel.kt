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

package org.spotube.spotube.modules.shell.nowplaying

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.QueueCollectionEntry
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.audioplayer.crossfade.NowPlayingDisplay
import org.spotube.spotube.core.i18n.getString
import org.spotube.spotube.core.messages.AppMessage
import org.spotube.spotube.core.messages.AppMessenger
import org.spotube.spotube.core.playback.PlayerController
import org.spotube.spotube.core.playback.PlayerControls
import org.spotube.spotube.core.playback.PlayerEvent
import org.spotube.spotube.modules.downloads.DownloadItem
import org.spotube.spotube.modules.downloads.DownloadManager
import org.spotube.spotube.modules.downloads.DownloadStatus
import org.spotube.spotube.modules.library.local.LocalPlaylistRepository
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.downloads_status_failed_error
import spotube.composeapp.generated.resources.player_download_completed
import spotube.composeapp.generated.resources.player_download_retrying
import spotube.composeapp.generated.resources.player_download_started

/** Where the queue came from, as far as it is known without asking a plugin. */
sealed interface PlayingFrom {
    data class Album(
        val title: String,
    ) : PlayingFrom

    /** [name] is null for online playlists: the queue only remembers their id. */
    data class Playlist(
        val name: String?,
    ) : PlayingFrom

    data object LikedTracks : PlayingFrom
}

data class NowPlayingUiState(
    val controls: PlayerControls = PlayerControls(),
    val playingFrom: PlayingFrom? = null,
    /** The latest download of the shown track. */
    val download: DownloadItem? = null,
)

/**
 * The source of [entry] when [collection] is what was last played. A track queued by hand from elsewhere isn't
 * from the album, which can be told; for playlists the queue is taken at its word.
 */
internal fun playingFrom(
    collection: QueueCollectionEntry?,
    entry: QueueEntry?,
    localPlaylistNames: Map<String, String>,
): PlayingFrom? {
    if (entry == null) return null
    return when (collection) {
        null -> {
            null
        }

        is QueueCollectionEntry.SavedTracks -> {
            PlayingFrom.LikedTracks
        }

        is QueueCollectionEntry.Playlist -> {
            PlayingFrom.Playlist(localPlaylistNames[collection.id])
        }

        is QueueCollectionEntry.Album -> {
            when (entry) {
                is QueueEntry.StreamingTrack -> {
                    entry.track.album
                        ?.takeIf { it.id == collection.id }
                        ?.title
                }

                is QueueEntry.LocalTrack -> {
                    entry.album?.trim()?.takeIf { it.lowercase() == collection.id }
                }
            }?.takeIf { it.isNotBlank() }?.let { PlayingFrom.Album(it) }
        }

        QueueCollectionEntry.Jam -> {
            null
        }
    }
}

private fun latestDownload(
    controls: PlayerControls,
    downloads: List<DownloadItem>,
): DownloadItem? = controls.track?.let { track -> downloads.lastOrNull { it.track?.id == track.id } }

/** What the Now Playing views show besides the player itself, and the download action of their menu. */
class NowPlayingViewModel(
    nowPlaying: NowPlayingDisplay,
    queue: AudioPlayerQueue,
    localPlaylists: LocalPlaylistRepository,
    private val controller: PlayerController,
    private val downloads: DownloadManager,
    private val messenger: AppMessenger,
) : ViewModel() {
    val uiState: StateFlow<NowPlayingUiState> =
        combine(
            controller.controls,
            nowPlaying.entry,
            queue.currentCollectionEntryFlow,
            localPlaylists.playlistsFlow.map { playlists -> playlists.associate { it.id to it.name } }.distinctUntilChanged(),
            downloads.downloadsFlow,
        ) { controls, entry, collection, names, items ->
            NowPlayingUiState(
                controls = controls,
                playingFrom = playingFrom(collection, entry, names),
                download = latestDownload(controls, items),
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), NowPlayingUiState(controls = controller.controls.value))

    init {
        viewModelScope.launch { announceDownloads() }
    }

    fun onEvent(event: PlayerEvent) = controller.onEvent(event)

    /** Downloads the shown track, or tries again; nothing while it is on its way or already here. */
    fun download() {
        val track = controller.controls.value.track ?: return
        val item = latestDownload(controller.controls.value, downloads.downloadsFlow.value)
        when (item?.status) {
            null -> {
                downloads.enqueue(track)
                viewModelScope.launch { messenger.show(getString(Res.string.player_download_started, track.title)) }
            }

            is DownloadStatus.Failed, DownloadStatus.Cancelled -> {
                downloads.retry(item.id)
                viewModelScope.launch { messenger.show(getString(Res.string.player_download_retrying)) }
            }

            DownloadStatus.Completed, DownloadStatus.Downloading, DownloadStatus.Queued -> {
                Unit
            }
        }
    }

    /** Says how the shown track's download ended, if it ended while shown. */
    private suspend fun announceDownloads() {
        var last: DownloadItem? = null
        // Not from uiState: collecting that here would keep all of it running while nothing shows it.
        combine(controller.controls, downloads.downloadsFlow, ::latestDownload).distinctUntilChanged { a, b -> a?.id == b?.id && a?.status == b?.status }.collect { item ->
            val before = last
            last = item
            // A finished download whose file was deleted since must not keep saying "Downloaded".
            if (item?.status == DownloadStatus.Completed) downloads.verifyCompleted(item.id)
            if (item == null || before?.id != item.id) return@collect
            when (val status = item.status) {
                DownloadStatus.Completed -> {
                    messenger.show(getString(Res.string.player_download_completed, item.title))
                }

                is DownloadStatus.Failed -> {
                    messenger.show(AppMessage(getString(Res.string.downloads_status_failed_error, item.errorMessage ?: status.error), isError = true))
                }

                else -> {
                    Unit
                }
            }
        }
    }
}
