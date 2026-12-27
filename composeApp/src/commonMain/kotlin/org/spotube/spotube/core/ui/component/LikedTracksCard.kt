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

import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composeunstyled.LocalTextStyle
import com.composeunstyled.Text
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.spotube.core.audioplayer.QueueCollectionEntry
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.core.playback.CollectionPlayback
import org.spotube.spotube.core.playback.CollectionPlaybackState
import org.spotube.spotube.core.remote.CollectionPlaybackKey
import org.spotube.spotube.core.remote.PlaybackDestinationAction
import org.spotube.spotube.core.remote.RemoteCollectionType
import org.spotube.spotube.core.remote.RemotePlaybackController
import org.spotube.spotube.core.ui.component.cards.MediaCardSurface
import org.spotube.spotube.core.ui.component.cards.PlayableListTile
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppSlots
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.modules.saved_tracks.SAVED_TRACKS_COLLECTION_ID
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxAddSquare
import org.spotube.spotube.resources.iconsax.IconsaxPauseCircle
import org.spotube.spotube.resources.iconsax.Play
import spotube.composeapp.generated.resources.*

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun LikedTracksCard(
    modifier: Modifier = Modifier,
    collectionPlayback: CollectionPlayback = koinInject(),
    remotePlaybackController: RemotePlaybackController = koinInject(),
    navigationCommands: NavigationCommands = koinInject(),
    listMode: Boolean = false,
) {
    val playback by remember { collectionPlayback.state(QueueCollectionEntry.SavedTracks) }
        .collectAsStateWithLifecycle(CollectionPlaybackState.Idle)
    val busyCollections by remotePlaybackController.busyCollections.collectAsStateWithLifecycle()
    val isPlaying = playback == CollectionPlaybackState.Playing
    val title = stringResource(Res.string.media_liked_tracks)
    val playLoading =
        CollectionPlaybackKey(
            RemoteCollectionType.SavedTracks,
            SAVED_TRACKS_COLLECTION_ID,
            PlaybackDestinationAction.Play,
        ) in busyCollections
    val addToQueueLoading =
        CollectionPlaybackKey(
            RemoteCollectionType.SavedTracks,
            SAVED_TRACKS_COLLECTION_ID,
            PlaybackDestinationAction.AddToQueue,
        ) in busyCollections
    val onPlay = {
        collectionPlayback.toggle(QueueCollectionEntry.SavedTracks, title)
    }
    val onAddToQueue = {
        remotePlaybackController.requestCollectionAddToQueue(RemoteCollectionType.SavedTracks, SAVED_TRACKS_COLLECTION_ID, title)
    }
    val subtitle = stringResource(Res.string.media_saved_songs)
    if (listMode) {
        PlayableListTile(
            title = title,
            subtitle = subtitle,
            isPlaying = isPlaying,
            onClick = { navigationCommands.navigateTo(Routes.SavedTracks) },
            onPlay = onPlay,
            onAddToQueue = onAddToQueue,
            modifier = modifier,
            sharedElementKey = "saved_tracks_art",
            playLoading = playLoading,
            addToQueueLoading = addToQueueLoading,
            artwork = {
                Image(
                    painterResource(Res.drawable.liked_tracks),
                    title,
                    Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            },
        )
        return
    }
    val touchInput = LocalInputModeManager.current.inputMode == InputMode.Touch

    val sharedTransitionScope = LocalSharedTransitionScope.current
    val animatedVisibilityScope = LocalAnimatedVisibilityScope.current
    val artworkLook = AppComponents.slot(AppSlots.MediaCardArtwork)[AppState.Default]
    val infoLook = AppComponents.slot(AppSlots.MediaCardInfo)[AppState.Default]

    MediaCardSurface(
        modifier = modifier,
        onClick = { navigationCommands.navigateTo(Routes.SavedTracks) },
    ) { isHovered ->
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(modifier = Modifier.fillMaxWidth()) {
                androidx.compose.foundation.Image(
                    painter = painterResource(Res.drawable.liked_tracks),
                    contentDescription = title,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .clip(artworkLook.shape)
                            .sharedElementOrNone(
                                key = "saved_tracks_art",
                                sharedTransitionScope = sharedTransitionScope,
                                animatedVisibilityScope = animatedVisibilityScope,
                            ),
                    contentScale = ContentScale.Crop,
                )

                Box(
                    modifier = Modifier.fillMaxWidth().aspectRatio(1f).padding(artworkLook.actionPadding),
                    contentAlignment = Alignment.BottomEnd,
                ) {
                    if (isHovered || touchInput || isPlaying || playLoading || addToQueueLoading) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(4.dp),
                        ) {
                            MillenniumIconButton(
                                onClick = onAddToQueue,
                                loading = addToQueueLoading,
                                modifier = Modifier.size(30.dp),
                                style = MillenniumIconButtonStyle.Secondary,
                            ) {
                                AppIcon(
                                    imageVector = Iconsax.IconsaxAddSquare,
                                    contentDescription = stringResource(Res.string.player_add_to_queue_content_description),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            Spacer(modifier = Modifier.height(artworkLook.actionSpacing))
                            MillenniumIconButton(
                                onClick = onPlay,
                                loading = playLoading,
                                modifier = Modifier.size(30.dp),
                                style = MillenniumIconButtonStyle.Primary,
                            ) {
                                AppIcon(
                                    imageVector =
                                        if (isPlaying) {
                                            Iconsax.IconsaxPauseCircle
                                        } else {
                                            Iconsax.Play
                                        },
                                    contentDescription =
                                        stringResource(
                                            if (isPlaying) {
                                                Res.string.player_pause_content_description
                                            } else {
                                                Res.string.player_play_content_description
                                            },
                                        ),
                                    modifier = Modifier.size(16.dp),
                                    tint = LocalTextStyle.current.color,
                                )
                            }
                        }
                    }
                }
            }
            Column(
                modifier = Modifier.fillMaxWidth().padding(infoLook.padding),
            ) {
                Text(
                    text = title,
                    style = infoLook.titleStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(infoLook.spacing))
                Text(
                    text = subtitle,
                    style = infoLook.subtitleStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
