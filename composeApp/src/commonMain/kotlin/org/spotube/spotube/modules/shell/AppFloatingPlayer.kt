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

package org.spotube.spotube.modules.shell


import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.millennium.theme.millenniumSurface
import org.spotube.millennium.theme.MillenniumTheme
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape

import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppSlots
import org.spotube.spotube.core.ui.theming.engine.AppState
import com.composeunstyled.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.jam.JamRole
import org.spotube.spotube.core.jam.JamRoomService
import org.spotube.spotube.core.ui.component.AmbientArtworkBackdrop
import org.spotube.spotube.core.ui.component.ModernPlayButton
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxPause
import org.spotube.spotube.resources.iconsax.IconsaxPlay
import org.spotube.spotube.resources.iconsax.IconsaxMusic
import org.jetbrains.compose.resources.stringResource
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.player_play_content_description
import spotube.composeapp.generated.resources.player_pause_content_description
import spotube.composeapp.generated.resources.player_nothing_playing
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface

internal val FloatingPlayerContentHeight = 64.dp
internal val FloatingPlayerBottomBleed = 16.dp
private const val SWIPE_SKIP_THRESHOLD_PX = 90f

// The floating player on small screens that appears above the floating AppBottombar
//
// on left the album art, song title, artists grouped together
// on right the playback controls
// top border is actually the progress bar
// users can skip to next or previous track by swiping left or right on the player
//
// the player can be expanded to the full screen by swiping up on the player, and can be collapsed
// back to the floating player by swiping down on the player
@Composable
fun AppFloatingPlayer(
    modifier: Modifier = Modifier,
    onExpand: (() -> Unit)? = null,
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
    audioPlayer: AudioPlayerInterface = koinInject(),
    audioPlayerQueue: AudioPlayerQueue = koinInject()
) {
    val playerUiState = rememberPlayerUiState(audioPlayer, audioPlayerQueue)
    val jamRoomService: JamRoomService = koinInject()
    val isJamGuest by jamRoomService.role
        .map { it == JamRole.Guest }
        .collectAsStateWithLifecycle(initialValue = false)
    val scope = rememberCoroutineScope()
    val albumArtModifier =
        rememberSharedAlbumArtModifier(sharedTransitionScope, animatedVisibilityScope)

    fun onPlayPause() {
        scope.launch {
            if (playerUiState.isPlaying || playerUiState.isBuffering) {
                audioPlayer.pause()
            } else {
                audioPlayer.play()
            }
        }
    }

    FloatingPlayerContent(
        playerUiState = playerUiState,
        modifier = modifier,
        onExpand = onExpand,
        albumArtModifier = albumArtModifier,
        onPlayPause = ::onPlayPause,
        onSkipNext = if (isJamGuest) null else ({ scope.launch { audioPlayer.skipToNext() } }),
        onSkipPrevious = if (isJamGuest) null else ({ scope.launch { audioPlayer.skipToPrevious() } }),
        heartButton = { PlayerHeartButton() }
    )
}

@Composable
internal fun FloatingPlayerContent(
    playerUiState: PlayerUiState,
    modifier: Modifier = Modifier,
    onExpand: (() -> Unit)? = null,
    albumArtModifier: Modifier = Modifier,
    onPlayPause: () -> Unit,
    onSkipNext: (() -> Unit)? = null,
    onSkipPrevious: (() -> Unit)? = null,
    heartButton: @Composable () -> Unit
) {
    val coverModel = playerUiState.coverModel
    val root = AppComponents.slot(AppSlots.FloatingPlayerRoot)[AppState.Default]
    val art = AppComponents.slot(AppSlots.FloatingPlayerArtwork)[AppState.Default]
    val info = AppComponents.slot(AppSlots.FloatingPlayerInfo)[AppState.Default]
    val colors = MillenniumTheme.colors
    var swipeOffsetX by remember { mutableFloatStateOf(0f) }
    val canSwipeSkip = playerUiState.queue.size > 1 && (onSkipNext != null || onSkipPrevious != null)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(FloatingPlayerContentHeight + FloatingPlayerBottomBleed)
            .padding(horizontal = root.horizontalMargin)
            .millenniumSurface(
                background = root.background,
                shape = root.shape,
                borderColor = root.borderColor,
                borderWidth = root.borderWidth,
                shadowElevation = root.shadowElevation,
            )
            .clip(root.shape)
            .then(
                if (onExpand != null) {
                    Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onExpand
                    )
                } else {
                    Modifier
                }
            )
    ) {
        // Subtle ambient wash derived from the playing track's artwork.
        if (coverModel != null) {
            AmbientArtworkBackdrop(
                model = coverModel,
                baseColor = colors.surface,
                blurRadius = 32.dp,
                intensity = 0.55f,
                topScrimAlpha = 0.78f,
                midScrimAlpha = 0.86f,
                bottomScrimAlpha = 0.94f,
                modifier = Modifier.matchParentSize()
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                // Only the surface extends beneath the navigation bar, not the controls.
                .padding(bottom = FloatingPlayerBottomBleed)
        ) {
            PlayerLinearProgressBar(
                progress = playerUiState.progress,
                bufferedProgress = playerUiState.bufferedProgress,
                isBuffering = playerUiState.isBuffering,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(root.progressHeight)
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .width(30.dp)
                        .height(3.dp)
                        .clip(CircleShape)
                        .background(colors.muted.copy(alpha = 0.30f))
                )
            }
            Spacer(modifier = Modifier.height((root.progressSpacing - 7.dp).coerceAtLeast(2.dp)))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(root.contentPadding),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .then(
                            if (canSwipeSkip) {
                                Modifier.pointerInput(onSkipNext, onSkipPrevious) {
                                    detectHorizontalDragGestures(
                                        onDragEnd = {
                                            when {
                                                swipeOffsetX <= -SWIPE_SKIP_THRESHOLD_PX -> onSkipNext?.invoke()
                                                swipeOffsetX >= SWIPE_SKIP_THRESHOLD_PX -> onSkipPrevious?.invoke()
                                            }
                                            swipeOffsetX = 0f
                                        },
                                        onDragCancel = { swipeOffsetX = 0f },
                                        onHorizontalDrag = { _, dragAmount ->
                                            swipeOffsetX = (swipeOffsetX + dragAmount).coerceIn(-140f, 140f)
                                        }
                                    )
                                }
                            } else {
                                Modifier
                            }
                        )
                        .graphicsLayer { translationX = swipeOffsetX * 0.22f },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(art.size)
                            .then(albumArtModifier)
                            .clip(art.shape)
                            .background(art.background)
                            .border(1.dp, colors.border.copy(alpha = 0.5f), art.shape),
                        contentAlignment = Alignment.Center
                    ) {
                        AnimatedContent(
                            targetState = coverModel,
                            transitionSpec = { fadeIn(tween(240)) togetherWith fadeOut(tween(240)) },
                            label = "floating-art"
                        ) { model ->
                            if (model != null) AsyncImage(
                                model = model,
                                contentDescription = playerUiState.title,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                            else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                AppIcon(
                                    Iconsax.IconsaxMusic, contentDescription = null,
                                    tint = art.placeholderTint, modifier = Modifier.size(art.placeholderSize)
                                )
                            }
                        }
                    }
                    Column(modifier = Modifier.padding(start = art.spacing)) {
                        Text(
                            text = if (playerUiState.queue.isEmpty()) stringResource(Res.string.player_nothing_playing) else playerUiState.title,
                            style = info.titleStyle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (playerUiState.queue.isNotEmpty()) Text(
                            text = playerUiState.artists,
                            style = info.subtitleStyle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    heartButton()
                    Spacer(modifier = Modifier.size(root.controlsSpacing))
                    ModernPlayButton(
                        isPlaying = playerUiState.isPlaying || playerUiState.isBuffering,
                        onClick = onPlayPause,
                        enabled = playerUiState.queue.isNotEmpty(),
                        size = 36.dp,
                        iconSize = 18.dp
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun rememberSharedAlbumArtModifier(
    sharedTransitionScope: SharedTransitionScope?,
    animatedVisibilityScope: AnimatedVisibilityScope?
): Modifier {
    if (sharedTransitionScope == null || animatedVisibilityScope == null) return Modifier

    with(sharedTransitionScope) {
        return Modifier.sharedElement(
            sharedContentState = rememberSharedContentState(key = "player_album_art"),
            animatedVisibilityScope = animatedVisibilityScope
        )
    }
}
