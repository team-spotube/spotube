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

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import com.composeunstyled.Text
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.plugin_interfaces.plugin_apis.metadata.artist.MetadataArtist
import org.spotube.spotube.core.playback.CollectionPlaybackState
import org.spotube.spotube.core.ui.misc.SkeletonTree
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.CollectionsSlots
import org.spotube.spotube.core.ui.theming.engine.ContentSlots
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxMusic
import org.spotube.spotube.resources.iconsax.IconsaxPause
import org.spotube.spotube.resources.iconsax.IconsaxPlay
import spotube.composeapp.generated.resources.*

/** What the header of a collection page shows. */
@Immutable
data class CollectionHeaderState(
    val title: String,
    val description: String = "",
    val typeLabel: String? = null,
    /** Coil model for the artwork and the colour behind the page. */
    val artworkModel: Any? = null,
    val artworkResource: DrawableResource? = null,
    val ownerName: String = "",
    val ownerImageURL: String? = null,
    val artists: List<MetadataArtist.Basic> = emptyList(),
    val year: String? = null,
    val songCount: Int? = null,
    /** Total length; null while not every song has been loaded. */
    val durationMs: Long? = null,
    val playback: CollectionPlaybackState = CollectionPlaybackState.Idle,
    val isShuffleLoading: Boolean = false,
    val isAddToQueueLoading: Boolean = false,
    /** Null hides the heart. */
    val isSaved: Boolean? = null,
    val isSaveLoading: Boolean = false,
    val sharedElementKey: String? = null,
)

/** What the header of a collection page can ask for. */
data class CollectionHeaderActions(
    val onPlay: () -> Unit,
    val onShuffle: () -> Unit,
    val onAddToQueue: () -> Unit,
    val onToggleSaved: () -> Unit = {},
    val onOwnerClick: (() -> Unit)? = null,
    val onArtistClick: (MetadataArtist.Basic) -> Unit = {},
    val onEdit: (() -> Unit)? = null,
    val onAddToJam: (() -> Unit)? = null,
)

/** An album, playlist or liked songs page: the header scrolls with the tracks, a bar with Play replaces it. */
@Composable
fun CollectionView(
    header: CollectionHeaderState,
    actions: CollectionHeaderActions,
    list: TrackListState,
    listActions: TrackListActions,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    trackOptionsState: (org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack) -> TrackOptionsState =
        { TrackOptionsState() },
    albumPage: Boolean = false,
    menuItems: List<AdaptiveMenuItem> = emptyList(),
    footerContent: (@Composable () -> Unit)? = null,
    listState: LazyListState = rememberLazyListState(),
    topBar: CollectionTopBar = DefaultCollectionTopBar,
) {
    CollectionPageScaffold(
        title = header.title,
        artworkModel = header.artworkModel,
        artworkResource = header.artworkResource,
        playback = header.playback,
        onPlay = actions.onPlay,
        showPlay = !list.isJamGuest,
        listState = listState,
        topBar = topBar,
        modifier = modifier,
    ) { onHeaderSize ->
        if (list.error != null && list.tracks.isEmpty() && !list.isLoading) {
            ErrorDisplay(errorMessage = list.error, onRetry = onRetry, modifier = Modifier.fillMaxSize())
        } else {
            val skeleton = list.isLoading && list.tracks.isEmpty()
            TrackList(
                list = list,
                actions = listActions,
                modifier = Modifier.fillMaxSize(),
                layout = TrackListLayout(albumPage = albumPage),
                trackOptionsState = trackOptionsState,
                listState = listState,
                footerContent = footerContent,
                headerContent = {
                    Box(Modifier.fillMaxWidth().onSizeChanged { onHeaderSize(it.height) }) {
                        SkeletonTree(skeleton) {
                            CollectionDetails(
                                title = header.title.ifBlank { stringResource(Res.string.common_loading) },
                                description = header.description,
                                imageURL = "",
                                imageModel = header.artworkModel,
                                imageResource = header.artworkResource,
                                placeholderIcon = Iconsax.IconsaxMusic.takeIf { skeleton },
                                ownerName = header.ownerName,
                                ownerImageURL = header.ownerImageURL,
                                onOwnerClick = actions.onOwnerClick,
                                artists = header.artists,
                                onArtistClick = actions.onArtistClick,
                                typeLabel = header.typeLabel,
                                // Stands where the facts will, so the header doesn't jump when they arrive.
                                meta =
                                    if (skeleton) {
                                        listOf(stringResource(Res.string.common_loading))
                                    } else {
                                        collectionMeta(header.year, header.songCount, header.durationMs)
                                    },
                                onPlay = actions.onPlay,
                                onShufflePlay = actions.onShuffle,
                                onAddToQueue = actions.onAddToQueue,
                                isPlaying = header.playback == CollectionPlaybackState.Playing,
                                isCurrent = header.playback.isCurrent,
                                isPlayLoading = header.playback == CollectionPlaybackState.Loading,
                                isShuffleLoading = header.isShuffleLoading,
                                isAddToQueueLoading = header.isAddToQueueLoading,
                                showFollowButton = header.isSaved != null,
                                isFollowing = header.isSaved == true,
                                isFollowLoading = header.isSaveLoading,
                                onFollowClick = actions.onToggleSaved,
                                onEdit = actions.onEdit,
                                menuItems = menuItems,
                                sharedElementKey = header.sharedElementKey,
                                isJamGuest = list.isJamGuest,
                                onAddToJam = actions.onAddToJam,
                            )
                        }
                    }
                },
            )
        }
    }
}

/** The bar above a collection page, so headless renders can stand in for the windowed one. */
typealias CollectionTopBar =
    @Composable (title: @Composable () -> Unit, actions: @Composable RowScope.() -> Unit) -> Unit

val DefaultCollectionTopBar: CollectionTopBar = { title, actions ->
    ApplicationMainBar(backButton = true, title = title, actions = actions, transparent = true)
}

/**
 * The frame of a collection or artist page: the artwork's colour behind everything, and a bar that stays
 * clear while the header shows and then takes over its title and Play button.
 *
 * [content] reports the header's height in pixels, which decides when the bar takes over.
 */
@Composable
internal fun CollectionPageScaffold(
    title: String,
    artworkModel: Any?,
    playback: CollectionPlaybackState,
    onPlay: () -> Unit,
    listState: LazyListState,
    modifier: Modifier = Modifier,
    artworkResource: DrawableResource? = null,
    showPlay: Boolean = true,
    topBar: CollectionTopBar = DefaultCollectionTopBar,
    content: @Composable (onHeaderSize: (Int) -> Unit) -> Unit,
) {
    val bar = AppComponents.slot(CollectionsSlots.CollapsedBar)[AppState.Default]
    val page = AppComponents.slot(CollectionsSlots.PageHeader)[AppState.Default]
    var headerHeight by remember { mutableIntStateOf(0) }
    // The bar takes over once the header's Play button has gone under it.
    val overlap = with(LocalDensity.current) { (page.compactPlaySize * 1.5f).roundToPx() }
    val collapsed by remember(listState, overlap) {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 ||
                (headerHeight > 0 && listState.firstVisibleItemScrollOffset > headerHeight - overlap)
        }
    }
    val barAlpha by animateFloatAsState(if (collapsed) 1f else 0f, tween(bar.fadeMillis))

    Column(modifier = modifier.fillMaxSize().collectionBackdrop(artworkModel, listState, artworkResource)) {
        Box(Modifier.zIndex(1f)) {
            Box(Modifier.matchParentSize().graphicsLayer { alpha = barAlpha }.background(bar.background))
            val barTitle: @Composable () -> Unit = {
                if (collapsed) CollapsedCollectionTitle(title, artworkModel, artworkResource)
            }
            val barActions: @Composable RowScope.() -> Unit = {
                if (collapsed && showPlay) {
                    val playing = playback == CollectionPlaybackState.Playing
                    MillenniumIconButton(
                        onClick = onPlay,
                        loading = playback == CollectionPlaybackState.Loading,
                        style = MillenniumIconButtonStyle.Primary,
                        size = DpSize(bar.playSize, bar.playSize),
                    ) {
                        AppIcon(
                            imageVector = if (playing) Iconsax.IconsaxPause else Iconsax.IconsaxPlay,
                            contentDescription =
                                stringResource(
                                    if (playing) {
                                        Res.string.player_pause_content_description
                                    } else {
                                        Res.string.player_play_content_description
                                    },
                                ),
                        )
                    }
                }
            }
            topBar(barTitle, barActions)
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            content { headerHeight = it }
        }
    }
}

@Composable
private fun CollapsedCollectionTitle(
    title: String,
    artworkModel: Any?,
    artworkResource: DrawableResource?,
) {
    val look = AppComponents.slot(ContentSlots.CollectionHeader)[AppState.Default]
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(look.collapsedSpacing),
    ) {
        val artwork = Modifier.size(look.collapsedArtworkSize).clip(look.collapsedArtworkShape)
        when {
            artworkModel != null -> {
                AsyncImage(
                    model = artworkModel,
                    contentDescription = null,
                    modifier = artwork,
                    contentScale = ContentScale.Crop,
                )
            }

            artworkResource != null -> {
                androidx.compose.foundation.Image(
                    painter = painterResource(artworkResource),
                    contentDescription = null,
                    modifier = artwork,
                    contentScale = ContentScale.Crop,
                )
            }

            else -> {
                Box(artwork, contentAlignment = Alignment.Center) {
                    Text(title.take(1).ifBlank { "?" }.uppercase(), style = look.collapsedPlaceholderStyle)
                }
            }
        }
        Text(text = title, style = look.collapsedTitleStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
