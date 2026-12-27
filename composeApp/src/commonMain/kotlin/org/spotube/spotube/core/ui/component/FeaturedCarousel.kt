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
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import coil3.compose.AsyncImage
import com.composeunstyled.Text
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseItem
import org.spotube.spotube.core.playback.CollectionPlaybackState
import org.spotube.spotube.core.ui.coverflow.Coverflow
import org.spotube.spotube.core.ui.coverflow.CoverflowParams
import org.spotube.spotube.core.ui.coverflow.CoverflowState
import org.spotube.spotube.core.ui.coverflow.rememberCoverflowState
import org.spotube.spotube.core.ui.image.artworkModel
import org.spotube.spotube.core.ui.image.asArtworkModel
import org.spotube.spotube.core.ui.misc.LocalReducedMotion
import org.spotube.spotube.core.ui.misc.PageWidth
import org.spotube.spotube.core.ui.misc.currentPageWidth
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.ContentSlots
import org.spotube.spotube.modules.home.FeaturedItem
import org.spotube.spotube.modules.home.key
import org.spotube.spotube.modules.home.title
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxPause
import org.spotube.spotube.resources.iconsax.IconsaxPlay
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.home_pause_item
import spotube.composeapp.generated.resources.home_play_item
import spotube.composeapp.generated.resources.media_playlist

/**
 * The plugin's highlights. A card at the side comes to the middle when tapped; the middle one opens, or plays
 * if it is a track. With reduced motion the cards lie flat and change place without sliding.
 */
@Composable
fun FeaturedCarousel(
    items: List<FeaturedItem>,
    onOpen: (FeaturedItem) -> Unit,
    onTogglePlay: (FeaturedItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    val centerIndex = items.size / 2
    var selectedIndex by remember { mutableIntStateOf(centerIndex) }
    val state = rememberCoverflowState(centerIndex) { index -> selectedIndex = index }
    val isSmallScreen = currentPageWidth() == PageWidth.Compact
    val look = AppComponents.slot(ContentSlots.FeaturedCarousel)[AppState.Default]
    val isStill = LocalReducedMotion.current
    val scope = rememberCoroutineScope()

    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .height(if (isSmallScreen) look.compactHeight else look.height),
        contentAlignment = Alignment.Center,
    ) {
        Coverflow(
            state = state,
            params =
                CoverflowParams(
                    size = 1f,
                    offset = look.itemOffset,
                    angle = if (isStill) 0f else look.itemAngle,
                    shift = look.itemShift,
                    zoom = look.itemZoom,
                    mirror = false,
                ),
        ) {
            items(
                items = items.indices.toList(),
                key = { index: Int -> "$index/${items[index].item.key}" },
            ) { index: Int ->
                val item = items[index]
                val isCentered = selectedIndex == index
                FeaturedCarouselCard(
                    item = item,
                    isCentered = isCentered,
                    onClick = {
                        when {
                            isCentered -> onOpen(item)
                            isStill -> scope.launch { state.showItem(index) }
                            else -> state.scrollToItem(index)
                        }
                    },
                    onTogglePlay = { onTogglePlay(item) },
                )
            }
        }
    }
}

/** [CoverflowState.scrollToItem] without the slide. */
private suspend fun CoverflowState.showItem(index: Int) {
    geometry?.let { lazyListState.scrollToItem(index + 1, -it.spacerWidth) }
}

@Composable
private fun FeaturedCarouselCard(
    item: FeaturedItem,
    isCentered: Boolean,
    onClick: () -> Unit,
    onTogglePlay: () -> Unit,
) {
    val hazeState = rememberHazeState()
    val look = AppComponents.slot(ContentSlots.FeaturedCarousel)[AppState.Default]
    val title = item.item.title
    val dimAlpha by animateFloatAsState(
        targetValue = if (isCentered) 0f else look.dimAlpha,
        animationSpec = tween(look.fadeMillis),
        label = "dim_alpha",
    )

    Box(
        modifier =
            Modifier
                .clip(look.cardShape)
                .clickable(role = Role.Button, onClick = onClick)
                .aspectRatio(1f)
                .hazeSource(hazeState),
    ) {
        AsyncImage(
            model = item.item.artwork(),
            contentDescription = title,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
        )

        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dimAlpha)))

        Box(
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(look.scrimHeight)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, look.scrimColor))),
        )
    }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(look.contentPadding),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(look.textSpacing)) {
                Text(text = title, style = look.titleStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(text = item.item.subtitle(), style = look.subtitleStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }

            Box(Modifier.size(look.buttonSize)) {
                // After the fade, remove the effect so Haze can release the off-center artwork capture.
                androidx.compose.animation.AnimatedVisibility(
                    visible = isCentered,
                    enter = fadeIn(tween(look.fadeMillis)),
                    exit = fadeOut(tween(look.fadeMillis)),
                ) {
                    val buttonBlurStyle =
                        remember(look.buttonBlur, look.buttonGlassTint) {
                            HazeBlurStyle {
                                blurRadius(look.buttonBlur)
                                colorEffects(listOf(HazeColorEffect.tint(look.buttonGlassTint)))
                            }
                        }
                    FeaturedPlayButton(
                        title = title,
                        playback = item.playback,
                        enabled = isCentered,
                        onClick = onTogglePlay,
                        modifier =
                            Modifier.clip(CircleShape).hazeBlur(
                                input = HazeInput.Sources(hazeState),
                                style = buttonBlurStyle,
                            ),
                    )
                }
            }
        }
    }
}

@Composable
private fun FeaturedPlayButton(
    title: String,
    playback: CollectionPlaybackState,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val look = AppComponents.slot(ContentSlots.FeaturedCarousel)[AppState.Default]
    val isPlaying = playback == CollectionPlaybackState.Playing
    MillenniumIconButton(
        onClick = onClick,
        modifier = modifier,
        size = DpSize(look.buttonSize, look.buttonSize),
        enabled = enabled,
        loading = playback == CollectionPlaybackState.Loading,
        style = MillenniumIconButtonStyle.Quiet,
        foreground = look.buttonTint,
    ) {
        AppIcon(
            imageVector = if (isPlaying) Iconsax.IconsaxPause else Iconsax.IconsaxPlay,
            contentDescription =
                stringResource(if (isPlaying) Res.string.home_pause_item else Res.string.home_play_item, title),
            tint = look.buttonTint,
        )
    }
}

internal fun MetadataBrowseItem.artwork(): Any? =
    when (this) {
        is MetadataBrowseItem.Album -> data.thumbnails.asArtworkModel()
        is MetadataBrowseItem.Playlist -> data.thumbnails.asArtworkModel()
        is MetadataBrowseItem.Track -> data.artworkModel()
        is MetadataBrowseItem.Artist -> data.thumbnails.asArtworkModel()
        is MetadataBrowseItem.User -> data.thumbnails.asArtworkModel()
    }

@Composable
private fun MetadataBrowseItem.subtitle(): String =
    when (this) {
        is MetadataBrowseItem.Album -> {
            data.artists.joinToString { it.name }
        }

        is MetadataBrowseItem.Playlist -> {
            data.owner?.let { it.displayName ?: it.username } ?: stringResource(Res.string.media_playlist)
        }

        is MetadataBrowseItem.Track -> {
            data.artists.joinToString { it.name }
        }

        is MetadataBrowseItem.Artist, is MetadataBrowseItem.User -> {
            ""
        }
    }
