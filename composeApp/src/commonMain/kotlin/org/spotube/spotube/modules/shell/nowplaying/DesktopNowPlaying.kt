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

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import com.composeunstyled.Text
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.playback.PlayerEvent
import org.spotube.spotube.core.ui.component.ApplicationMainBar
import org.spotube.spotube.core.ui.image.rememberArtworkColor
import org.spotube.spotube.core.ui.misc.LocalReducedMotion
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.appBackground
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.NowPlayingSlots
import org.spotube.spotube.core.ui.theming.engine.PlayersSlots
import org.spotube.spotube.modules.lyrics.LyricsOptionsSheet
import org.spotube.spotube.modules.lyrics.LyricsView
import org.spotube.spotube.modules.lyrics.LyricsViewModel
import org.spotube.spotube.modules.shell.PlayerArtistsText
import org.spotube.spotube.modules.shell.PlayerHeartButton
import org.spotube.spotube.modules.shell.PlayerUiState
import org.spotube.spotube.modules.shell.rememberPlayerUiState
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxArrowDown4
import org.spotube.spotube.resources.iconsax.IconsaxSetting2
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.common_close
import spotube.composeapp.generated.resources.lyrics_options
import kotlin.math.roundToInt

/** The full-window Now Playing view on large screens, opened from the player bar's artwork. */
@Composable
fun DesktopNowPlaying(
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val audioPlayer: AudioPlayerInterface = koinInject()
    val audioPlayerQueue: AudioPlayerQueue = koinInject()
    val viewModel: NowPlayingViewModel = koinViewModel()
    val lyricsViewModel: LyricsViewModel = koinViewModel()
    val player = rememberPlayerUiState(audioPlayer, audioPlayerQueue, observePosition = false)
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val lyrics by lyricsViewModel.uiState.collectAsState()
    val artworkColor by rememberArtworkColor(player.coverModel)
    var showLyricsOptions by remember { mutableStateOf(false) }

    NavigationBackHandler(
        state = rememberNavigationEventState(currentInfo = NavigationEventInfo.None),
        isBackEnabled = true,
        onBackCompleted = onClose,
    )
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    if (showLyricsOptions) {
        LyricsOptionsSheet(
            settings = lyrics.settings,
            onDismiss = { showLyricsOptions = false },
            onSizeChange = lyricsViewModel::setSizePercent,
            onBlurChange = lyricsViewModel::setBlurInactiveLines,
            onRomanizationChange = lyricsViewModel::setShowRomanization,
            onOffsetChange = lyricsViewModel::setOffsetMs,
            onOptionsChange = lyricsViewModel::updateLyricsOptions,
        )
    }

    DesktopNowPlayingContent(
        player = player,
        canvasUrl =
            lyrics.nowPlayingCanvasUrl.takeIf {
                lyrics.trackId == (player.currentQueueEntry as? QueueEntry.StreamingTrack)?.track?.id
            },
        artworkColor = artworkColor,
        onArtist = {
            viewModel.onEvent(PlayerEvent.OpenArtist(it))
            onClose()
        },
        heart = { PlayerHeartButton() },
        topBar = {
            // Carries the window controls, so it must stay on top of the view.
            ApplicationMainBar(
                transparent = true,
                backButton = false,
                title = { DesktopNowPlayingHeader(uiState.playingFrom, onClose) },
                actions = {
                    if (lyrics.lines.isNotEmpty()) {
                        MillenniumIconButton(onClick = { showLyricsOptions = true }, style = MillenniumIconButtonStyle.Quiet) {
                            AppIcon(Iconsax.IconsaxSetting2, contentDescription = stringResource(Res.string.lyrics_options))
                        }
                    }
                },
            )
        },
        lyrics =
            if (!lyrics.hasLyrics) {
                null
            } else {
                { lyricsModifier ->
                    if (lyrics.lines.isNotEmpty()) {
                        LyricsView(
                            lines = lyrics.lines,
                            focusIndex = lyrics.focusIndex,
                            activeIndices = lyrics.activeIndices,
                            clock = lyricsViewModel.clock,
                            settings = lyrics.settings,
                            songwriters = lyrics.songwriters,
                            attribution = lyrics.attribution,
                            onSeek = lyricsViewModel::seekToMs,
                            modifier = lyricsModifier,
                        )
                    }
                }
            },
        modifier =
            modifier
                .onKeyEvent { event ->
                    (event.key == Key.Escape && event.type == KeyEventType.KeyDown).also { if (it) onClose() }
                }.focusRequester(focus)
                .focusable()
                // The page underneath must not get the clicks that miss.
                .pointerInput(Unit) {
                    awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
                },
    )
}

/** The close button and where the queue came from. */
@Composable
internal fun DesktopNowPlayingHeader(
    source: PlayingFrom?,
    onClose: () -> Unit,
) {
    val nameStyle = AppComponents.slot(PlayersSlots.ExpandedPlayerRoot)[AppState.Default].headerStyle
    val spacing = AppComponents.slot(PlayersSlots.LargePlayerArtwork)[AppState.Default].spacing
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacing)) {
        MillenniumIconButton(onClick = onClose, style = MillenniumIconButtonStyle.Quiet) {
            AppIcon(Iconsax.IconsaxArrowDown4, contentDescription = stringResource(Res.string.common_close))
        }
        PlayingFromLabel(source, nameStyle, TextAlign.Start)
    }
}

/**
 * The artwork with the track under it, in the middle of the window or, given [lyrics], making room for them.
 * There is no transport here: the player bar right below has it.
 */
@Composable
internal fun DesktopNowPlayingContent(
    player: PlayerUiState,
    canvasUrl: String?,
    artworkColor: Color?,
    onArtist: (String) -> Unit,
    heart: @Composable () -> Unit,
    topBar: @Composable () -> Unit,
    lyrics: (@Composable (Modifier) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val look = AppComponents.slot(NowPlayingSlots.Desktop)[AppState.Default]
    val art = AppComponents.slot(PlayersSlots.ExpandedPlayerArtwork)[AppState.Default]
    val phoneLayout = AppComponents.slot(NowPlayingSlots.Layout)[AppState.Default]
    // 0: the artwork has the window to itself, 1: it stands beside the lyrics.
    val arranged by animateFloatAsState(
        targetValue = if (lyrics != null) 1f else 0f,
        animationSpec = if (LocalReducedMotion.current) snap() else tween(look.arrangeMillis),
        label = "nowPlayingArrangement",
    )

    Column(modifier.fillMaxSize().appBackground().artworkBackdrop(artworkColor)) {
        topBar()
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(look.contentPadding)) {
            val lyricsWidth = maxWidth * look.lyricsFraction
            val trackWidth = maxWidth - lyricsWidth
            val slidePx = constraints.maxWidth * look.lyricsFraction / 2f
            val largest = look.soloArtworkMaxSize + (look.artworkMaxSize - look.soloArtworkMaxSize) * arranged

            Box(
                modifier =
                    Modifier
                        .width(trackWidth)
                        .fillMaxHeight()
                        .offset { IntOffset((slidePx * (1f - arranged)).roundToInt(), 0) },
                contentAlignment = Alignment.Center,
            ) {
                ArtworkAboveText(
                    maxSize = largest,
                    artwork = { NowPlayingArtwork(player, canvasUrl, look.artworkShape, art.background, Modifier.fillMaxSize()) },
                ) {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .overhang(0.dp, phoneLayout.iconOverhang)
                                .padding(look.infoPadding),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(player.title, style = look.titleStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            PlayerArtistsText(
                                artists = player.artistList,
                                onArtistClick = onArtist,
                                style = look.artistStyle,
                                color = look.artistStyle.color,
                            )
                        }
                        heart()
                    }
                }
            }
            if (lyrics != null) {
                Box(
                    Modifier
                        .align(Alignment.CenterEnd)
                        .width(lyricsWidth)
                        .fillMaxHeight()
                        .graphicsLayer { alpha = arranged },
                ) { lyrics(Modifier.fillMaxSize()) }
            }
        }
    }
}

/**
 * A square [artwork] with [text] of the same width under it. In a low window the picture gives way, never the text,
 * and both keep one width so their edges stay in line.
 */
@Composable
private fun ArtworkAboveText(
    maxSize: Dp,
    artwork: @Composable () -> Unit,
    text: @Composable () -> Unit,
) {
    Layout(contents = listOf(artwork, text)) { (artworkMeasurables, textMeasurables), constraints ->
        val picture = artworkMeasurables.single()
        val info = textMeasurables.single()
        var side = minOf(maxSize.roundToPx(), constraints.maxWidth)
        // Narrower text may wrap and need more height, so look twice.
        repeat(2) { side = minOf(side, constraints.maxHeight - info.minIntrinsicHeight(side)).coerceAtLeast(0) }
        val infoPlaceable = info.measure(Constraints(minWidth = side, maxWidth = side, maxHeight = constraints.maxHeight))
        val picturePlaceable = picture.measure(Constraints.fixed(side, side))
        layout(side, side + infoPlaceable.height) {
            picturePlaceable.place(0, 0)
            infoPlaceable.place(0, side)
        }
    }
}
