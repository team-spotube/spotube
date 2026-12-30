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


import org.spotube.millennium.composables.MillenniumDropdownMenuItem
import org.spotube.spotube.resources.iconsax.IconsaxCd
import org.spotube.spotube.resources.iconsax.IconsaxMoon
import org.spotube.spotube.resources.iconsax.IconsaxVerticalSetting
import org.spotube.spotube.resources.iconsax.IconsaxInformation
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.composeunstyled.AnchorAlignment
import com.composeunstyled.AnchorSide
import com.composeunstyled.Text
import com.composeunstyled.LocalTextStyle
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.LoopState
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.jam.JamRole
import org.spotube.spotube.core.jam.JamRoomService
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.PlayersSlots
import org.spotube.spotube.modules.downloads.DownloadProgressIcon
import org.spotube.spotube.modules.downloads.DownloadsViewModel
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.Iconsax3DotsMore
import org.spotube.spotube.resources.iconsax.IconsaxDirectboxReceive
import org.spotube.spotube.resources.iconsax.IconsaxMusic
import org.spotube.spotube.resources.iconsax.IconsaxMusicFilter
import org.spotube.spotube.resources.iconsax.IconsaxNext
import org.spotube.spotube.resources.iconsax.IconsaxPause
import org.spotube.spotube.resources.iconsax.IconsaxPlay
import org.spotube.spotube.resources.iconsax.IconsaxPrevious
import org.spotube.spotube.resources.iconsax.IconsaxRepeatMusic
import org.spotube.spotube.resources.iconsax.IconsaxRepeateMusic
import org.spotube.spotube.resources.iconsax.IconsaxRepeateOne
import org.spotube.spotube.resources.iconsax.IconsaxShuffle
import org.spotube.spotube.resources.iconsax.IconsaxVolumeCross
import org.spotube.spotube.resources.iconsax.IconsaxVolumeHigh
import org.spotube.spotube.resources.iconsax.IconsaxVolumeLow
import org.spotube.spotube.resources.iconsax.SwapHorizontal2
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import compose.icons.FeatherIcons
import compose.icons.feathericons.Maximize2
import org.spotube.millennium.composables.MillenniumDropdownMenu
import org.spotube.spotube.core.ui.component.AmbientArtworkBackdrop
import org.spotube.spotube.core.ui.component.ModernPlayButton
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.core.ui.theming.appBackground
import org.spotube.spotube.core.audioplayer.crossfade.NowPlayingDisplay
import org.spotube.spotube.modules.shell.output.AudioOutputButton
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.millennium.composables.MillenniumSeparator
import org.spotube.millennium.composables.MillenniumTooltip
import org.spotube.millennium.theme.MillenniumTheme
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.player_fullscreen
import spotube.composeapp.generated.resources.player_go_to_album
import spotube.composeapp.generated.resources.player_nothing_playing
import spotube.composeapp.generated.resources.player_sleep_timer
import spotube.composeapp.generated.resources.player_equalizer
import spotube.composeapp.generated.resources.player_track_details
import kotlin.time.Duration
import spotube.composeapp.generated.resources.player_alternative_source_content_description
import spotube.composeapp.generated.resources.player_disable_shuffle_content_description
import spotube.composeapp.generated.resources.player_download
import spotube.composeapp.generated.resources.player_enable_shuffle_content_description
import spotube.composeapp.generated.resources.player_loop_mode_all
import spotube.composeapp.generated.resources.player_loop_mode_none
import spotube.composeapp.generated.resources.player_loop_mode_one
import spotube.composeapp.generated.resources.player_lyrics
import spotube.composeapp.generated.resources.player_more_options_content_description
import spotube.composeapp.generated.resources.player_mute_content_description
import spotube.composeapp.generated.resources.player_next_content_description
import spotube.composeapp.generated.resources.player_pause_content_description
import spotube.composeapp.generated.resources.player_play_or_pause_content_description
import spotube.composeapp.generated.resources.player_previous_content_description
import spotube.composeapp.generated.resources.player_seek_label
import spotube.composeapp.generated.resources.player_unmute_content_description
import spotube.composeapp.generated.resources.player_volume_label
import spotube.composeapp.generated.resources.queue_title

// The main player on large screens shown at the bottom of the screen permanently. It should be
// below the sidebar. And should be similarly give a floating vibe with a translucent background
// just like the AppBottombar.
// 
// On the left it contains the album art, song title, artists and like btn grouped together
// On the center it contains the playback controls and the progress bar
// On the right it contains the queue btn, download button btn, alternative track source button
// and three dots for options grouped together and below these buttons the volume slider will be shown
@Composable
fun AppLargePlayer(
    modifier: Modifier = Modifier,
    onQueue: () -> Unit = {},
    onAlternativeSource: () -> Unit = {},
    onMoreOptions: () -> Unit = {},
    onLyrics: () -> Unit = {},
    onFullscreen: () -> Unit = {},
    audioPlayer: AudioPlayerInterface = koinInject(),
    audioPlayerQueue: AudioPlayerQueue = koinInject(),
    downloadsViewModel: DownloadsViewModel = koinViewModel(),
    playerOptionsViewModel: PlayerOptionsViewModel = koinViewModel()
) {
    val playerUiState = rememberPlayerUiState(audioPlayer, audioPlayerQueue, observePosition = false)
    val jamRoomService: JamRoomService = koinInject()
    val isJamGuest by jamRoomService.role
        .map { it == JamRole.Guest }
        .collectAsStateWithLifecycle(initialValue = false)
    val scope = rememberCoroutineScope()
    // What the player shows: during a crossfade's first half, still the outgoing track.
    val currentEntry = playerUiState.currentQueueEntry
    val currentTrack = (currentEntry as? QueueEntry.StreamingTrack)?.track
    val playerOptionsUiState by playerOptionsViewModel.uiState.collectAsStateWithLifecycle()
    val navigationCommands: NavigationCommands = koinInject()
    var lastNonZeroVolume by remember { mutableFloatStateOf(if (playerUiState.volume > 0f) playerUiState.volume else 0.6f) }
    val coverModel = playerUiState.coverModel

    PlayerOptionDialogs(viewModel = playerOptionsViewModel)

    LaunchedEffect(playerUiState.volume) {
        if (playerUiState.volume > 0f) {
            lastNonZeroVolume = playerUiState.volume
        }
    }

    fun onPlayPause() {
        scope.launch {
            if (playerUiState.isPlaying || playerUiState.isBuffering) {
                audioPlayer.pause()
            } else {
                audioPlayer.play()
            }
        }
    }

    fun onSkipPrevious() {
        if (isJamGuest) return
        scope.launch { audioPlayer.skipToPrevious() }
    }

    fun onSkipNext() {
        if (isJamGuest) return
        scope.launch { audioPlayer.skipToNext() }
    }

    fun onShuffleToggle() {
        if (isJamGuest) return
        scope.launch { audioPlayer.shuffle(!playerUiState.isShuffling) }
    }

    fun onLoopToggle() {
        if (isJamGuest) return
        scope.launch { audioPlayer.loop(playerUiState.loopState.next()) }
    }

    // A translucent tint (not near-opaque) so the blurred art behind still reads through, and
    // the material's watery caustics sit on top of it.
    val root = AppComponents.slot(PlayersSlots.LargePlayerRoot)[AppState.Default]
    val art = AppComponents.slot(PlayersSlots.LargePlayerArtwork)[AppState.Default]
    val info = AppComponents.slot(PlayersSlots.LargePlayerInfo)[AppState.Default]
    val transport = AppComponents.slot(PlayersSlots.LargePlayerTransport)[AppState.Default]
    val surfaceTint = root.tint

    Column(
        modifier = modifier
            .windowInsetsPadding(WindowInsets.navigationBars)
    ) {
        MillenniumSeparator(modifier = Modifier.fillMaxWidth())
        val playerBlurStyle = remember(root.blurRadius, surfaceTint) {
            HazeBlurStyle {
                blurRadius(root.blurRadius)
                colorEffects(listOf(HazeColorEffect.tint(surfaceTint)))
            }
        }
        val colors = MillenniumTheme.colors
        Box(
            Modifier
                .fillMaxWidth()
                .background(colors.surface)
        ) {
            // The dock is laid out below the page, so its backdrop only needs the app
            // background. Capturing the sibling page kept a second record of the whole viewport.
            Box(Modifier.matchParentSize()
                .hazeBlur(
                    input = HazeInput.Content,
                    style = playerBlurStyle,
                    // Broad, tinted blur does not need a near-full-resolution capture.
                    performanceMode = if (root.blurRadius >= 16.dp) HazePerformanceMode.Performance else null,
                )
                .appBackground())
            if (coverModel != null) {
                AmbientArtworkBackdrop(
                    model = coverModel,
                    baseColor = colors.surface,
                    blurRadius = 48.dp,
                    intensity = 0.50f,
                    topScrimAlpha = 0.78f,
                    midScrimAlpha = 0.88f,
                    bottomScrimAlpha = 0.94f,
                    modifier = Modifier.matchParentSize()
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Left: artwork, track title/artists, and clean heart button
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val artShape = RoundedCornerShape(8.dp)
                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .shadow(elevation = 6.dp, shape = artShape, clip = false)
                            .clip(artShape)
                            .background(art.background)
                            .border(1.dp, colors.border.copy(alpha = 0.45f), artShape)
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable(onClick = onFullscreen),
                        contentAlignment = Alignment.Center
                    ) {
                        AnimatedContent(
                            targetState = coverModel,
                            transitionSpec = { fadeIn(tween(260)) togetherWith fadeOut(tween(260)) },
                            label = "large-player-art"
                        ) { model ->
                            if (model != null) {
                                AsyncImage(
                                    model = model,
                                    contentDescription = playerUiState.title,
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop
                                )
                            } else {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    AppIcon(
                                        Iconsax.IconsaxMusic,
                                        contentDescription = null,
                                        tint = colors.muted,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                        }
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .padding(start = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = if (playerUiState.queue.isEmpty()) stringResource(Res.string.player_nothing_playing) else playerUiState.title,
                            style = info.titleStyle.copy(
                                fontWeight = FontWeight.SemiBold,
                                color = colors.text
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (playerUiState.queue.isNotEmpty()) {
                            PlayerArtistsText(
                                artists = playerUiState.artistList,
                                onArtistClick = { artistId ->
                                    navigationCommands.navigateTo(Routes.Artist(artistId))
                                },
                                style = info.artistStyle,
                                color = info.artistStyle.color
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    PlayerHeartButton()
                }

                // Center: crisp modern transport buttons + slim inline scrubber
                Column(
                    modifier = Modifier
                        .weight(1.35f)
                        .widthIn(max = 600.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            MillenniumIconButton(
                                onClick = ::onShuffleToggle,
                                enabled = !isJamGuest,
                                modifier = Modifier.size(32.dp),
                                style = MillenniumIconButtonStyle.Quiet
                            ) {
                                AppIcon(
                                    Iconsax.IconsaxShuffle,
                                    contentDescription = stringResource(if (playerUiState.isShuffling) Res.string.player_disable_shuffle_content_description else Res.string.player_enable_shuffle_content_description),
                                    tint = if (playerUiState.isShuffling) transport.activeTint else transport.inactiveTint,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .size(4.dp)
                                    .clip(CircleShape)
                                    .background(if (playerUiState.isShuffling) transport.activeTint else Color.Transparent)
                            )
                        }
                        MillenniumIconButton(
                            onClick = ::onSkipPrevious,
                            enabled = !isJamGuest,
                            modifier = Modifier.size(34.dp),
                            style = MillenniumIconButtonStyle.Quiet
                        ) {
                            AppIcon(
                                Iconsax.IconsaxPrevious,
                                contentDescription = stringResource(Res.string.player_previous_content_description),
                                tint = colors.text,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        ModernPlayButton(
                            isPlaying = playerUiState.isPlaying || playerUiState.isBuffering,
                            onClick = ::onPlayPause,
                            size = 36.dp,
                            iconSize = 18.dp
                        )
                        MillenniumIconButton(
                            onClick = ::onSkipNext,
                            enabled = !isJamGuest,
                            modifier = Modifier.size(34.dp),
                            style = MillenniumIconButtonStyle.Quiet
                        ) {
                            AppIcon(
                                Iconsax.IconsaxNext,
                                contentDescription = stringResource(Res.string.player_next_content_description),
                                tint = colors.text,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            MillenniumIconButton(
                                onClick = ::onLoopToggle,
                                enabled = !isJamGuest,
                                modifier = Modifier.size(32.dp),
                                style = MillenniumIconButtonStyle.Quiet
                            ) {
                                AppIcon(
                                    imageVector = when (playerUiState.loopState) {
                                        LoopState.NONE -> Iconsax.IconsaxRepeateMusic
                                        LoopState.ONE -> Iconsax.IconsaxRepeateOne
                                        LoopState.ALL -> Iconsax.IconsaxRepeatMusic
                                    },
                                    contentDescription = stringResource(when (playerUiState.loopState) { LoopState.NONE -> Res.string.player_loop_mode_none; LoopState.ONE -> Res.string.player_loop_mode_one; LoopState.ALL -> Res.string.player_loop_mode_all }),
                                    tint = if (playerUiState.loopState == LoopState.NONE) transport.inactiveTint else transport.activeTint,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .size(4.dp)
                                    .clip(CircleShape)
                                    .background(if (playerUiState.loopState != LoopState.NONE) transport.activeTint else Color.Transparent)
                            )
                        }
                    }
                    LargePlayerTimeline(
                        audioPlayer = audioPlayer,
                        seekDuration = playerUiState.seekDuration,
                        displayDuration = playerUiState.displayDuration,
                        timeStyle = transport.timeStyle,
                        onSeek = { position -> scope.launch { audioPlayer.seekTo(position) } }
                    )
                }

                // Right: single clean horizontal utility & volume strip
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val lyricsLabel = stringResource(Res.string.player_lyrics)
                    MillenniumTooltip(lyricsLabel) {
                        MillenniumIconButton(
                            style = MillenniumIconButtonStyle.Quiet,
                            modifier = Modifier.size(32.dp),
                            onClick = onLyrics
                        ) {
                            AppIcon(
                                Iconsax.IconsaxMusic,
                                contentDescription = lyricsLabel,
                                tint = colors.muted,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }
                    val queueLabel = stringResource(Res.string.queue_title)
                    MillenniumTooltip(queueLabel) {
                        MillenniumIconButton(
                            style = MillenniumIconButtonStyle.Quiet,
                            modifier = Modifier.size(32.dp),
                            onClick = onQueue
                        ) {
                            AppIcon(
                                Iconsax.IconsaxMusicFilter,
                                contentDescription = queueLabel,
                                tint = colors.muted,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }
                    val altSourceLabel = stringResource(Res.string.player_alternative_source_content_description)
                    MillenniumTooltip(altSourceLabel) {
                        MillenniumIconButton(
                            style = MillenniumIconButtonStyle.Quiet,
                            modifier = Modifier.size(32.dp),
                            onClick = onAlternativeSource
                        ) {
                            AppIcon(
                                Iconsax.SwapHorizontal2,
                                contentDescription = altSourceLabel,
                                tint = colors.muted,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }
                    val downloadLabel = stringResource(Res.string.player_download)
                    MillenniumTooltip(downloadLabel) {
                        MillenniumIconButton(
                            style = MillenniumIconButtonStyle.Quiet,
                            modifier = Modifier.size(32.dp),
                            onClick = {
                                val track = (currentEntry as? QueueEntry.StreamingTrack)?.track
                                if (track != null) {
                                    downloadsViewModel.downloadTrack(track)
                                }
                            }) {
                            DownloadProgressIcon(
                                track = (currentEntry as? QueueEntry.StreamingTrack)?.track,
                                icon = Iconsax.IconsaxDirectboxReceive,
                                contentDescription = downloadLabel,
                                tint = colors.muted
                            )
                        }
                    }
                    AudioOutputButton(side = AnchorSide.Top, alignment = AnchorAlignment.End)
                    MillenniumIconButton(
                        style = MillenniumIconButtonStyle.Quiet,
                        modifier = Modifier.size(32.dp),
                        onClick = {
                            scope.launch {
                                if (playerUiState.volume <= 0f) {
                                    audioPlayer.setVolume(lastNonZeroVolume)
                                } else {
                                    lastNonZeroVolume = playerUiState.volume
                                    audioPlayer.setVolume(0f)
                                }
                            }
                        }
                    ) {
                        val volumeIcon = when {
                            playerUiState.volume <= 0f -> Iconsax.IconsaxVolumeCross
                            playerUiState.volume < 0.5f -> Iconsax.IconsaxVolumeLow
                            else -> Iconsax.IconsaxVolumeHigh
                        }
                        AppIcon(
                            imageVector = volumeIcon,
                            contentDescription = stringResource(if (playerUiState.volume <= 0f) Res.string.player_unmute_content_description else Res.string.player_mute_content_description),
                            tint = colors.muted,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                    PlayerVolumeSlider(
                        value = playerUiState.volume,
                        onValueChange = {
                            lastNonZeroVolume = it
                            scope.launch {
                                audioPlayer.setVolume(it)
                            }
                        },
                        label = stringResource(Res.string.player_volume_label),
                        modifier = Modifier.width(88.dp)
                    )
                    val fullscreenLabel = stringResource(Res.string.player_fullscreen)
                    MillenniumTooltip(fullscreenLabel) {
                        MillenniumIconButton(
                            style = MillenniumIconButtonStyle.Quiet,
                            modifier = Modifier.size(32.dp),
                            onClick = onFullscreen
                        ) {
                            AppIcon(
                                FeatherIcons.Maximize2,
                                contentDescription = fullscreenLabel,
                                tint = colors.muted,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    val goToAlbumLabel = stringResource(Res.string.player_go_to_album)
                    val sleepTimerLabel = stringResource(Res.string.player_sleep_timer)
                    val equalizerLabel = stringResource(Res.string.player_equalizer)
                    val trackDetailsLabel = stringResource(Res.string.player_track_details)
                    MillenniumDropdownMenu(
                        expanded = playerOptionsUiState.isMoreOptionsMenuOpen,
                        onExpandedChange = { expanded ->
                            if (!expanded) playerOptionsViewModel.dismissMoreOptionsMenu()
                        },
                        side = AnchorSide.Top,
                        anchor = {
                            MillenniumIconButton(
                                style = MillenniumIconButtonStyle.Quiet,
                                modifier = Modifier.size(32.dp),
                                onClick = {
                                    playerOptionsViewModel.showMoreOptionsMenu()
                                    onMoreOptions()
                                }
                            ) {
                                AppIcon(
                                    Iconsax.Iconsax3DotsMore,
                                    contentDescription = stringResource(Res.string.player_more_options_content_description),
                                    tint = colors.muted,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        }) {
                        MillenniumDropdownMenuItem(
                            label = goToAlbumLabel,
                            icon = Iconsax.IconsaxCd,
                            onClick = {
                                playerOptionsViewModel.dismissMoreOptionsMenu()
                                currentTrack?.album?.id?.let { albumId ->
                                    navigationCommands.navigateTo(Routes.Album(albumId))
                                }
                            })
                        MillenniumDropdownMenuItem(
                            label = sleepTimerLabel,
                            icon = Iconsax.IconsaxMoon,
                            onClick = {
                                playerOptionsViewModel.dismissMoreOptionsMenu()
                                playerOptionsViewModel.showSleepTimerDialog()
                            })
                        MillenniumDropdownMenuItem(
                            label = equalizerLabel,
                            icon = Iconsax.IconsaxVerticalSetting,
                            onClick = {
                                playerOptionsViewModel.dismissMoreOptionsMenu()
                                playerOptionsViewModel.showEqualizer()
                            })
                        MillenniumDropdownMenuItem(
                            label = trackDetailsLabel,
                            icon = Iconsax.IconsaxInformation,
                            onClick = {
                                playerOptionsViewModel.dismissMoreOptionsMenu()
                                playerOptionsViewModel.showTrackDetails()
                            })
                    }
                }
            }
        }
    }

}

/**
 * Clean, high-contrast circular play/pause button forwarding to [ModernPlayButton].
 */
@Composable
internal fun ModernPlayPauseButton(
    showPause: Boolean,
    onClick: () -> Unit,
    size: androidx.compose.ui.unit.Dp = 36.dp,
    iconSize: androidx.compose.ui.unit.Dp = 18.dp,
    modifier: Modifier = Modifier,
) {
    ModernPlayButton(
        isPlaying = showPause,
        onClick = onClick,
        size = size,
        iconSize = iconSize,
        modifier = modifier
    )
}

@Composable
private fun LargePlayerTimeline(
    audioPlayer: AudioPlayerInterface,
    seekDuration: Duration,
    displayDuration: Duration,
    timeStyle: TextStyle,
    onSeek: (Duration) -> Unit,
    nowPlaying: NowPlayingDisplay = koinInject()
) {
    // Position ticks should invalidate the timeline, not the artwork and transport controls.
    val position by nowPlaying.position.collectAsStateWithLifecycle()
    val bufferingPosition by audioPlayer.bufferingPositionFlow.collectAsStateWithLifecycle()
    val playerState by audioPlayer.playerStateFlow.collectAsStateWithLifecycle()
    var draggedProgress by remember { mutableStateOf<Float?>(null) }
    val progress = draggedProgress ?: playbackProgress(position, seekDuration)
    val displayPosition = draggedProgress?.let { frac ->
        if (seekDuration.inWholeMilliseconds > 0) seekDuration * frac.coerceIn(0f, 1f).toDouble() else position
    } ?: position
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = formatPlayerTime(displayPosition),
            style = timeStyle,
            textAlign = TextAlign.End,
            modifier = Modifier.widthIn(min = 36.dp)
        )
        PlayerSeekBar(
            value = progress,
            bufferedProgress = playbackProgress(bufferingPosition, seekDuration),
            isBuffering = playerState == PlayerState.BUFFERING,
            onValueChange = { draggedProgress = it },
            onValueChangeFinished = {
                val target = draggedProgress ?: progress
                draggedProgress = null
                if (seekDuration.inWholeMilliseconds > 0) onSeek(seekDuration * target.coerceIn(0f, 1f).toDouble())
            },
            enabled = seekDuration.inWholeMilliseconds > 0,
            label = stringResource(Res.string.player_seek_label),
            modifier = Modifier.weight(1f)
        )
        Text(
            text = formatPlayerTime(displayDuration),
            style = timeStyle,
            textAlign = TextAlign.Start,
            modifier = Modifier.widthIn(min = 36.dp)
        )
    }
}
