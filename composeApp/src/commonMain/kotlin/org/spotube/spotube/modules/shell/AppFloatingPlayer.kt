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

import androidx.compose.foundation.background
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.composeunstyled.Text
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.spotube.millennium.theme.MillenniumTheme
import org.spotube.millennium.theme.millenniumSurface
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.playback.PlayerController
import org.spotube.spotube.core.playback.PlayerEvent
import org.spotube.spotube.core.ui.image.rememberArtworkColor
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppSlots
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.NowPlayingSlots
import org.spotube.spotube.modules.shell.nowplaying.PlayPauseButton
import org.spotube.spotube.modules.shell.nowplaying.SwipePager
import org.spotube.spotube.modules.shell.nowplaying.animatedArtworkTint
import org.spotube.spotube.modules.shell.nowplaying.rememberHapticPlayerEvents
import org.spotube.spotube.modules.shell.nowplaying.rememberSwipeToSkip
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxMusic
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.player_nothing_playing

internal val FloatingPlayerContentHeight = 64.dp
internal val FloatingPlayerBottomBleed = 16.dp

/**
 * The mini player above the bottom bar on small screens. The shell makes it the peeking edge of the player sheet, so
 * tapping it or dragging it up opens Now Playing; swiping it sideways skips.
 */
@Composable
fun AppFloatingPlayer(
    modifier: Modifier = Modifier,
    audioPlayer: AudioPlayerInterface = koinInject(),
    audioPlayerQueue: AudioPlayerQueue = koinInject(),
    controller: PlayerController = koinInject(),
) {
    val player = rememberPlayerUiState(audioPlayer, audioPlayerQueue)
    val controls by controller.controls.collectAsStateWithLifecycle()
    val artworkColor by rememberArtworkColor(player.coverModel)
    FloatingPlayerContent(
        playerUiState = player,
        modifier = modifier,
        artworkColor = artworkColor,
        canSkip = controls.canControlQueue && controls.hasTrack,
        onEvent = rememberHapticPlayerEvents(controller::onEvent),
        heartButton = { PlayerHeartButton() },
    )
}

@Composable
internal fun FloatingPlayerContent(
    playerUiState: PlayerUiState,
    onEvent: (PlayerEvent) -> Unit,
    heartButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    artworkColor: Color? = null,
    canSkip: Boolean = true,
) {
    val root = AppComponents.slot(AppSlots.FloatingPlayerRoot)[AppState.Default]
    val look = AppComponents.slot(NowPlayingSlots.FloatingPlayerControls)[AppState.Default]
    val hasTrack = playerUiState.queue.isNotEmpty()
    val colors = MillenniumTheme.colors
    val tint =
        animatedArtworkTint(artworkColor, colors.surface, listOf(colors.text, colors.muted), look.tintStrength, look.minContrast, look.colorMillis)

    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .height(FloatingPlayerContentHeight + FloatingPlayerBottomBleed)
                .padding(horizontal = root.horizontalMargin)
                .millenniumSurface(
                    background = root.background,
                    shape = root.shape,
                    borderColor = root.borderColor,
                    borderWidth = root.borderWidth,
                    shadowElevation = root.shadowElevation,
                ).background(Brush.horizontalGradient(listOf(tint, tint.copy(alpha = 0f))), root.shape),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    // Only the surface extends beneath the navigation bar, not the controls.
                    .padding(bottom = FloatingPlayerBottomBleed),
        ) {
            PlayerLinearProgressBar(
                progress = playerUiState.progress,
                bufferedProgress = playerUiState.bufferedProgress,
                isBuffering = playerUiState.isBuffering,
                modifier = Modifier.fillMaxWidth().height(root.progressHeight),
            )
            Spacer(modifier = Modifier.height(root.progressSpacing))
            Row(
                modifier = Modifier.fillMaxWidth().padding(root.contentPadding),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SwipePager(
                    swipe = rememberPlayerSwipe(playerUiState, canSkip && hasTrack, onEvent),
                    modifier = Modifier.weight(1f).clipToBounds(),
                ) { entry ->
                    val shown = if (entry == playerUiState.currentQueueEntry) playerUiState else playerUiState.showing(entry)
                    FloatingPlayerTrack(shown, hasTrack)
                }
                heartButton()
                Spacer(modifier = Modifier.width(root.controlsSpacing))
                PlayPauseButton(playerUiState, hasTrack, onEvent, DpSize(look.playSize, look.playSize), look.playShape, look.playIconSize)
            }
        }
    }
}

@Composable
private fun FloatingPlayerTrack(
    player: PlayerUiState,
    hasTrack: Boolean,
) {
    val art = AppComponents.slot(AppSlots.FloatingPlayerArtwork)[AppState.Default]
    val info = AppComponents.slot(AppSlots.FloatingPlayerInfo)[AppState.Default]
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier.size(art.size).clip(art.shape).background(art.background),
            contentAlignment = Alignment.Center,
        ) {
            val cover = player.coverModel
            if (cover != null) {
                // The title next to it says the same.
                AsyncImage(cover, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                AppIcon(
                    Iconsax.IconsaxMusic,
                    contentDescription = null,
                    tint = art.placeholderTint,
                    modifier = Modifier.size(art.placeholderSize),
                )
            }
        }
        Column(modifier = Modifier.padding(horizontal = art.spacing)) {
            Text(
                text = if (hasTrack) player.title else stringResource(Res.string.player_nothing_playing),
                style = info.titleStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (hasTrack) {
                Text(player.artists, style = info.subtitleStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
