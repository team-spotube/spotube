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

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.composeunstyled.LocalTextStyle
import compose.icons.FeatherIcons
import compose.icons.feathericons.ExternalLink
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.spotube.core.ui.component.AdaptiveDropdownBottomSheet
import org.spotube.spotube.core.ui.component.AdaptiveMenuItem
import org.spotube.spotube.core.ui.component.LocalAnimatedVisibilityScope
import org.spotube.spotube.core.ui.component.LocalSharedTransitionScope
import org.spotube.spotube.core.ui.component.PlayingIndicator
import org.spotube.spotube.core.ui.component.sharedElementOrNone
import org.spotube.spotube.core.ui.misc.TextWithShimmer
import org.spotube.spotube.core.ui.misc.shimmerApply
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppSlots
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxAddSquare
import org.spotube.spotube.resources.iconsax.IconsaxPause
import org.spotube.spotube.resources.iconsax.IconsaxPlay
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
    /** Raw artwork (e.g. embedded cover bytes) that wins over [imageURL] when not null. */
    imageModel: Any? = null,
    extraMenuItems: List<AdaptiveMenuItem> = emptyList(),
    /** The player is on this card's collection, playing or paused. [isPlaying] says which. */
    isCurrent: Boolean = isPlaying,
    /** Draws the artwork instead of [imageModel]. */
    artwork: (@Composable () -> Unit)? = null,
) {
    val artworkModel = imageModel ?: imageURL
    var menuOpen by remember { mutableStateOf(false) }
    var menuOffset by remember { mutableStateOf<Offset?>(null) }

    val hasContextMenu =
        onPlay != null || (onAddToQueue != null && !isCurrent) ||
            (onClick != null && onClick != onPlay) || extraMenuItems.isNotEmpty()
    val menuItems =
        if (menuOpen && hasContextMenu) {
            buildList {
                onPlay?.let { play ->
                    add(
                        AdaptiveMenuItem(
                            icon = if (isPlaying) Iconsax.IconsaxPause else Iconsax.IconsaxPlay,
                            label =
                                stringResource(
                                    if (isPlaying) {
                                        Res.string.player_pause_content_description
                                    } else {
                                        Res.string.player_play_content_description
                                    },
                                ),
                            onClick = play,
                        ),
                    )
                }
                onAddToQueue?.takeIf { !isCurrent }?.let { addToQueue ->
                    add(
                        AdaptiveMenuItem(
                            icon = Iconsax.IconsaxAddSquare,
                            label = stringResource(Res.string.player_add_to_queue_content_description),
                            onClick = addToQueue,
                        ),
                    )
                }
                if (onClick != null && onClick != onPlay) {
                    add(
                        AdaptiveMenuItem(
                            icon = FeatherIcons.ExternalLink,
                            label = stringResource(Res.string.common_open),
                            onClick = onClick,
                        ),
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
    val onLongClickAction: (() -> Unit)? =
        if (hasContextMenu) {
            (
                {
                    menuOffset = null
                    menuOpen = true
                }
            )
        } else {
            null
        }
    val onRightClickAction: ((Offset) -> Unit)? =
        if (hasContextMenu) {
            (
                { point ->
                    menuOffset = point
                    menuOpen = true
                }
            )
        } else {
            null
        }

    if (listMode) {
        val interaction = remember { MutableInteractionSource() }
        val hovered by interaction.collectIsHoveredAsState()
        var focused by remember { mutableStateOf(false) }
        Box(modifier = modifier.hoverable(interaction).onFocusChanged { focused = it.hasFocus }) {
            PlayableListTile(
                title = title,
                subtitle = subtitle,
                imageURL = imageURL,
                isPlaying = isPlaying,
                isCurrent = isCurrent,
                onClick = onClick,
                onPlay = onPlay.takeIf { hovered || focused || isCurrent || playLoading },
                sharedElementKey = sharedElementKey,
                playLoading = playLoading,
                imageModel = artworkModel,
                artwork = artwork,
                onLongClick = onLongClickAction,
                onRightClick = onRightClickAction,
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
                    modifier =
                        menuOffset?.let { point ->
                            Modifier.offset { IntOffset(point.x.roundToInt(), point.y.roundToInt()) }
                        } ?: Modifier,
                    trigger = { Spacer(Modifier.size(1.dp)) },
                )
            }
        }
        return
    }
    val sharedTransitionScope = LocalSharedTransitionScope.current
    val animatedVisibilityScope = LocalAnimatedVisibilityScope.current

    val artworkTheme = AppComponents.slot(AppSlots.MediaCardArtwork)[AppState.Default]
    val infoTheme = AppComponents.slot(AppSlots.MediaCardInfo)[if (isCurrent) AppState.Selected else AppState.Default]

    Box(modifier = modifier) {
        MediaCardSurface(
            modifier = Modifier,
            onClick = onClick ?: onPlay,
            interactive = onClick != null || onPlay != null || onAddToQueue != null,
            onLongClick = onLongClickAction,
            onRightClick = onRightClickAction,
        ) { highlighted ->
            Column(modifier = Modifier.fillMaxWidth()) {
                Box(modifier = Modifier.fillMaxWidth().shimmerApply()) {
                    MediaArtwork(
                        model = artworkModel,
                        title = title,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .aspectRatio(1f)
                                .clip(artworkTheme.shape)
                                .sharedElementOrNone(
                                    key = sharedElementKey,
                                    sharedTransitionScope = sharedTransitionScope,
                                    animatedVisibilityScope = animatedVisibilityScope,
                                ),
                        shape = artworkTheme.shape,
                        artwork = artwork,
                    )

                    // One button, and only when it is wanted: under the pointer or keyboard focus, or on the
                    // collection the player is on. Everything else is in the menu (long press, right click).
                    if (onPlay != null) {
                        Box(
                            modifier = Modifier.fillMaxWidth().aspectRatio(1f).padding(artworkTheme.actionPadding),
                            contentAlignment = Alignment.BottomEnd,
                        ) {
                            this@Column.AnimatedVisibility(
                                visible = highlighted || isCurrent || playLoading,
                                enter = fadeIn(),
                                exit = fadeOut(),
                            ) {
                                MillenniumIconButton(
                                    onClick = onPlay,
                                    loading = playLoading,
                                    modifier = Modifier.size(artworkTheme.actionSize),
                                    style = MillenniumIconButtonStyle.Primary,
                                ) {
                                    AppIcon(
                                        imageVector = if (isPlaying) Iconsax.IconsaxPause else Iconsax.IconsaxPlay,
                                        contentDescription =
                                            stringResource(
                                                if (isPlaying) {
                                                    Res.string.player_pause_content_description
                                                } else {
                                                    Res.string.player_play_content_description
                                                },
                                            ),
                                        tint = LocalTextStyle.current.color,
                                    )
                                }
                            }
                        }
                    }
                }
                Column(
                    modifier = Modifier.fillMaxWidth().padding(infoTheme.padding),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(infoTheme.spacing),
                    ) {
                        TextWithShimmer(
                            text = title,
                            style = infoTheme.titleStyle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (isCurrent) PlayingIndicator(isPlaying)
                    }
                    Spacer(modifier = Modifier.height(infoTheme.spacing))
                    subtitle?.let {
                        TextWithShimmer(
                            text = subtitle,
                            style = infoTheme.subtitleStyle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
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
                modifier =
                    menuOffset?.let { point ->
                        Modifier.offset { IntOffset(point.x.roundToInt(), point.y.roundToInt()) }
                    } ?: Modifier,
                trigger = { Spacer(Modifier.size(1.dp)) },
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
            isCurrent = true,
            onClick = {},
            onPlay = {},
            onAddToQueue = {},
        )
    }
}
