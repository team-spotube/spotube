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

package org.spotube.spotube.core.ui.component.cards


import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import com.composeunstyled.LocalTextStyle
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppSlots
import org.spotube.spotube.core.ui.theming.engine.AppState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import compose.icons.FeatherIcons
import compose.icons.feathericons.ExternalLink
import org.spotube.spotube.core.ui.component.AdaptiveDropdownBottomSheet
import org.spotube.spotube.core.ui.component.AdaptiveMenuItem
import org.spotube.spotube.core.ui.component.LocalAnimatedVisibilityScope
import org.spotube.spotube.core.ui.component.LocalSharedTransitionScope
import org.spotube.spotube.core.ui.component.ModernCircleButtonStyle
import org.spotube.spotube.core.ui.component.ModernCircleIconButton
import org.spotube.spotube.core.ui.component.ModernPlayButton
import org.spotube.spotube.core.ui.component.PlayingEqualizerBars
import org.spotube.spotube.core.ui.component.sharedElementOrNone
import org.spotube.spotube.core.ui.misc.TextWithShimmer
import org.spotube.spotube.core.ui.misc.shimmerApply
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxAddSquare
import org.spotube.spotube.resources.iconsax.IconsaxPause
import org.spotube.spotube.resources.iconsax.IconsaxPlay
import org.jetbrains.compose.resources.stringResource
import spotube.composeapp.generated.resources.*
import kotlin.math.roundToInt

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun PlayableCard(
    title: String,
    subtitle: String? = null,
    imageURL: String? = null,
    isPlaying: Boolean = false,
    onClick: (() -> Unit)? = null,
    onPlay: (() -> Unit)? = null,
    onAddToQueue: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    sharedElementKey: String? = null,
    listMode: Boolean = false,
    playLoading: Boolean = false,
    addToQueueLoading: Boolean = false,
    /** Raw artwork (e.g. embedded cover bytes) that wins over [imageURL] when not null. */
    imageModel: Any? = null,
    extraMenuItems: List<AdaptiveMenuItem> = emptyList()
) {
    val artworkModel = imageModel ?: imageURL
    var menuOpen by remember { mutableStateOf(false) }
    var menuOffset by remember { mutableStateOf<Offset?>(null) }

    val hasContextMenu = onPlay != null || (onAddToQueue != null && !isPlaying) ||
        (onClick != null && onClick != onPlay) || extraMenuItems.isNotEmpty()
    val menuItems = if (menuOpen && hasContextMenu) {
        buildList {
            onPlay?.let { play ->
                add(
                    AdaptiveMenuItem(
                        icon = if (isPlaying) Iconsax.IconsaxPause else Iconsax.IconsaxPlay,
                        label = stringResource(
                            if (isPlaying) Res.string.player_pause_content_description
                            else Res.string.player_play_content_description
                        ),
                        onClick = play
                    )
                )
            }
            onAddToQueue?.takeIf { !isPlaying }?.let { addToQueue ->
                add(
                    AdaptiveMenuItem(
                        icon = Iconsax.IconsaxAddSquare,
                        label = stringResource(Res.string.player_add_to_queue_content_description),
                        onClick = addToQueue
                    )
                )
            }
            if (onClick != null && onClick != onPlay) {
                add(
                    AdaptiveMenuItem(
                        icon = FeatherIcons.ExternalLink,
                        label = stringResource(Res.string.common_open),
                        onClick = onClick
                    )
                )
            }
            if (extraMenuItems.isNotEmpty()) {
                extraMenuItems.forEachIndexed { idx, item ->
                    add(if (idx == 0 && isNotEmpty()) item.copy(dividerBefore = true) else item)
                }
            }
        }
    } else {
        emptyList()
    }
    val onLongClickAction: (() -> Unit)? = if (hasContextMenu) ({
        menuOffset = null
        menuOpen = true
    }) else null
    val onRightClickAction: ((Offset) -> Unit)? = if (hasContextMenu) ({ point ->
        menuOffset = point
        menuOpen = true
    }) else null

    if (listMode) {
        Box(modifier = modifier) {
            PlayableListTile(
                title,
                subtitle,
                imageURL,
                isPlaying,
                onClick,
                onPlay,
                onAddToQueue,
                Modifier,
                sharedElementKey,
                playLoading = playLoading,
                addToQueueLoading = addToQueueLoading,
                imageModel = artworkModel,
                onLongClick = onLongClickAction,
                onRightClick = onRightClickAction
            )
            if (hasContextMenu) {
                AdaptiveDropdownBottomSheet(
                    expanded = menuOpen,
                    onExpandedChange = {
                        menuOpen = it
                        if (!it) menuOffset = null
                    },
                    items = menuItems,
                    passThroughOutsideClicks = true,
                    modifier = menuOffset?.let { point ->
                        Modifier.offset { IntOffset(point.x.roundToInt(), point.y.roundToInt()) }
                    } ?: Modifier,
                    trigger = { Spacer(Modifier.size(1.dp)) }
                )
            }
        }
        return
    }
    val touchInput = LocalInputModeManager.current.inputMode == InputMode.Touch
    val sharedTransitionScope = LocalSharedTransitionScope.current
    val animatedVisibilityScope = LocalAnimatedVisibilityScope.current

    val artworkTheme = AppComponents.slot(AppSlots.MediaCardArtwork)[AppState.Default]
    val infoTheme = AppComponents.slot(AppSlots.MediaCardInfo)[AppState.Default]

    Box(modifier = modifier) {
    MediaCardSurface(
        modifier = Modifier,
        onClick = onClick ?: onPlay,
        interactive = onClick != null || onPlay != null || onAddToQueue != null,
        onLongClick = onLongClickAction,
        onRightClick = onRightClickAction
    ) { highlighted ->
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(modifier = Modifier.fillMaxWidth().shimmerApply()) {
                MediaArtwork(
                    model = artworkModel,
                    title = title,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(artworkTheme.shape)
                        .sharedElementOrNone(
                            key = sharedElementKey,
                            sharedTransitionScope = sharedTransitionScope,
                            animatedVisibilityScope = animatedVisibilityScope
                        ),
                    shape = artworkTheme.shape
                )

                if (isPlaying) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(artworkTheme.actionPadding)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.62f))
                            .border(1.dp, Color.White.copy(alpha = 0.18f), CircleShape)
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        PlayingEqualizerBars(
                            isPlaying = true,
                            color = Color.White,
                            size = 12.dp
                        )
                    }
                }

                if (onPlay != null || onAddToQueue != null) {
                    val showControls = highlighted || touchInput || (isPlaying && onPlay != null) ||
                        playLoading || addToQueueLoading
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .clip(artworkTheme.shape)
                    ) {
                        this@Column.AnimatedVisibility(
                            visible = highlighted || isPlaying,
                            enter = fadeIn(tween(180)),
                            exit = fadeOut(tween(160)),
                            modifier = Modifier.align(Alignment.BottomCenter)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(72.dp)
                                    .background(
                                        Brush.verticalGradient(
                                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.42f))
                                        )
                                    )
                            )
                        }
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(artworkTheme.actionPadding)
                        ) {
                            this@Column.AnimatedVisibility(
                                visible = showControls,
                                enter = fadeIn(tween(180)) + slideInVertically(tween(180)) { it / 3 },
                                exit = fadeOut(tween(140)) + slideOutVertically(tween(140)) { it / 3 }
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier.padding(4.dp)
                                ) {
                                    // While this collection is playing the play/pause toggle stays
                                    // visible and the add-to-queue action is hidden entirely.
                                    onAddToQueue?.takeIf { !isPlaying }?.let {
                                        ModernCircleIconButton(
                                            icon = Iconsax.IconsaxAddSquare,
                                            contentDescription = stringResource(
                                                Res.string.player_add_to_queue_content_description
                                            ),
                                            onClick = onAddToQueue,
                                            loading = addToQueueLoading,
                                            size = artworkTheme.actionSize,
                                            style = ModernCircleButtonStyle.Tonal
                                        )
                                        Spacer(modifier = Modifier.height(artworkTheme.actionSpacing))
                                    }
                                    onPlay?.let {
                                        ModernPlayButton(
                                            isPlaying = isPlaying,
                                            onClick = onPlay,
                                            loading = playLoading,
                                            size = artworkTheme.actionSize
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Column(
                modifier = Modifier.fillMaxWidth().padding(infoTheme.padding)
            ) {
                TextWithShimmer(
                    text = title,
                    style = infoTheme.titleStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(infoTheme.spacing))
                subtitle?.let {
                    TextWithShimmer(
                        text = subtitle,
                        style = infoTheme.subtitleStyle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

    }
    if (hasContextMenu) {
        AdaptiveDropdownBottomSheet(
            expanded = menuOpen,
            onExpandedChange = {
                menuOpen = it
                if (!it) menuOffset = null
            },
            items = menuItems,
            passThroughOutsideClicks = true,
            modifier = menuOffset?.let { point ->
                Modifier.offset { IntOffset(point.x.roundToInt(), point.y.roundToInt()) }
            } ?: Modifier,
            trigger = { Spacer(Modifier.size(1.dp)) }
        )
    }
    }
}

@PreviewLightDark
@Composable
private fun PlayableCardPreview() {
    Box {
        PlayableCard(
            title = stringResource(Res.string.media_preview_title),
            subtitle = stringResource(Res.string.media_preview_subtitle),
            imageURL = "https://placehold.co/600x400",
            isPlaying = true,
            onClick = {},
            onPlay = {},
            onAddToQueue = {}
        )
    }
}
