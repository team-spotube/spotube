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

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.PictureInPicture2
import com.composeunstyled.AnchorAlignment
import com.composeunstyled.AnchorSide
import com.composeunstyled.LocalTextStyle
import com.composeunstyled.Text
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import org.spotube.millennium.composables.MillenniumDropdownMenu
import org.spotube.millennium.composables.MillenniumDropdownMenuContent
import org.spotube.millennium.composables.MillenniumDropdownMenuItem
import org.spotube.millennium.composables.MillenniumDropdownMenuItemIcon
import org.spotube.millennium.composables.MillenniumDropdownMenuSeparator
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.millennium.composables.MillenniumSeparator
import org.spotube.millennium.composables.MillenniumSlider
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.LoopState
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.crossfade.NowPlayingDisplay
import org.spotube.spotube.core.playback.PlayerController
import org.spotube.spotube.core.playback.PlayerControls
import org.spotube.spotube.core.playback.PlayerEvent
import org.spotube.spotube.core.shortcuts.ShortcutAction
import org.spotube.spotube.core.shortcuts.ShortcutTooltip
import org.spotube.spotube.core.ui.component.AdaptiveMenuItem
import org.spotube.spotube.core.ui.component.TrackOptionsAction
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.appBackground
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.DesktopSlots
import org.spotube.spotube.core.ui.theming.engine.PlayersSlots
import org.spotube.spotube.modules.shell.desktop.DesktopShellState
import org.spotube.spotube.modules.shell.desktop.DesktopShellUiState
import org.spotube.spotube.modules.shell.desktop.SidePanelTab
import org.spotube.spotube.modules.shell.desktop.collectAppState
import org.spotube.spotube.modules.shell.output.AudioOutputButton
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.Iconsax3DotsMore
import org.spotube.spotube.resources.iconsax.IconsaxArrowDown4
import org.spotube.spotube.resources.iconsax.IconsaxArrowSquareUp
import org.spotube.spotube.resources.iconsax.IconsaxCd
import org.spotube.spotube.resources.iconsax.IconsaxDirectboxReceive
import org.spotube.spotube.resources.iconsax.IconsaxInformation
import org.spotube.spotube.resources.iconsax.IconsaxMoon
import org.spotube.spotube.resources.iconsax.IconsaxMusicCircle
import org.spotube.spotube.resources.iconsax.IconsaxMusicFilter
import org.spotube.spotube.resources.iconsax.IconsaxMusicPlaylist
import org.spotube.spotube.resources.iconsax.IconsaxNext
import org.spotube.spotube.resources.iconsax.IconsaxPause
import org.spotube.spotube.resources.iconsax.IconsaxPlay
import org.spotube.spotube.resources.iconsax.IconsaxPrevious
import org.spotube.spotube.resources.iconsax.IconsaxRepeatMusic
import org.spotube.spotube.resources.iconsax.IconsaxRepeateMusic
import org.spotube.spotube.resources.iconsax.IconsaxRepeateOne
import org.spotube.spotube.resources.iconsax.IconsaxShare
import org.spotube.spotube.resources.iconsax.IconsaxShuffle
import org.spotube.spotube.resources.iconsax.IconsaxTextalignLeft
import org.spotube.spotube.resources.iconsax.IconsaxVerticalSetting
import org.spotube.spotube.resources.iconsax.IconsaxVolumeCross
import org.spotube.spotube.resources.iconsax.IconsaxVolumeHigh
import org.spotube.spotube.resources.iconsax.IconsaxVolumeLow
import org.spotube.spotube.resources.iconsax.SwapHorizontal2
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.panel_nothing_playing
import spotube.composeapp.generated.resources.player_alternative_source
import spotube.composeapp.generated.resources.player_audio_output_content_description
import spotube.composeapp.generated.resources.player_close_now_playing
import spotube.composeapp.generated.resources.player_disable_shuffle_content_description
import spotube.composeapp.generated.resources.player_enable_shuffle_content_description
import spotube.composeapp.generated.resources.player_equalizer
import spotube.composeapp.generated.resources.player_go_to_album
import spotube.composeapp.generated.resources.player_loop_mode_all
import spotube.composeapp.generated.resources.player_loop_mode_none
import spotube.composeapp.generated.resources.player_loop_mode_one
import spotube.composeapp.generated.resources.player_lyrics
import spotube.composeapp.generated.resources.player_more_options_content_description
import spotube.composeapp.generated.resources.player_mute_content_description
import spotube.composeapp.generated.resources.player_next_content_description
import spotube.composeapp.generated.resources.player_open_mini_window
import spotube.composeapp.generated.resources.player_open_now_playing
import spotube.composeapp.generated.resources.player_pause_content_description
import spotube.composeapp.generated.resources.player_play_content_description
import spotube.composeapp.generated.resources.player_previous_content_description
import spotube.composeapp.generated.resources.player_seek_label
import spotube.composeapp.generated.resources.player_sleep_timer
import spotube.composeapp.generated.resources.player_track_details
import spotube.composeapp.generated.resources.player_unmute_content_description
import spotube.composeapp.generated.resources.player_volume_label
import spotube.composeapp.generated.resources.queue_title
import spotube.composeapp.generated.resources.track_options_add_to_playlist
import spotube.composeapp.generated.resources.track_options_download
import spotube.composeapp.generated.resources.track_options_share
import spotube.composeapp.generated.resources.track_options_start_radio
import kotlin.time.Duration

/** The player bar of sidebar layouts: what is playing, the transport, and the panels and volume. */
@Composable
fun AppLargePlayer(
    modifier: Modifier = Modifier,
    shell: DesktopShellState = koinInject(),
    controller: PlayerController = koinInject(),
    audioPlayer: AudioPlayerInterface = koinInject(),
    audioPlayerQueue: AudioPlayerQueue = koinInject(),
    playerOptionsViewModel: PlayerOptionsViewModel = koinViewModel(),
) {
    val state = rememberPlayerUiState(audioPlayer, audioPlayerQueue, observePosition = false)
    val controls by controller.controls.collectAsStateWithLifecycle()
    val shellState by shell.uiState.collectAsStateWithLifecycle()
    val options by playerOptionsViewModel.uiState.collectAsStateWithLifecycle()

    PlayerOptionDialogs(viewModel = playerOptionsViewModel)

    LargePlayerBar(
        state = state,
        controls = controls,
        shell = shellState,
        onEvent = controller::onEvent,
        onToggleNowPlaying = { shell.toggleNowPlaying() },
        onTogglePanel = { shell.togglePanel(it) },
        timeline = {
            LargePlayerTimeline(audioPlayer, state.seekDuration, state.displayDuration, controls, controller::onEvent)
        },
        heart = { PlayerHeartButton() },
        output = { AudioOutputButton(side = AnchorSide.Top, alignment = AnchorAlignment.End) },
        menu = {
            LargePlayerMenu(
                expanded = options.isMoreOptionsMenuOpen,
                onExpandedChange = {
                    if (it) playerOptionsViewModel.showMoreOptionsMenu() else playerOptionsViewModel.dismissMoreOptionsMenu()
                },
                items =
                    largePlayerMenuItems(
                        controls = controls,
                        onEvent = controller::onEvent,
                        onAlternativeSource = shell::chooseSource,
                        onSleepTimer = playerOptionsViewModel::showSleepTimerDialog,
                        onEqualizer = playerOptionsViewModel::showEqualizer,
                        onDetails = playerOptionsViewModel::showTrackDetails,
                        onMiniPlayer = if (shell.miniPlayerSupported) shell::toggleMiniPlayer else null,
                    ),
            )
        },
        modifier = modifier,
    )
}

@Composable
internal fun LargePlayerBar(
    state: PlayerUiState,
    controls: PlayerControls,
    shell: DesktopShellUiState,
    onEvent: (PlayerEvent) -> Unit,
    onToggleNowPlaying: () -> Unit,
    onTogglePanel: (SidePanelTab) -> Unit,
    timeline: @Composable () -> Unit,
    heart: @Composable () -> Unit,
    output: @Composable () -> Unit,
    menu: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val root = AppComponents.slot(PlayersSlots.LargePlayerRoot)[AppState.Default]
    val layout = AppComponents.slot(DesktopSlots.LargePlayerControls)[AppState.Default]

    Column(modifier.windowInsetsPadding(WindowInsets.navigationBars)) {
        MillenniumSeparator(modifier = Modifier.fillMaxWidth())
        // A translucent tint (not near-opaque) so the blurred art behind still reads through, and
        // the material's watery caustics sit on top of it.
        val blurStyle =
            remember(root.blurRadius, root.tint) {
                HazeBlurStyle {
                    blurRadius(root.blurRadius)
                    colorEffects(listOf(HazeColorEffect.tint(root.tint)))
                }
            }
        Box(Modifier.fillMaxWidth()) {
            // The dock is laid out below the page, so its backdrop only needs the app
            // background. Capturing the sibling page kept a second record of the whole viewport.
            Box(
                Modifier
                    .matchParentSize()
                    .hazeBlur(
                        input = HazeInput.Content,
                        style = blurStyle,
                        // Broad, tinted blur does not need a near-full-resolution capture.
                        performanceMode = if (root.blurRadius >= 16.dp) HazePerformanceMode.Performance else null,
                    ).appBackground(),
            )
            BoxWithConstraints(Modifier.fillMaxWidth().padding(root.contentPadding)) {
                // Equal sides keep the transport in the middle of the window for as long as there is room.
                val sideWidth = (maxWidth - layout.columnSpacing * 2) / (2 + layout.centerWeight)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(layout.columnSpacing),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        NowPlayingInfo(state, controls, shell.nowPlayingOpen, onEvent, onToggleNowPlaying, heart)
                    }
                    Box(Modifier.weight(layout.centerWeight), contentAlignment = Alignment.Center) {
                        Column(Modifier.widthIn(max = layout.centerMaxWidth), horizontalAlignment = Alignment.CenterHorizontally) {
                            TransportRow(state, controls, onEvent)
                            timeline()
                        }
                    }
                    Row(
                        Modifier.width(max(sideWidth, layout.actionsMinWidth)),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PanelButton(
                            Iconsax.IconsaxTextalignLeft,
                            stringResource(Res.string.player_lyrics),
                            ShortcutAction.OpenLyrics,
                            selected = shell.isShowing(SidePanelTab.Lyrics) && !shell.nowPlayingOpen,
                            onClick = { onTogglePanel(SidePanelTab.Lyrics) },
                        )
                        PanelButton(
                            Iconsax.IconsaxMusicFilter,
                            stringResource(Res.string.queue_title),
                            ShortcutAction.ToggleQueue,
                            selected = shell.isShowing(SidePanelTab.Queue) && !shell.nowPlayingOpen,
                            onClick = { onTogglePanel(SidePanelTab.Queue) },
                        )
                        ShortcutTooltip(stringResource(Res.string.player_audio_output_content_description), anchor = output)
                        VolumeControl(state.volume, onEvent)
                        menu()
                    }
                }
            }
        }
    }
}

@Composable
private fun RowScope.NowPlayingInfo(
    state: PlayerUiState,
    controls: PlayerControls,
    nowPlayingOpen: Boolean,
    onEvent: (PlayerEvent) -> Unit,
    onToggleNowPlaying: () -> Unit,
    heart: @Composable () -> Unit,
) {
    val art = AppComponents.slot(PlayersSlots.LargePlayerArtwork)[AppState.Default]
    val info = AppComponents.slot(PlayersSlots.LargePlayerInfo)[AppState.Default]
    val interaction = remember { MutableInteractionSource() }
    val hint = AppComponents.slot(DesktopSlots.LargePlayerArtworkHint)[interaction.collectAppState()]
    val hintAlpha by animateFloatAsState(hint.alpha, tween(hint.transitionMillis))
    val label = stringResource(if (nowPlayingOpen) Res.string.player_close_now_playing else Res.string.player_open_now_playing)

    ShortcutTooltip(label, ShortcutAction.ToggleNowPlaying) {
        Box(
            Modifier
                .size(art.size)
                .clip(art.shape)
                .background(art.background)
                .hoverable(interaction)
                .clickable(interaction, indication = null, enabled = controls.hasTrack, role = Role.Button, onClick = onToggleNowPlaying)
                .then(if (controls.hasTrack) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
                .semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) {
            AppIcon(
                Iconsax.IconsaxMusicCircle,
                contentDescription = null,
                tint = hint.placeholderTint,
                modifier = Modifier.size(hint.placeholderSize),
            )
            AsyncImage(
                model = state.coverModel,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
            if (controls.hasTrack) {
                Box(
                    Modifier.fillMaxSize().graphicsLayer { alpha = hintAlpha }.background(hint.scrim),
                    contentAlignment = Alignment.Center,
                ) {
                    AppIcon(
                        if (nowPlayingOpen) Iconsax.IconsaxArrowDown4 else Iconsax.IconsaxArrowSquareUp,
                        contentDescription = null,
                        tint = hint.iconTint,
                        modifier = Modifier.size(hint.iconSize),
                    )
                }
            }
        }
    }
    Column(Modifier.weight(1f, fill = false).padding(start = art.spacing, end = info.heartSpacing)) {
        if (!controls.hasTrack) {
            Text(
                stringResource(Res.string.panel_nothing_playing),
                style = info.artistStyle,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            return@Column
        }
        Text(state.title, style = info.titleStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
        PlayerArtistsText(
            artists = state.artistList,
            onArtistClick = { onEvent(PlayerEvent.OpenArtist(it)) },
            style = info.artistStyle,
            color = info.artistStyle.color,
        )
    }
    // On-device tracks can't be liked.
    if (controls.track != null) heart()
}

@Composable
private fun TransportRow(
    state: PlayerUiState,
    controls: PlayerControls,
    onEvent: (PlayerEvent) -> Unit,
) {
    val transport = AppComponents.slot(PlayersSlots.LargePlayerTransport)[AppState.Default]
    val layout = AppComponents.slot(DesktopSlots.LargePlayerControls)[AppState.Default]
    val enabled = controls.canControlQueue && controls.hasTrack
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(layout.controlSpacing),
    ) {
        TransportButton(
            Iconsax.IconsaxShuffle,
            stringResource(if (state.isShuffling) Res.string.player_disable_shuffle_content_description else Res.string.player_enable_shuffle_content_description),
            ShortcutAction.ToggleShuffle,
            enabled,
            tint = if (state.isShuffling) transport.activeTint else transport.inactiveTint,
            onClick = { onEvent(PlayerEvent.ToggleShuffle) },
        )
        TransportButton(
            Iconsax.IconsaxPrevious,
            stringResource(Res.string.player_previous_content_description),
            ShortcutAction.Previous,
            enabled,
            onClick = { onEvent(PlayerEvent.Previous) },
        )
        val pauses = state.isPlaying || state.isBuffering
        val playLabel = stringResource(if (pauses) Res.string.player_pause_content_description else Res.string.player_play_content_description)
        ShortcutTooltip(playLabel, ShortcutAction.PlayPause) {
            MillenniumIconButton(
                onClick = { onEvent(PlayerEvent.TogglePlay) },
                enabled = controls.hasTrack,
                style = MillenniumIconButtonStyle.Primary,
                modifier = Modifier.size(layout.playSize),
            ) {
                AppIcon(
                    if (pauses) Iconsax.IconsaxPause else Iconsax.IconsaxPlay,
                    contentDescription = playLabel,
                    tint = LocalTextStyle.current.color,
                    modifier = Modifier.size(layout.playIconSize),
                )
            }
        }
        TransportButton(
            Iconsax.IconsaxNext,
            stringResource(Res.string.player_next_content_description),
            ShortcutAction.Next,
            enabled,
            onClick = { onEvent(PlayerEvent.Next) },
        )
        TransportButton(
            when (state.loopState) {
                LoopState.NONE -> Iconsax.IconsaxRepeateMusic
                LoopState.ONE -> Iconsax.IconsaxRepeateOne
                LoopState.ALL -> Iconsax.IconsaxRepeatMusic
            },
            stringResource(
                when (state.loopState) {
                    LoopState.NONE -> Res.string.player_loop_mode_none
                    LoopState.ONE -> Res.string.player_loop_mode_one
                    LoopState.ALL -> Res.string.player_loop_mode_all
                },
            ),
            ShortcutAction.ToggleLoop,
            enabled,
            tint = if (state.loopState == LoopState.NONE) transport.inactiveTint else transport.activeTint,
            onClick = { onEvent(PlayerEvent.CycleLoop) },
        )
    }
}

@Composable
private fun TransportButton(
    icon: ImageVector,
    label: String,
    shortcut: ShortcutAction,
    enabled: Boolean,
    tint: Color? = null,
    onClick: () -> Unit,
) {
    ShortcutTooltip(label, shortcut) {
        MillenniumIconButton(onClick = onClick, enabled = enabled, style = MillenniumIconButtonStyle.Quiet) {
            if (tint == null) AppIcon(icon, contentDescription = label) else AppIcon(icon, contentDescription = label, tint = tint)
        }
    }
}

@Composable
private fun PanelButton(
    icon: ImageVector,
    label: String,
    shortcut: ShortcutAction,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val theme = AppComponents.slot(DesktopSlots.LargePlayerControls)[if (selected) AppState.Selected else AppState.Default]
    ShortcutTooltip(label, shortcut) {
        MillenniumIconButton(
            onClick = onClick,
            style = MillenniumIconButtonStyle.Quiet,
            background = theme.actionBackground,
            modifier = Modifier.semantics { this.selected = selected },
        ) {
            AppIcon(icon, contentDescription = label, tint = theme.actionTint)
        }
    }
}

@Composable
private fun RowScope.VolumeControl(
    volume: Float,
    onEvent: (PlayerEvent) -> Unit,
) {
    val transport = AppComponents.slot(PlayersSlots.LargePlayerTransport)[AppState.Default]
    val layout = AppComponents.slot(DesktopSlots.LargePlayerControls)[AppState.Default]
    val label = stringResource(if (volume <= 0f) Res.string.player_unmute_content_description else Res.string.player_mute_content_description)
    ShortcutTooltip(label) {
        MillenniumIconButton(style = MillenniumIconButtonStyle.Quiet, onClick = { onEvent(PlayerEvent.ToggleMute) }) {
            AppIcon(
                when {
                    volume <= 0f -> Iconsax.IconsaxVolumeCross
                    volume < 0.5f -> Iconsax.IconsaxVolumeLow
                    else -> Iconsax.IconsaxVolumeHigh
                },
                contentDescription = label,
            )
        }
    }
    MillenniumSlider(
        value = volume,
        onValueChange = { onEvent(PlayerEvent.SetVolume(it)) },
        label = stringResource(Res.string.player_volume_label),
        // Gives way first when the bar gets narrow.
        modifier = Modifier.weight(1f, fill = false).width(layout.volumeRowWidth * transport.volumeWidthFraction),
    )
}

/** Longer than the shared menus, so that nothing in it has to be scrolled to in an ordinary window. */
@Composable
internal fun LargePlayerMenu(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    items: List<AdaptiveMenuItem>,
) {
    val label = stringResource(Res.string.player_more_options_content_description)
    val theme = AppComponents.slot(DesktopSlots.LargePlayerControls)[AppState.Default]
    MillenniumDropdownMenu(
        expanded = expanded,
        onExpandedChange = onExpandedChange,
        side = AnchorSide.Top,
        alignment = AnchorAlignment.End,
        minimumWidth = theme.menuWidth,
        width = theme.menuWidth,
        anchor = {
            ShortcutTooltip(label) {
                MillenniumIconButton(style = MillenniumIconButtonStyle.Quiet, onClick = { onExpandedChange(true) }) {
                    AppIcon(Iconsax.Iconsax3DotsMore, contentDescription = label)
                }
            }
        },
    ) {
        MillenniumDropdownMenuContent(maximumHeight = theme.menuMaxHeight) {
            items.forEach { item ->
                if (item.dividerBefore) MillenniumDropdownMenuSeparator()
                MillenniumDropdownMenuItem(
                    onClick = item.onClick,
                    leading = item.icon?.let { icon -> { MillenniumDropdownMenuItemIcon(icon) } },
                ) { Text(item.label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}

/** Only what works for the shown track: on-device files have no source, radio, share link or details. */
@Composable
internal fun largePlayerMenuItems(
    controls: PlayerControls,
    onEvent: (PlayerEvent) -> Unit,
    onAlternativeSource: () -> Unit,
    onSleepTimer: () -> Unit,
    onEqualizer: () -> Unit,
    onDetails: () -> Unit,
    onMiniPlayer: (() -> Unit)?,
): List<AdaptiveMenuItem> =
    buildList {
        val track = controls.track

        fun trackAction(action: TrackOptionsAction) = { onEvent(PlayerEvent.Track(action)) }
        if (track != null) {
            add(AdaptiveMenuItem(Iconsax.IconsaxMusicPlaylist, stringResource(Res.string.track_options_add_to_playlist), trackAction(TrackOptionsAction.AddToPlaylist)))
            add(AdaptiveMenuItem(Iconsax.IconsaxDirectboxReceive, stringResource(Res.string.track_options_download), trackAction(TrackOptionsAction.Download)))
            if (controls.canControlQueue) {
                add(AdaptiveMenuItem(Iconsax.IconsaxMusicCircle, stringResource(Res.string.track_options_start_radio), trackAction(TrackOptionsAction.StartRadio)))
            }
            add(AdaptiveMenuItem(Iconsax.SwapHorizontal2, stringResource(Res.string.player_alternative_source), onAlternativeSource))
        }
        if (controls.canOpenAlbum) {
            add(
                AdaptiveMenuItem(
                    Iconsax.IconsaxCd,
                    stringResource(Res.string.player_go_to_album),
                    onClick = { onEvent(PlayerEvent.OpenAlbum) },
                    dividerBefore = isNotEmpty(),
                ),
            )
        }
        if (track != null) {
            if (!track.externalUri.isNullOrBlank()) {
                add(AdaptiveMenuItem(Iconsax.IconsaxShare, stringResource(Res.string.track_options_share), trackAction(TrackOptionsAction.Share)))
            }
            add(AdaptiveMenuItem(Iconsax.IconsaxInformation, stringResource(Res.string.player_track_details), onDetails))
        }
        add(AdaptiveMenuItem(Iconsax.IconsaxMoon, stringResource(Res.string.player_sleep_timer), onSleepTimer, dividerBefore = isNotEmpty()))
        add(AdaptiveMenuItem(Iconsax.IconsaxVerticalSetting, stringResource(Res.string.player_equalizer), onEqualizer))
        if (onMiniPlayer != null) {
            add(AdaptiveMenuItem(Lucide.PictureInPicture2, stringResource(Res.string.player_open_mini_window), onMiniPlayer))
        }
    }

@Composable
private fun LargePlayerTimeline(
    audioPlayer: AudioPlayerInterface,
    seekDuration: Duration,
    displayDuration: Duration,
    controls: PlayerControls,
    onEvent: (PlayerEvent) -> Unit,
    nowPlaying: NowPlayingDisplay = koinInject(),
) {
    // Position ticks should invalidate the timeline, not the artwork and transport controls.
    val position by nowPlaying.position.collectAsStateWithLifecycle()
    val bufferingPosition by audioPlayer.bufferingPositionFlow.collectAsStateWithLifecycle()
    val playerState by audioPlayer.playerStateFlow.collectAsStateWithLifecycle()
    LargePlayerTimelineRow(
        position,
        bufferingPosition,
        seekDuration,
        displayDuration,
        isBuffering = playerState == PlayerState.BUFFERING,
        enabled = controls.canControlQueue,
        onSeek = { onEvent(PlayerEvent.Seek(it)) },
    )
}

@Composable
internal fun LargePlayerTimelineRow(
    position: Duration,
    bufferingPosition: Duration,
    seekDuration: Duration,
    displayDuration: Duration,
    isBuffering: Boolean,
    enabled: Boolean,
    onSeek: (Float) -> Unit,
) {
    val timeStyle = AppComponents.slot(PlayersSlots.LargePlayerTransport)[AppState.Default].timeStyle
    val layout = AppComponents.slot(DesktopSlots.LargePlayerControls)[AppState.Default]
    var dragged by remember { mutableStateOf<Float?>(null) }
    val progress = dragged ?: playbackProgress(position, seekDuration)
    Row(
        Modifier.fillMaxWidth().height(layout.timelineHeight),
        horizontalArrangement = Arrangement.spacedBy(layout.timelineSpacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // While dragging, the time the track would jump to.
        Text(formatPlayerTime(dragged?.let { seekDuration * it.toDouble() } ?: position), style = timeStyle, maxLines = 1)
        PlayerSeekBar(
            value = progress,
            bufferedProgress = playbackProgress(bufferingPosition, seekDuration),
            isBuffering = isBuffering,
            onValueChange = { dragged = it },
            onValueChangeFinished = {
                onSeek(progress)
                dragged = null
            },
            enabled = enabled && seekDuration > Duration.ZERO,
            label = stringResource(Res.string.player_seek_label),
            modifier = Modifier.weight(1f),
        )
        Text(formatPlayerTime(displayDuration), style = timeStyle, maxLines = 1)
    }
}
