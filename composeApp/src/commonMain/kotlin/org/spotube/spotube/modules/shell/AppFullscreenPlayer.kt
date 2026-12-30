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

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.composeunstyled.AnchorAlignment
import com.composeunstyled.AnchorSide
import com.composeunstyled.Text
import compose.icons.FeatherIcons
import compose.icons.feathericons.Minimize2
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import org.spotube.millennium.composables.MillenniumBarsLoader
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.millennium.composables.MillenniumTooltip
import org.spotube.millennium.theme.MillenniumTheme
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.LoopState
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.audioplayer.crossfade.NowPlayingDisplay
import org.spotube.spotube.core.jam.JamRole
import org.spotube.spotube.core.jam.JamRoomService
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.core.ui.component.AmbientArtworkBackdrop
import org.spotube.spotube.core.ui.component.ApplicationMainBar
import org.spotube.spotube.core.ui.component.ModernPlayButton
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.core.ui.theming.appBackground
import org.spotube.spotube.modules.downloads.DownloadProgressIcon
import org.spotube.spotube.modules.downloads.DownloadsViewModel
import org.spotube.spotube.modules.lyrics.LyricsView
import org.spotube.spotube.modules.lyrics.LyricsViewModel
import org.spotube.spotube.modules.shell.output.AudioOutputButton
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxCd
import org.spotube.spotube.resources.iconsax.IconsaxDirectboxReceive
import org.spotube.spotube.resources.iconsax.IconsaxMusic
import org.spotube.spotube.resources.iconsax.IconsaxMusicFilter
import org.spotube.spotube.resources.iconsax.IconsaxNext
import org.spotube.spotube.resources.iconsax.IconsaxPrevious
import org.spotube.spotube.resources.iconsax.IconsaxRepeatMusic
import org.spotube.spotube.resources.iconsax.IconsaxRepeateMusic
import org.spotube.spotube.resources.iconsax.IconsaxRepeateOne
import org.spotube.spotube.resources.iconsax.IconsaxShuffle
import org.spotube.spotube.resources.iconsax.IconsaxVerticalSetting
import org.spotube.spotube.resources.iconsax.IconsaxVolumeCross
import org.spotube.spotube.resources.iconsax.IconsaxVolumeHigh
import org.spotube.spotube.resources.iconsax.IconsaxVolumeLow
import org.spotube.spotube.resources.iconsax.SwapHorizontal2
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.common_unknown_error
import spotube.composeapp.generated.resources.lyrics_no_lyrics
import spotube.composeapp.generated.resources.player_alternative_source_content_description
import spotube.composeapp.generated.resources.player_disable_shuffle_content_description
import spotube.composeapp.generated.resources.player_download
import spotube.composeapp.generated.resources.player_enable_shuffle_content_description
import spotube.composeapp.generated.resources.player_equalizer
import spotube.composeapp.generated.resources.player_exit_fullscreen
import spotube.composeapp.generated.resources.player_loop_mode_all
import spotube.composeapp.generated.resources.player_loop_mode_none
import spotube.composeapp.generated.resources.player_loop_mode_one
import spotube.composeapp.generated.resources.player_lyrics
import spotube.composeapp.generated.resources.player_mute_content_description
import spotube.composeapp.generated.resources.player_next_content_description
import spotube.composeapp.generated.resources.player_nothing_playing
import spotube.composeapp.generated.resources.player_now_playing
import spotube.composeapp.generated.resources.player_previous_content_description
import spotube.composeapp.generated.resources.player_seek_label
import spotube.composeapp.generated.resources.player_unmute_content_description
import spotube.composeapp.generated.resources.player_up_next
import spotube.composeapp.generated.resources.player_volume_label
import spotube.composeapp.generated.resources.queue_title
import kotlin.time.Duration

/**
 * Spotify-style immersive fullscreen Now Playing experience for desktop/wide screens.
 *
 * Features an artwork-reactive ambient backdrop, expressive cover art stage, optional live synced
 * lyrics split view, an "Up next" preview pill, and full transport/utility/volume controls.
 */
@Composable
fun AppFullscreenPlayer(
    onClose: () -> Unit,
    onQueue: () -> Unit,
    onAlternativeSource: () -> Unit,
    modifier: Modifier = Modifier,
    audioPlayer: AudioPlayerInterface = koinInject(),
    audioPlayerQueue: AudioPlayerQueue = koinInject(),
    downloadsViewModel: DownloadsViewModel = koinViewModel(),
    playerOptionsViewModel: PlayerOptionsViewModel = koinViewModel(),
    lyricsViewModel: LyricsViewModel = koinViewModel(),
) {
    val playerUiState = rememberPlayerUiState(audioPlayer, audioPlayerQueue, observePosition = false)
    val jamRoomService: JamRoomService = koinInject()
    val isJamGuest by jamRoomService.role
        .map { it == JamRole.Guest }
        .collectAsStateWithLifecycle(initialValue = false)
    val navigationCommands: NavigationCommands = koinInject()
    val scope = rememberCoroutineScope()
    val colors = MillenniumTheme.colors

    val currentEntry = playerUiState.currentQueueEntry
    val currentTrack = (currentEntry as? QueueEntry.StreamingTrack)?.track
    val coverModel = playerUiState.coverModel

    var showLyricsPane by remember { mutableStateOf(false) }
    var lastNonZeroVolume by remember {
        mutableFloatStateOf(if (playerUiState.volume > 0f) playerUiState.volume else 0.6f)
    }
    LaunchedEffect(playerUiState.volume) {
        if (playerUiState.volume > 0f) lastNonZeroVolume = playerUiState.volume
    }

    val upNextEntry = remember(playerUiState.queue, currentEntry) {
        val currentIdx = currentEntry?.let { entry ->
            playerUiState.queue.indexOfFirst { it === entry || it == entry }
        } ?: -1
        if (currentIdx >= 0 && currentIdx + 1 < playerUiState.queue.size) {
            playerUiState.queue[currentIdx + 1]
        } else {
            null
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

    Box(
        modifier = modifier
            .fillMaxSize()
            .appBackground()
            // Absorb pointer events so clicks don't fall through to screens behind the overlay.
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent().changes.forEach { it.consume() }
                    }
                }
            }
    ) {
        AmbientArtworkBackdrop(
            model = coverModel,
            baseColor = colors.background,
            blurRadius = 80.dp,
            intensity = 1.25f,
            topScrimAlpha = 0.48f,
            midScrimAlpha = 0.68f,
            bottomScrimAlpha = 0.90f,
            modifier = Modifier.matchParentSize()
        )

        Column(modifier = Modifier.fillMaxSize()) {
            // Transparent main bar keeps desktop window drag & minimize/maximize/close intact.
            ApplicationMainBar(
                transparent = true,
                backButton = false,
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = stringResource(Res.string.player_now_playing).uppercase(),
                            style = AppTheme.typography.labelSmall.copy(
                                color = colors.muted,
                                fontWeight = FontWeight.SemiBold
                            )
                        )
                        val albumTitle = playerUiState.album.takeIf { it.isNotBlank() && playerUiState.queue.isNotEmpty() }
                        val albumId = currentTrack?.album?.id?.takeIf { it.isNotBlank() }
                        if (albumTitle != null) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(colors.surface.copy(alpha = 0.45f))
                                    .border(1.dp, colors.border.copy(alpha = 0.4f), CircleShape)
                                    .then(
                                        if (albumId != null) {
                                            Modifier
                                                .pointerHoverIcon(PointerIcon.Hand)
                                                .clickable {
                                                    onClose()
                                                    navigationCommands.navigateTo(Routes.Album(albumId))
                                                }
                                        } else {
                                            Modifier
                                        }
                                    )
                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                AppIcon(
                                    imageVector = Iconsax.IconsaxCd,
                                    contentDescription = null,
                                    tint = colors.muted,
                                    modifier = Modifier.size(13.dp)
                                )
                                Text(
                                    text = albumTitle,
                                    style = AppTheme.typography.labelSmall.copy(color = colors.text),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 260.dp)
                                )
                            }
                        }
                    }
                },
                actions = {
                    if (upNextEntry != null) {
                        UpNextPill(
                            entry = upNextEntry,
                            onClick = onQueue
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    val exitLabel = stringResource(Res.string.player_exit_fullscreen)
                    MillenniumTooltip(exitLabel) {
                        MillenniumIconButton(
                            onClick = onClose,
                            style = MillenniumIconButtonStyle.Quiet
                        ) {
                            AppIcon(
                                imageVector = FeatherIcons.Minimize2,
                                contentDescription = exitLabel,
                                tint = colors.text,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            )

            // Center Hero Stage
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 48.dp, vertical = 16.dp),
                contentAlignment = Alignment.Center
            ) {
                val isWide = maxWidth >= 860.dp
                val isPlayingOrBuffering = playerUiState.isPlaying || playerUiState.isBuffering

                if (showLyricsPane) {
                    val lyricsState by lyricsViewModel.uiState.collectAsState()
                    if (isWide) {
                        Row(
                            modifier = Modifier.fillMaxSize().widthIn(max = 1320.dp),
                            horizontalArrangement = Arrangement.spacedBy(48.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier.weight(0.42f),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                FullscreenArtwork(
                                    coverModel = coverModel,
                                    title = playerUiState.title,
                                    isPlaying = isPlayingOrBuffering,
                                    size = 280.dp
                                )
                                Spacer(Modifier.height(24.dp))
                                FullscreenTrackMeta(
                                    playerUiState = playerUiState,
                                    centered = true,
                                    onArtistClick = { artistId ->
                                        onClose()
                                        navigationCommands.navigateTo(Routes.Artist(artistId))
                                    }
                                )
                            }
                            Box(modifier = Modifier.weight(0.58f).fillMaxHeight()) {
                                FullscreenLyricsPane(lyricsState, lyricsViewModel)
                            }
                        }
                    } else {
                        Box(modifier = Modifier.fillMaxSize()) {
                            FullscreenLyricsPane(lyricsState, lyricsViewModel)
                        }
                    }
                } else {
                    val artSize = (minOf(maxHeight * 0.72f, maxWidth * 0.42f)).coerceIn(220.dp, 380.dp)
                    if (isWide) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 1120.dp),
                            horizontalArrangement = Arrangement.spacedBy(48.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FullscreenArtwork(
                                coverModel = coverModel,
                                title = playerUiState.title,
                                isPlaying = isPlayingOrBuffering,
                                size = artSize
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                FullscreenTrackMeta(
                                    playerUiState = playerUiState,
                                    centered = false,
                                    onArtistClick = { artistId ->
                                        onClose()
                                        navigationCommands.navigateTo(Routes.Artist(artistId))
                                    }
                                )
                            }
                        }
                    } else {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            FullscreenArtwork(
                                coverModel = coverModel,
                                title = playerUiState.title,
                                isPlaying = isPlayingOrBuffering,
                                size = artSize
                            )
                            Spacer(Modifier.height(28.dp))
                            FullscreenTrackMeta(
                                playerUiState = playerUiState,
                                centered = true,
                                onArtistClick = { artistId ->
                                    onClose()
                                    navigationCommands.navigateTo(Routes.Artist(artistId))
                                }
                            )
                        }
                    }
                }
            }

            // Bottom Floating Transport & Utility Bar
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 48.dp)
                    .padding(bottom = 28.dp, top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                FullscreenTimeline(
                    audioPlayer = audioPlayer,
                    seekDuration = playerUiState.seekDuration,
                    displayDuration = playerUiState.displayDuration,
                    onSeek = { position -> scope.launch { audioPlayer.seekTo(position) } }
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Left actions: Heart, Download, Alternative Source, Equalizer
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        PlayerHeartButton()
                        val downloadLabel = stringResource(Res.string.player_download)
                        MillenniumTooltip(downloadLabel) {
                            MillenniumIconButton(
                                style = MillenniumIconButtonStyle.Quiet,
                                onClick = {
                                    currentTrack?.let { downloadsViewModel.downloadTrack(it) }
                                }
                            ) {
                                DownloadProgressIcon(
                                    track = currentTrack,
                                    icon = Iconsax.IconsaxDirectboxReceive,
                                    contentDescription = downloadLabel,
                                    tint = colors.muted
                                )
                            }
                        }
                        val altSourceLabel = stringResource(Res.string.player_alternative_source_content_description)
                        MillenniumTooltip(altSourceLabel) {
                            MillenniumIconButton(
                                style = MillenniumIconButtonStyle.Quiet,
                                onClick = onAlternativeSource
                            ) {
                                AppIcon(
                                    Iconsax.SwapHorizontal2,
                                    contentDescription = altSourceLabel,
                                    tint = colors.muted,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        val equalizerLabel = stringResource(Res.string.player_equalizer)
                        MillenniumTooltip(equalizerLabel) {
                            MillenniumIconButton(
                                style = MillenniumIconButtonStyle.Quiet,
                                onClick = playerOptionsViewModel::showEqualizer
                            ) {
                                AppIcon(
                                    Iconsax.IconsaxVerticalSetting,
                                    contentDescription = equalizerLabel,
                                    tint = colors.muted,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }

                    // Center transport: Shuffle, Prev, Large Play/Pause, Next, Loop
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            MillenniumIconButton(
                                onClick = ::onShuffleToggle,
                                enabled = !isJamGuest,
                                style = MillenniumIconButtonStyle.Quiet
                            ) {
                                AppIcon(
                                    Iconsax.IconsaxShuffle,
                                    contentDescription = stringResource(
                                        if (playerUiState.isShuffling) Res.string.player_disable_shuffle_content_description
                                        else Res.string.player_enable_shuffle_content_description
                                    ),
                                    tint = if (playerUiState.isShuffling) colors.accent else colors.muted,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .size(4.dp)
                                    .clip(CircleShape)
                                    .background(if (playerUiState.isShuffling) colors.accent else Color.Transparent)
                            )
                        }

                        MillenniumIconButton(
                            onClick = ::onSkipPrevious,
                            enabled = !isJamGuest,
                            style = MillenniumIconButtonStyle.Quiet
                        ) {
                            AppIcon(
                                Iconsax.IconsaxPrevious,
                                contentDescription = stringResource(Res.string.player_previous_content_description),
                                tint = colors.text,
                                modifier = Modifier.size(24.dp)
                            )
                        }

                        ModernPlayButton(
                            isPlaying = playerUiState.isPlaying || playerUiState.isBuffering,
                            onClick = ::onPlayPause,
                            size = 56.dp,
                            iconSize = 26.dp
                        )

                        MillenniumIconButton(
                            onClick = ::onSkipNext,
                            enabled = !isJamGuest,
                            style = MillenniumIconButtonStyle.Quiet
                        ) {
                            AppIcon(
                                Iconsax.IconsaxNext,
                                contentDescription = stringResource(Res.string.player_next_content_description),
                                tint = colors.text,
                                modifier = Modifier.size(24.dp)
                            )
                        }

                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            MillenniumIconButton(
                                onClick = ::onLoopToggle,
                                enabled = !isJamGuest,
                                style = MillenniumIconButtonStyle.Quiet
                            ) {
                                AppIcon(
                                    imageVector = when (playerUiState.loopState) {
                                        LoopState.NONE -> Iconsax.IconsaxRepeateMusic
                                        LoopState.ONE -> Iconsax.IconsaxRepeateOne
                                        LoopState.ALL -> Iconsax.IconsaxRepeatMusic
                                    },
                                    contentDescription = stringResource(
                                        when (playerUiState.loopState) {
                                            LoopState.NONE -> Res.string.player_loop_mode_none
                                            LoopState.ONE -> Res.string.player_loop_mode_one
                                            LoopState.ALL -> Res.string.player_loop_mode_all
                                        }
                                    ),
                                    tint = if (playerUiState.loopState == LoopState.NONE) colors.muted else colors.accent,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .size(4.dp)
                                    .clip(CircleShape)
                                    .background(if (playerUiState.loopState != LoopState.NONE) colors.accent else Color.Transparent)
                            )
                        }
                    }

                    // Right actions: Lyrics toggle, Queue, Audio Output, Volume, Exit Fullscreen
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val lyricsLabel = stringResource(Res.string.player_lyrics)
                        MillenniumTooltip(lyricsLabel) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                MillenniumIconButton(
                                    style = MillenniumIconButtonStyle.Quiet,
                                    onClick = { showLyricsPane = !showLyricsPane }
                                ) {
                                    AppIcon(
                                        Iconsax.IconsaxMusic,
                                        contentDescription = lyricsLabel,
                                        tint = if (showLyricsPane) colors.accent else colors.muted,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .size(4.dp)
                                        .clip(CircleShape)
                                        .background(if (showLyricsPane) colors.accent else Color.Transparent)
                                )
                            }
                        }
                        val queueLabel = stringResource(Res.string.queue_title)
                        MillenniumTooltip(queueLabel) {
                            MillenniumIconButton(
                                style = MillenniumIconButtonStyle.Quiet,
                                onClick = onQueue
                            ) {
                                AppIcon(
                                    Iconsax.IconsaxMusicFilter,
                                    contentDescription = queueLabel,
                                    tint = colors.muted,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        AudioOutputButton(side = AnchorSide.Top, alignment = AnchorAlignment.End)
                        MillenniumIconButton(
                            style = MillenniumIconButtonStyle.Quiet,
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
                                contentDescription = stringResource(
                                    if (playerUiState.volume <= 0f) Res.string.player_unmute_content_description
                                    else Res.string.player_mute_content_description
                                ),
                                tint = colors.muted,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        PlayerVolumeSlider(
                            value = playerUiState.volume,
                            onValueChange = {
                                lastNonZeroVolume = it
                                scope.launch { audioPlayer.setVolume(it) }
                            },
                            label = stringResource(Res.string.player_volume_label),
                            modifier = Modifier.width(104.dp)
                        )
                        val exitLabel = stringResource(Res.string.player_exit_fullscreen)
                        MillenniumTooltip(exitLabel) {
                            MillenniumIconButton(
                                style = MillenniumIconButtonStyle.Quiet,
                                onClick = onClose
                            ) {
                                AppIcon(
                                    FeatherIcons.Minimize2,
                                    contentDescription = exitLabel,
                                    tint = colors.muted,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FullscreenArtwork(
    coverModel: Any?,
    title: String,
    isPlaying: Boolean,
    size: Dp,
) {
    val colors = MillenniumTheme.colors
    val shape = RoundedCornerShape(20.dp)
    val scale by animateFloatAsState(
        targetValue = if (isPlaying) 1f else 0.95f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow),
        label = "fullscreen-art-scale"
    )
    val elevation by animateDpAsState(
        targetValue = if (isPlaying) 24.dp else 10.dp,
        animationSpec = tween(260),
        label = "fullscreen-art-elevation"
    )

    Box(
        modifier = Modifier
            .size(size)
            .aspectRatio(1f)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .shadow(elevation = elevation, shape = shape, clip = false)
            .clip(shape)
            .background(colors.raised)
            .border(1.dp, colors.border.copy(alpha = 0.5f), shape),
        contentAlignment = Alignment.Center
    ) {
        AnimatedContent(
            targetState = coverModel,
            transitionSpec = { fadeIn(tween(340)) togetherWith fadeOut(tween(340)) },
            label = "fullscreen-art-crossfade"
        ) { model ->
            if (model != null) {
                AsyncImage(
                    model = model,
                    contentDescription = title,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    AppIcon(
                        imageVector = Iconsax.IconsaxMusic,
                        contentDescription = null,
                        tint = colors.muted.copy(alpha = 0.55f),
                        modifier = Modifier.size(72.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun FullscreenTrackMeta(
    playerUiState: PlayerUiState,
    centered: Boolean,
    onArtistClick: (String) -> Unit,
) {
    val colors = MillenniumTheme.colors
    val align = if (centered) TextAlign.Center else TextAlign.Start
    Column(
        horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = if (playerUiState.queue.isEmpty()) stringResource(Res.string.player_nothing_playing) else playerUiState.title,
            style = (if (centered) AppTheme.typography.headlineMedium else AppTheme.typography.displaySmall).copy(
                fontWeight = FontWeight.Bold,
                color = colors.text
            ),
            textAlign = align,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        if (playerUiState.queue.isNotEmpty()) {
            PlayerArtistsText(
                artists = playerUiState.artistList,
                onArtistClick = onArtistClick,
                style = AppTheme.typography.titleLarge.copy(fontWeight = FontWeight.Normal),
                color = colors.muted,
                textAlign = align
            )
        }
    }
}

@Composable
private fun UpNextPill(
    entry: QueueEntry,
    onClick: () -> Unit,
) {
    val colors = MillenniumTheme.colors
    val title = when (entry) {
        is QueueEntry.StreamingTrack -> entry.track.title
        is QueueEntry.LocalTrack -> entry.name
    }
    val artist = when (entry) {
        is QueueEntry.StreamingTrack -> entry.track.artists.joinToString(", ") { it.name }
        is QueueEntry.LocalTrack -> entry.artists.joinToString(", ")
    }
    val shape = RoundedCornerShape(12.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .clip(shape)
            .background(colors.surface.copy(alpha = 0.55f))
            .border(1.dp, colors.border.copy(alpha = 0.45f), shape)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(colors.raised),
            contentAlignment = Alignment.Center
        ) {
            val thumb = entry.artworkModel
            if (thumb != null) {
                AsyncImage(
                    model = thumb,
                    contentDescription = title,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            } else {
                AppIcon(
                    imageVector = Iconsax.IconsaxMusic,
                    contentDescription = null,
                    tint = colors.muted,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
        Column(modifier = Modifier.widthIn(max = 200.dp)) {
            Text(
                text = stringResource(Res.string.player_up_next).uppercase(),
                style = AppTheme.typography.labelSmall.copy(
                    color = colors.muted,
                    fontWeight = FontWeight.SemiBold
                ),
                maxLines = 1
            )
            Text(
                text = if (artist.isNotBlank()) "$title · $artist" else title,
                style = AppTheme.typography.bodySmall.copy(
                    color = colors.text,
                    fontWeight = FontWeight.Medium
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun FullscreenLyricsPane(
    uiState: org.spotube.spotube.modules.lyrics.LyricsUiState,
    viewModel: LyricsViewModel,
) {
    when {
        uiState.isLoading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            MillenniumBarsLoader(size = 44.dp)
        }
        uiState.error != null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = uiState.error,
                style = AppTheme.typography.bodyLarge,
                color = MillenniumTheme.colors.danger,
                textAlign = TextAlign.Center
            )
        }
        uiState.lines.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = stringResource(Res.string.lyrics_no_lyrics),
                style = AppTheme.typography.bodyLarge,
                color = MillenniumTheme.colors.muted,
                textAlign = TextAlign.Center
            )
        }
        else -> LyricsView(
            lines = uiState.lines,
            focusIndex = uiState.focusIndex,
            activeIndices = uiState.activeIndices,
            clock = viewModel.clock,
            settings = uiState.settings,
            songwriters = uiState.songwriters,
            attribution = uiState.attribution,
            onSeek = viewModel::seekToMs,
            modifier = Modifier.fillMaxSize()
        )
    }
}

@Composable
private fun FullscreenTimeline(
    audioPlayer: AudioPlayerInterface,
    seekDuration: Duration,
    displayDuration: Duration,
    onSeek: (Duration) -> Unit,
    nowPlaying: NowPlayingDisplay = koinInject()
) {
    val position by nowPlaying.position.collectAsStateWithLifecycle()
    val bufferingPosition by audioPlayer.bufferingPositionFlow.collectAsStateWithLifecycle()
    val playerState by audioPlayer.playerStateFlow.collectAsStateWithLifecycle()
    var draggedProgress by remember { mutableStateOf<Float?>(null) }
    val progress = draggedProgress ?: playbackProgress(position, seekDuration)
    val displayPosition = draggedProgress?.let { frac ->
        if (seekDuration.inWholeMilliseconds > 0) seekDuration * frac.coerceIn(0f, 1f).toDouble() else position
    } ?: position
    val timeStyle = AppTheme.typography.labelMedium.copy(color = MillenniumTheme.colors.muted)

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = formatPlayerTime(displayPosition),
            style = timeStyle,
            textAlign = TextAlign.End,
            modifier = Modifier.widthIn(min = 42.dp)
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
            modifier = Modifier.widthIn(min = 42.dp)
        )
    }
}
