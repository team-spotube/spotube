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

package org.spotube.spotube.modules.shell.mini

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.composables.icons.lucide.Expand
import com.composables.icons.lucide.Lucide
import com.composeunstyled.LocalTextStyle
import com.composeunstyled.Text
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.millennium.composables.MillenniumSlider
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.playback.PlayerController
import org.spotube.spotube.core.playback.PlayerControls
import org.spotube.spotube.core.playback.PlayerEvent
import org.spotube.spotube.core.shortcuts.ShortcutAction
import org.spotube.spotube.core.shortcuts.ShortcutTooltip
import org.spotube.spotube.core.ui.image.rememberArtworkColor
import org.spotube.spotube.core.ui.misc.LocalReducedMotion
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.DesktopSlots
import org.spotube.spotube.modules.shell.PlayerSeekBar
import org.spotube.spotube.modules.shell.PlayerUiState
import org.spotube.spotube.modules.shell.formatPlayerTime
import org.spotube.spotube.modules.shell.playbackProgress
import org.spotube.spotube.modules.shell.rememberPlayerUiState
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxMusicCircle
import org.spotube.spotube.resources.iconsax.IconsaxNext
import org.spotube.spotube.resources.iconsax.IconsaxPause
import org.spotube.spotube.resources.iconsax.IconsaxPlay
import org.spotube.spotube.resources.iconsax.IconsaxPrevious
import org.spotube.spotube.resources.iconsax.IconsaxVolumeCross
import org.spotube.spotube.resources.iconsax.IconsaxVolumeHigh
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.panel_nothing_playing
import spotube.composeapp.generated.resources.player_close_mini_window
import spotube.composeapp.generated.resources.player_mute_content_description
import spotube.composeapp.generated.resources.player_next_content_description
import spotube.composeapp.generated.resources.player_pause_content_description
import spotube.composeapp.generated.resources.player_play_content_description
import spotube.composeapp.generated.resources.player_previous_content_description
import spotube.composeapp.generated.resources.player_seek_label
import spotube.composeapp.generated.resources.player_unmute_content_description
import spotube.composeapp.generated.resources.player_volume_label
import kotlin.time.Duration

/** The window's content; the window itself is desktop code. Its owner has no view model store. */
@Composable
fun MiniPlayer(
    onClose: () -> Unit,
    /** Goes on what the window is dragged by. */
    dragModifier: Modifier = Modifier,
    controller: PlayerController = koinInject(),
    audioPlayer: AudioPlayerInterface = koinInject(),
    audioPlayerQueue: AudioPlayerQueue = koinInject(),
) {
    val state = rememberPlayerUiState(audioPlayer, audioPlayerQueue)
    val controls by controller.controls.collectAsStateWithLifecycle()
    MiniPlayerContent(state, controls, controller::onEvent, onClose, dragModifier)
}

/** The size the theme gives the window. */
@Composable
fun miniPlayerSize(): DpSize = AppComponents.slot(DesktopSlots.MiniPlayerRoot)[AppState.Default].let { DpSize(it.width, it.height) }

@Composable
internal fun MiniPlayerContent(
    state: PlayerUiState,
    controls: PlayerControls,
    onEvent: (PlayerEvent) -> Unit,
    onClose: () -> Unit,
    dragModifier: Modifier = Modifier,
) {
    val root = AppComponents.slot(DesktopSlots.MiniPlayerRoot)[AppState.Default]
    val info = AppComponents.slot(DesktopSlots.MiniPlayerInfo)[AppState.Default]
    val artworkColor by rememberArtworkColor(state.coverModel.takeIf { root.artworkColorStrength > 0f })
    val wash by animateColorAsState(
        artworkColor?.copy(alpha = root.artworkColorStrength) ?: Color.Transparent,
        if (LocalReducedMotion.current) snap() else tween(root.transitionMillis),
    )

    Row(
        Modifier
            .fillMaxSize()
            .background(root.background)
            .background(wash)
            .then(dragModifier)
            .padding(root.contentPadding),
        horizontalArrangement = Arrangement.spacedBy(root.spacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MiniArtwork(state.coverModel)
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.SpaceBetween) {
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(info.spacing)) {
                    Text(
                        if (controls.hasTrack) state.title else stringResource(Res.string.panel_nothing_playing),
                        style = info.titleStyle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (controls.hasTrack) {
                        Text(state.artists, style = info.artistStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                MiniButton(
                    Lucide.Expand,
                    stringResource(Res.string.player_close_mini_window),
                    ShortcutAction.ToggleMiniPlayer,
                    onClick = onClose,
                )
            }
            MiniTransport(state, controls, onEvent)
            MiniTimeline(state, controls, onEvent)
        }
    }
}

@Composable
private fun MiniArtwork(model: Any?) {
    val art = AppComponents.slot(DesktopSlots.MiniPlayerArtwork)[AppState.Default]
    Box(
        Modifier
            .size(art.size)
            .shadow(art.elevation, art.shape)
            .clip(art.shape)
            .background(art.background),
        contentAlignment = Alignment.Center,
    ) {
        AppIcon(
            Iconsax.IconsaxMusicCircle,
            contentDescription = null,
            tint = art.placeholderTint,
            modifier = Modifier.size(art.placeholderSize),
        )
        AsyncImage(model, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
    }
}

@Composable
private fun MiniTransport(
    state: PlayerUiState,
    controls: PlayerControls,
    onEvent: (PlayerEvent) -> Unit,
) {
    val theme = AppComponents.slot(DesktopSlots.MiniPlayerTransport)[AppState.Default]
    val canSkip = controls.canControlQueue && controls.hasTrack
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(theme.controlSpacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MiniButton(
            Iconsax.IconsaxPrevious,
            stringResource(Res.string.player_previous_content_description),
            ShortcutAction.Previous,
            canSkip,
        ) { onEvent(PlayerEvent.Previous) }
        val pauses = state.isPlaying || state.isBuffering
        val label = stringResource(if (pauses) Res.string.player_pause_content_description else Res.string.player_play_content_description)
        ShortcutTooltip(label, ShortcutAction.PlayPause) {
            MillenniumIconButton(
                onClick = { onEvent(PlayerEvent.TogglePlay) },
                enabled = controls.hasTrack,
                style = MillenniumIconButtonStyle.Primary,
                size = DpSize(theme.playSize, theme.playSize),
            ) {
                AppIcon(
                    if (pauses) Iconsax.IconsaxPause else Iconsax.IconsaxPlay,
                    contentDescription = label,
                    tint = LocalTextStyle.current.color,
                    modifier = Modifier.size(theme.playIconSize),
                )
            }
        }
        MiniButton(
            Iconsax.IconsaxNext,
            stringResource(Res.string.player_next_content_description),
            ShortcutAction.Next,
            canSkip,
        ) { onEvent(PlayerEvent.Next) }
        Box(Modifier.weight(1f))
        val muted = state.volume <= 0f
        MiniButton(
            if (muted) Iconsax.IconsaxVolumeCross else Iconsax.IconsaxVolumeHigh,
            stringResource(if (muted) Res.string.player_unmute_content_description else Res.string.player_mute_content_description),
        ) { onEvent(PlayerEvent.ToggleMute) }
        MillenniumSlider(
            value = state.volume,
            onValueChange = { onEvent(PlayerEvent.SetVolume(it)) },
            label = stringResource(Res.string.player_volume_label),
            touchTargetHeight = theme.controlSize,
            modifier = Modifier.width(theme.volumeWidth),
        )
    }
}

@Composable
private fun MiniTimeline(
    state: PlayerUiState,
    controls: PlayerControls,
    onEvent: (PlayerEvent) -> Unit,
) {
    val theme = AppComponents.slot(DesktopSlots.MiniPlayerTransport)[AppState.Default]
    var dragged by remember { mutableStateOf<Float?>(null) }
    val progress = dragged ?: playbackProgress(state.position, state.seekDuration)
    Row(
        Modifier.fillMaxWidth().height(theme.timelineHeight),
        horizontalArrangement = Arrangement.spacedBy(theme.controlSpacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            formatPlayerTime(dragged?.let { state.seekDuration * it.toDouble() } ?: state.position),
            style = theme.timeStyle,
            maxLines = 1,
        )
        PlayerSeekBar(
            value = progress,
            bufferedProgress = playbackProgress(state.bufferingPosition, state.seekDuration),
            isBuffering = state.isBuffering,
            onValueChange = { dragged = it },
            onValueChangeFinished = {
                // A click changes and finishes before the next composition, so read the state, not `progress`.
                onEvent(PlayerEvent.Seek(dragged ?: progress))
                dragged = null
            },
            enabled = controls.canControlQueue && state.seekDuration > Duration.ZERO,
            label = stringResource(Res.string.player_seek_label),
            modifier = Modifier.weight(1f),
        )
        Text(formatPlayerTime(state.displayDuration), style = theme.timeStyle, maxLines = 1)
    }
}

@Composable
private fun MiniButton(
    icon: ImageVector,
    label: String,
    shortcut: ShortcutAction? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val size = AppComponents.slot(DesktopSlots.MiniPlayerTransport)[AppState.Default].controlSize
    ShortcutTooltip(label, shortcut) {
        MillenniumIconButton(
            onClick = onClick,
            enabled = enabled,
            style = MillenniumIconButtonStyle.Quiet,
            size = DpSize(size, size),
        ) { AppIcon(icon, contentDescription = label) }
    }
}
