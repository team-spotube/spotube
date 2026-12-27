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

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.i18n.getString
import org.spotube.spotube.core.jam.JamRole
import org.spotube.spotube.core.jam.JamRoomService
import org.spotube.spotube.core.messages.AppMessage
import org.spotube.spotube.core.messages.AppMessenger
import org.spotube.spotube.core.remote.RemotePlaybackController
import org.spotube.spotube.core.share.ShareService
import org.spotube.spotube.core.ui.component.TrackOptionsAction
import org.spotube.spotube.core.ui.component.TrackOptionsContext
import org.spotube.spotube.modules.blacklist.BlacklistRepository
import org.spotube.spotube.modules.downloads.DownloadManager
import org.spotube.spotube.modules.library.LibraryRepository
import org.spotube.spotube.modules.plugin.PluginProvider
import org.spotube.spotube.modules.saved_tracks.SavedTracksRepository
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.common_undo
import spotube.composeapp.generated.resources.queue_cleared
import spotube.composeapp.generated.resources.radio_failed
import spotube.composeapp.generated.resources.radio_queued_next
import spotube.composeapp.generated.resources.radio_started
import spotube.composeapp.generated.resources.radio_starting
import spotube.composeapp.generated.resources.track_add_to_playlist_failed
import spotube.composeapp.generated.resources.track_added_to_playlist

/** Tracks waiting for the user to pick a playlist, and who is asking (only own playlists are offered). */
data class AddToPlaylistRequest(
    val tracks: List<MetadataTrack>,
    val currentUserId: String?,
)

/**
 * Everything a track's menu can do (Koin single). Screens pass the track and the action on; the playlist
 * picker and the messages are drawn once, by the shell.
 */
@Suppress("TooGenericExceptionCaught") // Plugins run in JS and can throw anything; an action must not crash the app.
class TrackActionHandler(
    private val queue: AudioPlayerQueue,
    private val remote: RemotePlaybackController,
    private val savedTracks: SavedTracksRepository,
    private val blacklist: BlacklistRepository,
    private val downloads: DownloadManager,
    private val library: LibraryRepository,
    private val plugins: PluginProvider,
    private val share: ShareService,
    private val jam: JamRoomService,
    private val undo: QueueUndo,
    private val messenger: AppMessenger,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private val logger = Logger.withTag("TrackActionHandler")

    private val _addToPlaylist = MutableStateFlow<AddToPlaylistRequest?>(null)
    val addToPlaylist: StateFlow<AddToPlaylistRequest?> = _addToPlaylist.asStateFlow()

    /** What the menus need to know about any track: queued, playing, liked, blacklisted. */
    val optionsContext: StateFlow<TrackOptionsContext> =
        combine(
            queue.queueFlow,
            queue.currentQueueEntryFlow,
            savedTracks.savedTracksIdsFlow,
            blacklist.blacklistedTracks,
            blacklist.blacklistedArtists,
        ) { entries, current, savedIds, blockedTracks, blockedArtists ->
            TrackOptionsContext(
                currentTrackId = (current as? QueueEntry.StreamingTrack)?.track?.id,
                queueTrackIds = entries.mapNotNullTo(HashSet()) { (it as? QueueEntry.StreamingTrack)?.track?.id },
                savedTrackIds = savedIds,
                blacklistedTrackIds = blockedTracks.mapTo(HashSet()) { it.id },
                blacklistedArtistIds = blockedArtists.mapTo(HashSet()) { it.id },
            )
        }.stateIn(scope, SharingStarted.WhileSubscribed(5_000), TrackOptionsContext())

    /** [onRemoveFromPlaylist] is only passed by the playlist screen, the one place that offers it. */
    fun handle(
        track: MetadataTrack,
        action: TrackOptionsAction,
        onRemoveFromPlaylist: () -> Unit = {},
    ) {
        when (action) {
            TrackOptionsAction.StartRadio -> {
                startRadio(track)
            }

            // The remote controller moves a track that is already queued.
            TrackOptionsAction.PlayNext -> {
                remote.requestTrackPlayNext(track)
            }

            TrackOptionsAction.AddToQueue -> {
                remote.requestTrackAddToQueue(track)
            }

            TrackOptionsAction.AddToJam -> {
                remote.addTrackToJam(track)
            }

            TrackOptionsAction.RemoveFromQueue -> {
                launch("remove from queue") {
                    queue.getQueue().firstOrNull { it.isTrack(track) }?.let { queue.removeFromQueue(it) }
                }
            }

            TrackOptionsAction.ToggleFavorite -> {
                savedTracks.toggleSavedTrack(track.id, isSaved = track.id in savedTracks.savedTracksIdsFlow.value)
            }

            TrackOptionsAction.Download -> {
                downloads.enqueue(track)
            }

            TrackOptionsAction.ToggleBlacklist -> {
                launch("toggle blacklist") { blacklist.toggleTrack(track) }
            }

            TrackOptionsAction.Share -> {
                track.externalUri?.takeIf { it.isNotBlank() }?.let { share.share(it, track.title) }
            }

            TrackOptionsAction.AddToPlaylist -> {
                requestAddToPlaylist(listOf(track))
            }

            TrackOptionsAction.RemoveFromPlaylist -> {
                onRemoveFromPlaylist()
            }
        }
    }

    /**
     * Plays one track without throwing the queue away: it goes right after the current one and playback
     * moves to it. A jam guest suggests it instead, since the queue is the host's.
     */
    fun play(track: MetadataTrack) {
        if (jam.role.value == JamRole.Guest) remote.addTrackToJam(track) else remote.requestTrackPlay(track)
    }

    /** Plays [track] followed by similar ones. Undoable, because it replaces the queue. */
    fun startRadio(track: MetadataTrack) {
        if (jam.role.value == JamRole.Guest) return
        scope.launch {
            messenger.show(getString(Res.string.radio_starting, track.title))
            val similar =
                try {
                    plugins.selectedMetadataPlugin.value
                        ?.use {
                            metadataTrackAPI.recommendationsBasedOnTracks(listOf(track.id), limit = RADIO_SIZE)
                        }.orEmpty()
                        .filter { it.id != track.id }
                        .distinctBy { it.id }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.e(e) { "Failed to fetch radio tracks" }
                    emptyList()
                }
            // Fetched first: a radio that finds nothing must not cost the user their queue.
            if (similar.isEmpty()) {
                messenger.show(AppMessage(getString(Res.string.radio_failed), isError = true))
                return@launch
            }
            if (!remote.isRemoteConnected() && queue.getCurrentQueueEntry()?.isTrack(track) == true) {
                // It is playing already: keep it going and line the similar tracks up behind it.
                remote.requestTracksPlayNext(similar, track.title)
                messenger.show(getString(Res.string.radio_queued_next))
                return@launch
            }
            val before = if (remote.isRemoteConnected()) null else undo.snapshot()
            remote.requestTracksPlay(listOf(track) + similar, track.title)
            if (before != null) showUndo(getString(Res.string.radio_started, track.title), before)
        }
    }

    /** Clears the queue and offers to put it back. */
    fun clearQueue() {
        if (jam.role.value == JamRole.Guest) return
        launch("clear queue") {
            val before = undo.snapshot() ?: return@launch
            queue.clear()
            showUndo(getString(Res.string.queue_cleared), before)
        }
    }

    fun requestAddToPlaylist(tracks: List<MetadataTrack>) {
        if (tracks.isEmpty()) return
        launch("open playlist picker") {
            val userId = runCatching { library.currentUser()?.id }.getOrNull()
            _addToPlaylist.value = AddToPlaylistRequest(tracks, userId)
        }
    }

    fun dismissAddToPlaylist() {
        _addToPlaylist.value = null
    }

    fun addToPlaylist(playlistId: String) {
        val tracks = _addToPlaylist.value?.tracks ?: return
        _addToPlaylist.value = null
        scope.launch {
            try {
                library.addTracksToPlaylist(playlistId, tracks.map { it.id })
                messenger.show(getString(Res.string.track_added_to_playlist))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.e(e) { "Failed to add tracks to playlist" }
                messenger.show(AppMessage(getString(Res.string.track_add_to_playlist_failed), isError = true))
            }
        }
    }

    private suspend fun showUndo(
        text: String,
        before: QueueSnapshot,
    ) {
        messenger.show(
            AppMessage(
                text = text,
                actionLabel = getString(Res.string.common_undo),
                onAction = { launch("restore queue") { undo.restore(before) } },
            ),
        )
    }

    private fun launch(
        what: String,
        block: suspend CoroutineScope.() -> Unit,
    ) = scope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.e(e) { "Failed to $what" }
        }
    }

    private companion object {
        const val RADIO_SIZE = 30
    }
}

internal fun QueueEntry.isTrack(track: MetadataTrack): Boolean {
    val own = (this as? QueueEntry.StreamingTrack)?.track ?: return false
    if (own.id.isNotBlank() && track.id.isNotBlank()) return own.id == track.id
    return own.title == track.title && own.durationMs == track.durationMs && own.album?.id == track.album?.id &&
        own.artists.map { it.id.ifBlank { it.name } } == track.artists.map { it.id.ifBlank { it.name } }
}
