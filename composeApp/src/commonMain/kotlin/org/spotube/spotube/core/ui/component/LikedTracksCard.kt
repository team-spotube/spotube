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

package org.spotube.spotube.core.ui.component

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.spotube.spotube.core.audioplayer.QueueCollectionEntry
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.core.playback.CollectionPlayback
import org.spotube.spotube.core.playback.CollectionPlaybackState
import org.spotube.spotube.core.remote.RemoteCollectionType
import org.spotube.spotube.core.remote.RemotePlaybackController
import org.spotube.spotube.core.ui.component.cards.PlayableCard
import org.spotube.spotube.modules.saved_tracks.SAVED_TRACKS_COLLECTION_ID
import spotube.composeapp.generated.resources.*

@Composable
fun LikedTracksCard(
    modifier: Modifier = Modifier,
    collectionPlayback: CollectionPlayback = koinInject(),
    remotePlaybackController: RemotePlaybackController = koinInject(),
    navigationCommands: NavigationCommands = koinInject(),
    listMode: Boolean = false,
) {
    val collection = QueueCollectionEntry.SavedTracks
    val state = rememberCollectionPlaybackState(collection, collectionPlayback)
    val title = stringResource(Res.string.media_liked_tracks)

    PlayableCard(
        title = title,
        subtitle = stringResource(Res.string.media_saved_songs),
        isPlaying = state == CollectionPlaybackState.Playing,
        isCurrent = state.isCurrent,
        onClick = { navigationCommands.navigateTo(Routes.SavedTracks) },
        onPlay = { collectionPlayback.toggle(collection, title) },
        onAddToQueue = {
            remotePlaybackController.requestCollectionAddToQueue(
                RemoteCollectionType.SavedTracks,
                SAVED_TRACKS_COLLECTION_ID,
                title,
            )
        },
        modifier = modifier,
        sharedElementKey = "saved_tracks_art",
        listMode = listMode,
        playLoading = state == CollectionPlaybackState.Loading,
        artwork = {
            Image(
                painterResource(Res.drawable.liked_tracks),
                title,
                Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        },
    )
}
