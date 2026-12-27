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

package org.spotube.spotube.modules.search

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.i18n.getString
import org.spotube.spotube.core.jam.JamRole
import org.spotube.spotube.core.jam.JamRoomService
import org.spotube.spotube.core.playback.TrackActionHandler
import org.spotube.spotube.core.remote.RemotePlaybackController
import org.spotube.spotube.core.ui.component.TrackOptionsAction
import org.spotube.spotube.core.ui.component.TrackOptionsContext
import org.spotube.spotube.modules.downloads.DownloadManager
import org.spotube.spotube.modules.saved_tracks.SavedTracksRepository
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.search_results_title

enum class BulkTrackAction { Download, AddToQueue, PlayNext, AddToPlaylist, AddToJam }

/** What track rows need to know about the player, the user's library and the Jam. */
data class TrackListContext(
    val options: TrackOptionsContext = TrackOptionsContext(),
    val isPlaying: Boolean = false,
    val jamRole: JamRole? = null,
)

/** What can be done with the songs Search finds. */
interface SearchTrackActions {
    val context: Flow<TrackListContext>

    fun play(track: MetadataTrack)

    fun handle(
        track: MetadataTrack,
        action: TrackOptionsAction,
    )

    fun handleAll(
        tracks: List<MetadataTrack>,
        action: BulkTrackAction,
    )

    /** Looks up which of [ids] the user has liked, for [context]. */
    fun findSaved(ids: List<String>)
}

class DefaultSearchTrackActions(
    private val actions: TrackActionHandler,
    private val remote: RemotePlaybackController,
    private val downloads: DownloadManager,
    private val savedTracks: SavedTracksRepository,
    player: AudioPlayerInterface,
    jam: JamRoomService,
) : SearchTrackActions {
    private val logger = Logger.withTag("SearchTrackActions")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override val context: Flow<TrackListContext> =
        combine(
            actions.optionsContext,
            player.playerStateFlow.map { it == PlayerState.PLAYING }.distinctUntilChanged(),
            jam.role,
            ::TrackListContext,
        )

    override fun play(track: MetadataTrack) = actions.play(track)

    override fun handle(
        track: MetadataTrack,
        action: TrackOptionsAction,
    ) = actions.handle(track, action)

    override fun handleAll(
        tracks: List<MetadataTrack>,
        action: BulkTrackAction,
    ) {
        when (action) {
            BulkTrackAction.Download -> {
                tracks.forEach(downloads::enqueue)
            }

            BulkTrackAction.AddToPlaylist -> {
                actions.requestAddToPlaylist(tracks)
            }

            BulkTrackAction.AddToJam -> {
                remote.addTracksToJam(tracks)
            }

            BulkTrackAction.AddToQueue -> {
                scope.launch { remote.requestTracksAddToQueue(tracks, getString(Res.string.search_results_title)) }
            }

            BulkTrackAction.PlayNext -> {
                scope.launch { remote.requestTracksPlayNext(tracks, getString(Res.string.search_results_title)) }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    override fun findSaved(ids: List<String>) {
        if (ids.isEmpty()) return
        scope.launch {
            try {
                savedTracks.isSavedTracks(ids)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.w(e) { "Failed to look up liked songs" }
            }
        }
    }
}
