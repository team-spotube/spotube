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

package org.spotube.spotube.modules.shell.nowplaying

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.composeunstyled.LocalTextStyle
import com.composeunstyled.Text
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.millennium.theme.MillenniumTheme
import org.spotube.millennium.theme.millenniumSurface
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.LoopState
import org.spotube.spotube.core.audioplayer.crossfade.NowPlayingDisplay
import org.spotube.spotube.core.playback.PlayerControls
import org.spotube.spotube.core.playback.PlayerEvent
import org.spotube.spotube.core.ui.component.CanvasVideo
import org.spotube.spotube.core.ui.misc.LocalReducedMotion
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.NowPlayingSlots
import org.spotube.spotube.core.ui.theming.engine.PlayersSlots
import org.spotube.spotube.modules.shell.PlayerSeekBar
import org.spotube.spotube.modules.shell.PlayerUiState
import org.spotube.spotube.modules.shell.formatPlayerTime
import org.spotube.spotube.modules.shell.playbackProgress
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxMusic
import org.spotube.spotube.resources.iconsax.IconsaxNext
import org.spotube.spotube.resources.iconsax.IconsaxPause
import org.spotube.spotube.resources.iconsax.IconsaxPlay
import org.spotube.spotube.resources.iconsax.IconsaxPrevious
import org.spotube.spotube.resources.iconsax.IconsaxRepeatMusic
import org.spotube.spotube.resources.iconsax.IconsaxRepeateMusic
import org.spotube.spotube.resources.iconsax.IconsaxRepeateOne
import org.spotube.spotube.resources.iconsax.IconsaxShuffle
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.now_playing_artwork
import spotube.composeapp.generated.resources.now_playing_from
import spotube.composeapp.generated.resources.now_playing_from_album
import spotube.composeapp.generated.resources.now_playing_from_playlist
import spotube.composeapp.generated.resources.player_disable_shuffle_content_description
import spotube.composeapp.generated.resources.player_enable_shuffle_content_description
import spotube.composeapp.generated.resources.player_loop_mode_all
import spotube.composeapp.generated.resources.player_loop_mode_none
import spotube.composeapp.generated.resources.player_loop_mode_one
import spotube.composeapp.generated.resources.player_next_content_description
import spotube.composeapp.generated.resources.player_now_playing
import spotube.composeapp.generated.resources.player_pause_content_description
import spotube.composeapp.generated.resources.player_play_content_description
import spotube.composeapp.generated.resources.player_previous_content_description
import spotube.composeapp.generated.resources.player_seek_label
import spotube.composeapp.generated.resources.saved_tracks_title
import kotlin.time.Duration

/** Players report a seek a little late; until then the thumb stays where it was let go. */
private const val SEEK_ECHO_MS = 500L

/** Lets a full-width element reach past its parent on the sides by [start] and [end]. */
internal fun Modifier.overhang(
    start: Dp,
    end: Dp = start,
): Modifier =
    layout { measurable, constraints ->
        val before = start.roundToPx()
        val extra = before + end.roundToPx()
        val placeable = measurable.measure(constraints.offset(horizontal = extra))
        layout((placeable.width - extra).coerceAtLeast(0), placeable.height) { placeable.placeRelative(-before, 0) }
    }

/** The track's picture: its canvas video when there is one, over the cover, over a placeholder. */
@Composable
internal fun NowPlayingArtwork(
    player: PlayerUiState,
    canvasUrl: String?,
    shape: Shape,
    background: Color,
    modifier: Modifier = Modifier,
) {
    val look = AppComponents.slot(NowPlayingSlots.Artwork)[AppState.Default]
    Box(
        modifier =
            modifier
                .aspectRatio(1f)
                .millenniumSurface(background = SolidColor(background), shape = shape, shadowElevation = look.shadowElevation)
                .clip(shape),
        contentAlignment = Alignment.Center,
    ) {
        val cover = player.coverModel
        if (cover == null) {
            AppIcon(
                Iconsax.IconsaxMusic,
                contentDescription = null,
                tint = look.placeholderTint,
                modifier = Modifier.fillMaxSize(look.placeholderFraction),
            )
        } else {
            AsyncImage(
                model = cover,
                contentDescription = stringResource(Res.string.now_playing_artwork, player.title),
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        }
        if (canvasUrl != null && !LocalReducedMotion.current) CanvasVideo(canvasUrl, Modifier.fillMaxSize())
    }
}

/** Where the queue came from, or plain "Now playing". */
@Composable
internal fun PlayingFromLabel(
    source: PlayingFrom?,
    nameStyle: TextStyle,
    textAlign: TextAlign,
    modifier: Modifier = Modifier,
) {
    val labelStyle = AppComponents.slot(NowPlayingSlots.Source)[AppState.Default].labelStyle
    val label =
        when (source) {
            is PlayingFrom.Album -> stringResource(Res.string.now_playing_from_album)
            is PlayingFrom.Playlist -> if (source.name == null) null else stringResource(Res.string.now_playing_from_playlist)
            PlayingFrom.LikedTracks -> stringResource(Res.string.now_playing_from)
            null -> null
        }
    val name =
        when (source) {
            is PlayingFrom.Album -> source.title
            is PlayingFrom.Playlist -> source.name ?: stringResource(Res.string.now_playing_from_playlist)
            PlayingFrom.LikedTracks -> stringResource(Res.string.saved_tracks_title)
            null -> stringResource(Res.string.player_now_playing)
        }
    Column(modifier) {
        if (label != null) {
            Text(label, style = labelStyle, textAlign = textAlign, maxLines = 1, modifier = Modifier.fillMaxWidth())
        }
        Text(
            name,
            style = nameStyle,
            textAlign = textAlign,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** Shuffle, previous, play, next, repeat. */
@Composable
internal fun NowPlayingTransport(
    player: PlayerUiState,
    controls: PlayerControls,
    onEvent: (PlayerEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tints = AppComponents.slot(PlayersSlots.ExpandedPlayerTransport)[AppState.Default]
    val look = AppComponents.slot(NowPlayingSlots.Transport)[AppState.Default]
    val canSkip = controls.canControlQueue && controls.hasTrack
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ToggleButton(active = player.isShuffling, enabled = controls.canControlQueue, onClick = { onEvent(PlayerEvent.ToggleShuffle) }) { size, on ->
            AppIcon(
                Iconsax.IconsaxShuffle,
                contentDescription =
                    stringResource(
                        if (on) {
                            Res.string.player_disable_shuffle_content_description
                        } else {
                            Res.string.player_enable_shuffle_content_description
                        },
                    ),
                size = size,
                tint = if (on) tints.activeTint else tints.inactiveTint,
            )
        }
        MillenniumIconButton(
            onClick = { onEvent(PlayerEvent.Previous) },
            enabled = canSkip,
            style = MillenniumIconButtonStyle.Quiet,
            size = DpSize(look.skipSize, look.skipSize),
        ) {
            AppIcon(
                Iconsax.IconsaxPrevious,
                contentDescription = stringResource(Res.string.player_previous_content_description),
                size = look.skipIconSize,
                tint = look.skipTint,
            )
        }
        PlayPauseButton(player, controls.hasTrack, onEvent, DpSize(look.playSize, look.playSize), look.playShape, tints.playIconSize)
        MillenniumIconButton(
            onClick = { onEvent(PlayerEvent.Next) },
            enabled = canSkip,
            style = MillenniumIconButtonStyle.Quiet,
            size = DpSize(look.skipSize, look.skipSize),
        ) {
            AppIcon(
                Iconsax.IconsaxNext,
                contentDescription = stringResource(Res.string.player_next_content_description),
                size = look.skipIconSize,
                tint = look.skipTint,
            )
        }
        val loop = player.loopState
        ToggleButton(active = loop != LoopState.NONE, enabled = controls.canControlQueue, onClick = { onEvent(PlayerEvent.CycleLoop) }) { size, on ->
            AppIcon(
                imageVector =
                    when (loop) {
                        LoopState.NONE -> Iconsax.IconsaxRepeateMusic
                        LoopState.ONE -> Iconsax.IconsaxRepeateOne
                        LoopState.ALL -> Iconsax.IconsaxRepeatMusic
                    },
                contentDescription =
                    stringResource(
                        when (loop) {
                            LoopState.NONE -> Res.string.player_loop_mode_none
                            LoopState.ONE -> Res.string.player_loop_mode_one
                            LoopState.ALL -> Res.string.player_loop_mode_all
                        },
                    ),
                size = size,
                tint = if (on) tints.activeTint else tints.inactiveTint,
            )
        }
    }
}

/** The one primary control of a player. */
@Composable
internal fun PlayPauseButton(
    player: PlayerUiState,
    enabled: Boolean,
    onEvent: (PlayerEvent) -> Unit,
    size: DpSize,
    shape: Shape,
    iconSize: Dp,
) {
    val showPause = player.isPlaying || player.isBuffering
    MillenniumIconButton(
        onClick = { onEvent(PlayerEvent.TogglePlay) },
        enabled = enabled,
        style = MillenniumIconButtonStyle.Primary,
        shape = shape,
        size = size,
    ) {
        AppIcon(
            if (showPause) Iconsax.IconsaxPause else Iconsax.IconsaxPlay,
            contentDescription =
                stringResource(if (showPause) Res.string.player_pause_content_description else Res.string.player_play_content_description),
            size = iconSize,
            tint = LocalTextStyle.current.color,
        )
    }
}

@Composable
private fun ToggleButton(
    active: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    icon: @Composable (size: Dp, active: Boolean) -> Unit,
) {
    val look = AppComponents.slot(NowPlayingSlots.Toggle)[if (active) AppState.Selected else AppState.Default]
    MillenniumIconButton(
        onClick = onClick,
        enabled = enabled,
        style = MillenniumIconButtonStyle.Quiet,
        background = look.background,
        shape = look.shape,
        size = DpSize(look.size, look.size),
    ) { icon(look.iconSize, active) }
}

/** Where playback is, as the timeline shows it. */
internal data class PlayerTimeline(
    val position: Duration = Duration.ZERO,
    val buffered: Duration = Duration.ZERO,
    /** Zero while unknown: nothing to seek in yet. */
    val duration: Duration = Duration.ZERO,
    val displayDuration: Duration = Duration.ZERO,
    val isBuffering: Boolean = false,
)

/** The live timeline; collects the position itself so its ticks redraw nothing else. */
@Composable
internal fun NowPlayingTimeline(
    player: PlayerUiState,
    canSeek: Boolean,
    onEvent: (PlayerEvent) -> Unit,
    audioPlayer: AudioPlayerInterface = koinInject(),
    nowPlaying: NowPlayingDisplay = koinInject(),
) {
    val position by nowPlaying.position.collectAsStateWithLifecycle()
    val buffered by audioPlayer.bufferingPositionFlow.collectAsStateWithLifecycle()
    PlayerTimelineContent(PlayerTimeline(position, buffered, player.seekDuration, player.displayDuration, player.isBuffering), canSeek, onEvent)
}

@Composable
internal fun PlayerTimelineContent(
    timeline: PlayerTimeline,
    canSeek: Boolean,
    onEvent: (PlayerEvent) -> Unit,
) {
    val look = AppComponents.slot(PlayersSlots.ExpandedPlayerTransport)[AppState.Default]
    var dragged by remember { mutableStateOf<Float?>(null) }
    var released by remember { mutableStateOf(false) }
    LaunchedEffect(released, dragged) {
        if (released) {
            delay(SEEK_ECHO_MS)
            released = false
            dragged = null
        }
    }
    val progress = dragged ?: playbackProgress(timeline.position, timeline.duration)
    val shownPosition = dragged?.let { timeline.duration * it.toDouble() } ?: timeline.position
    PlayerSeekBar(
        value = progress,
        bufferedProgress = playbackProgress(timeline.buffered, timeline.duration),
        isBuffering = timeline.isBuffering,
        onValueChange = {
            released = false
            dragged = it
        },
        onValueChangeFinished = {
            dragged?.let { onEvent(PlayerEvent.Seek(it)) }
            released = true
        },
        enabled = canSeek && timeline.duration > Duration.ZERO,
        label = stringResource(Res.string.player_seek_label),
        // The track, not the room its thumb needs, lines up with the times.
        modifier = Modifier.fillMaxWidth().overhang(MillenniumTheme.sliderTheme.states.default.thumbSize / 2),
    )
    Row(
        modifier = Modifier.fillMaxWidth().padding(look.timePadding),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(formatPlayerTime(shownPosition), style = look.timeStyle)
        Text(formatPlayerTime(timeline.displayDuration), style = look.timeStyle)
    }
}
