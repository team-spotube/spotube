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


import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.ContentSlots
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape

import org.spotube.spotube.core.ui.theming.AppTheme
import com.composeunstyled.Text
import com.composeunstyled.currentWindowWidthBreakpoint
import org.spotube.millennium.adaptive.WindowBreakpoints
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseItem
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.QueueCollectionEntry
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.core.remote.CollectionPlaybackKey
import org.spotube.spotube.core.remote.PlaybackDestinationAction
import org.spotube.spotube.core.remote.RemoteCollectionType
import org.spotube.spotube.core.remote.RemotePlaybackController
import org.spotube.spotube.core.ui.coverflow.Coverflow
import org.spotube.spotube.core.ui.coverflow.CoverflowParams
import org.spotube.spotube.core.ui.coverflow.rememberCoverflowState
import org.spotube.spotube.core.ui.image.artworkModel
import org.spotube.spotube.core.ui.image.asArtworkModel
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxPause
import org.spotube.spotube.resources.iconsax.IconsaxPlay
import org.spotube.spotube.resources.iconsax.IconsaxPlayCircle
import org.spotube.spotube.resources.iconsax.Play
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.jetbrains.compose.resources.stringResource
import spotube.composeapp.generated.resources.*

@Composable
fun FeaturedCarousel(
    items: List<MetadataBrowseItem>,
    modifier: Modifier = Modifier) {
    val filteredItems = remember(items) {
        items.filter { it is MetadataBrowseItem.Album || it is MetadataBrowseItem.Playlist || it is MetadataBrowseItem.Track }
    }

    if (filteredItems.isEmpty()) return

    FeaturedCarouselContent(
        items = filteredItems)
}

@Composable
private fun FeaturedCarouselContent(
    items: List<MetadataBrowseItem>,
    modifier: Modifier = Modifier) {
    val centerIndex = items.size / 2
    var selectedIndex by remember { mutableIntStateOf(centerIndex) }
    val state = rememberCoverflowState(centerIndex) { index -> selectedIndex = index }
    val isSmallScreen = currentWindowWidthBreakpoint() isBelow WindowBreakpoints.Medium
    val look = AppComponents.slot(ContentSlots.FeaturedCarousel)[AppState.Default]

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(
                if (isSmallScreen) look.compactHeight else look.height
            ),
        contentAlignment = Alignment.Center) {
        Coverflow(
            state = state,
            params = CoverflowParams(
                size = 1f,
                offset = look.itemOffset,
                angle = look.itemAngle,
                shift = look.itemShift,
                zoom = look.itemZoom,
                mirror = false),
            modifier = modifier) {
            items(
                items = items,
                key = { index: Int -> items[index].hashCode() }) { item: MetadataBrowseItem ->
                FeaturedCarouselCard(
                    item = item,
                    isCentered = selectedIndex == items.indexOf(item),
                    onScrollToCenter = {
                        state.scrollToItem(items.indexOf(item))
                    })
            }
        }
    }
}

@Composable
private fun FeaturedCarouselCard(
    item: MetadataBrowseItem,
    isCentered: Boolean,
    modifier: Modifier = Modifier,
    onScrollToCenter: () -> Unit = { }) {
    val navigationCommands = koinInject<NavigationCommands>()
    val audioPlayerQueue = koinInject<AudioPlayerQueue>()

    val hazeState = rememberHazeState()
    val look = AppComponents.slot(ContentSlots.FeaturedCarousel)[AppState.Default]

    val thumbnail = when (item) {
        is MetadataBrowseItem.Album -> item.data.thumbnails.asArtworkModel()
        is MetadataBrowseItem.Playlist -> item.data.thumbnails.asArtworkModel()
        is MetadataBrowseItem.Track -> item.data.artworkModel()
        else -> null
    }

    val title = when (item) {
        is MetadataBrowseItem.Album -> item.data.title
        is MetadataBrowseItem.Playlist -> item.data.title
        is MetadataBrowseItem.Track -> item.data.title
        else -> ""
    }

    val subtitle = when (item) {
        is MetadataBrowseItem.Album -> item.data.artists.joinToString { it.name }
        is MetadataBrowseItem.Playlist -> item.data.owner?.displayName ?: item.data.owner?.username
        ?: stringResource(Res.string.media_playlist)

        is MetadataBrowseItem.Track -> item.data.artists.joinToString { it.name }
        else -> ""
    }

    val badgeLabel = when (item) {
        is MetadataBrowseItem.Album -> stringResource(Res.string.media_album)
        is MetadataBrowseItem.Playlist -> stringResource(Res.string.media_playlist)
        is MetadataBrowseItem.Track -> stringResource(Res.string.media_track)
        else -> null
    }

    val dimAlpha by animateFloatAsState(
        targetValue = if (isCentered) 0f else look.dimAlpha,
        label = "dim_alpha"
    )

    Box(
        modifier = modifier
            .clip(look.cardShape)
            .clickable() {
                if (!isCentered) {
                    onScrollToCenter()
                    return@clickable
                }
                when (item) {
                    is MetadataBrowseItem.Album -> navigationCommands.navigateTo(Routes.Album(item.data.id))
                    is MetadataBrowseItem.Playlist -> navigationCommands.navigateTo(
                        Routes.Playlist(
                            item.data.id
                        )
                    )

                    is MetadataBrowseItem.Track -> {}
                    else -> {}
                }
            }
            .aspectRatio(1f)
            .hazeSource(hazeState)) {
        AsyncImage(
            model = thumbnail,
            contentDescription = title,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = dimAlpha)))

        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.BottomCenter) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(look.scrimHeight)
                    .background(
                        brush = Brush.verticalGradient(
                            0f to Color.Transparent,
                            0.45f to look.scrimColor.copy(alpha = look.scrimColor.alpha * 0.5f),
                            1f to look.scrimColor
                        )))
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .border(1.dp, Color.White.copy(alpha = if (isCentered) 0.18f else 0.08f), look.cardShape)
        )
    }

    if (badgeLabel != null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(look.contentPadding),
            contentAlignment = Alignment.TopStart
        ) {
            androidx.compose.animation.AnimatedVisibility(
                visible = isCentered,
                enter = fadeIn(tween(look.fadeMillis)),
                exit = fadeOut(tween(look.fadeMillis))
            ) {
                Text(
                    text = badgeLabel,
                    style = AppTheme.typography.labelSmall.copy(
                        color = Color.White.copy(alpha = 0.92f),
                        fontWeight = FontWeight.SemiBold
                    ),
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.48f))
                        .border(1.dp, Color.White.copy(alpha = 0.2f), CircleShape)
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize(),
        contentAlignment = Alignment.BottomCenter) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .padding(look.contentPadding)) {
            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                Text(
                    text = title,
                    style = look.titleStyle,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
                Spacer(modifier = Modifier.height(look.textSpacing))
                Text(
                    text = subtitle,
                    style = look.subtitleStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }

            Box(Modifier.size(look.buttonSize)) {
                // After the fade, remove the effect so Haze can release the off-center artwork capture.
                androidx.compose.animation.AnimatedVisibility(
                    visible = isCentered,
                    enter = fadeIn(tween(look.fadeMillis)),
                    exit = fadeOut(tween(look.fadeMillis))
                ) {
                    val buttonBlurStyle = remember(look.buttonBlur, look.buttonGlassTint) {
                        HazeBlurStyle {
                            blurRadius(look.buttonBlur)
                            colorEffects(listOf(HazeColorEffect.tint(look.buttonGlassTint)))
                        }
                    }
                    FeaturedPlayButton(
                        item = item,
                        audioPlayerQueue = audioPlayerQueue,
                        navigationCommands = navigationCommands,
                        enabled = isCentered,
                        modifier = Modifier
                            .clip(CircleShape)
                            .border(1.dp, Color.White.copy(alpha = 0.26f), CircleShape)
                            .hazeBlur(
                                input = HazeInput.Sources(hazeState),
                                style = buttonBlurStyle
                            )
                    )
                }
            }

        }
    }
}

@Composable
private fun FeaturedPlayButton(
    item: MetadataBrowseItem,
    audioPlayerQueue: AudioPlayerQueue,
    navigationCommands: NavigationCommands,
    remotePlaybackController: RemotePlaybackController = koinInject(),
    enabled: Boolean,
    modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    val currentCollectionEntry by audioPlayerQueue.currentCollectionEntryFlow.collectAsStateWithLifecycle()
    val busyCollections by remotePlaybackController.busyCollections.collectAsStateWithLifecycle()
    val look = AppComponents.slot(ContentSlots.FeaturedCarousel)[AppState.Default]

    when (item) {
        is MetadataBrowseItem.Album -> {
            val isPlaying = currentCollectionEntry is QueueCollectionEntry.Album &&
                    (currentCollectionEntry as QueueCollectionEntry.Album).id == item.data.id

            Box(
                modifier = modifier.size(look.buttonSize),
                contentAlignment = Alignment.BottomEnd
            ) {
                MillenniumIconButton(
                    style = MillenniumIconButtonStyle.Quiet,
                    onClick = {
                        if (isPlaying) {
                            navigationCommands.navigateTo(Routes.Album(item.data.id))
                        } else {
                            remotePlaybackController.requestCollectionPlay(
                                RemoteCollectionType.Album,
                                item.data.id,
                                item.data.title
                            )
                        }
                    },
                    enabled = enabled,
                    loading = CollectionPlaybackKey(
                        RemoteCollectionType.Album, item.data.id, PlaybackDestinationAction.Play
                    ) in busyCollections,
                    foreground = look.buttonTint
                ) {
                    AppIcon(
                        imageVector = if (isPlaying) Iconsax.IconsaxPause else Iconsax.IconsaxPlay,
                        contentDescription = null,
                        tint = look.buttonTint
                    )
                }
            }
        }

        is MetadataBrowseItem.Playlist -> {
            val isPlaying = currentCollectionEntry is QueueCollectionEntry.Playlist &&
                    (currentCollectionEntry as QueueCollectionEntry.Playlist).id == item.data.id

            Box(
                modifier = modifier.size(look.buttonSize),
                contentAlignment = Alignment.BottomEnd
            ) {
                MillenniumIconButton(
                    style = MillenniumIconButtonStyle.Quiet,
                    onClick = {
                        if (isPlaying) {
                            navigationCommands.navigateTo(Routes.Playlist(item.data.id))
                        } else {
                            remotePlaybackController.requestCollectionPlay(
                                RemoteCollectionType.Playlist,
                                item.data.id,
                                item.data.title
                            )
                        }
                    },
                    enabled = enabled,
                    loading = CollectionPlaybackKey(
                        RemoteCollectionType.Playlist, item.data.id, PlaybackDestinationAction.Play
                    ) in busyCollections,
                    foreground = look.buttonTint
                ) {
                    AppIcon(
                        imageVector = if (isPlaying) Iconsax.IconsaxPause else Iconsax.IconsaxPlay,
                        contentDescription = null,
                        tint = look.buttonTint
                    )
                }
            }
        }

        is MetadataBrowseItem.Track -> {
            val queueEntry = QueueEntry.StreamingTrack(track = item.data, url = "")
            val currentTrack by audioPlayerQueue.currentQueueEntryFlow.collectAsStateWithLifecycle()
            val isPlaying =
                currentTrack is QueueEntry.StreamingTrack && (currentTrack as QueueEntry.StreamingTrack).track.id ==
                        item.data.id

            Box(
                modifier = modifier.size(look.buttonSize),
                contentAlignment = Alignment.BottomEnd
            ) {
                MillenniumIconButton(
                    style = MillenniumIconButtonStyle.Quiet,
                    onClick = {
                        scope.launch {
                            audioPlayerQueue.load(
                                entries = listOf(queueEntry),
                                autoPlay = true,
                                startPosition = 0,
                                collectionEntry = null)
                        }
                    },
                    enabled = enabled
                ) {
                    AppIcon(
                        imageVector = if (isPlaying) Iconsax.IconsaxPause else Iconsax.IconsaxPlay,
                        contentDescription = null,
                        tint = look.buttonTint
                    )
                }
            }
        }

        else -> {}
    }
}
