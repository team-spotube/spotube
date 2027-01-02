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

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composeunstyled.AnchorAlignment
import com.composeunstyled.AnchorSide
import com.composeunstyled.Text
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import org.spotube.millennium.composables.MillenniumCard
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.playback.PlayerEvent
import org.spotube.spotube.core.ui.component.TrackOptionsAction
import org.spotube.spotube.core.ui.image.rememberArtworkColor
import org.spotube.spotube.core.ui.misc.LocalReducedMotion
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.appBackground
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.NowPlayingSlots
import org.spotube.spotube.core.ui.theming.engine.PlayersSlots
import org.spotube.spotube.modules.lyrics.LyricsClockAnchor
import org.spotube.spotube.modules.lyrics.LyricsUiState
import org.spotube.spotube.modules.lyrics.LyricsView
import org.spotube.spotube.modules.lyrics.LyricsViewModel
import org.spotube.spotube.modules.shell.nowplaying.NowPlayingArtwork
import org.spotube.spotube.modules.shell.nowplaying.NowPlayingOption
import org.spotube.spotube.modules.shell.nowplaying.NowPlayingOptionsButton
import org.spotube.spotube.modules.shell.nowplaying.NowPlayingTimeline
import org.spotube.spotube.modules.shell.nowplaying.NowPlayingTransport
import org.spotube.spotube.modules.shell.nowplaying.NowPlayingUiState
import org.spotube.spotube.modules.shell.nowplaying.NowPlayingViewModel
import org.spotube.spotube.modules.shell.nowplaying.PlayingFromLabel
import org.spotube.spotube.modules.shell.nowplaying.SwipePager
import org.spotube.spotube.modules.shell.nowplaying.SwipeToSkipState
import org.spotube.spotube.modules.shell.nowplaying.artworkBackdrop
import org.spotube.spotube.modules.shell.nowplaying.nowPlayingMenuItems
import org.spotube.spotube.modules.shell.nowplaying.nowPlayingOptions
import org.spotube.spotube.modules.shell.nowplaying.overhang
import org.spotube.spotube.modules.shell.nowplaying.rememberHapticPlayerEvents
import org.spotube.spotube.modules.shell.nowplaying.rememberSwipeToSkip
import org.spotube.spotube.modules.shell.output.AudioOutputButton
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxArrowDown4
import org.spotube.spotube.resources.iconsax.IconsaxArrowSquareUp
import org.spotube.spotube.resources.iconsax.IconsaxMusic
import org.spotube.spotube.resources.iconsax.IconsaxMusicFilter
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.player_collapse_content_description
import spotube.composeapp.generated.resources.player_expand_lyrics_content_description
import spotube.composeapp.generated.resources.player_lyrics
import spotube.composeapp.generated.resources.queue_title

/** Now Playing on small screens: the shell's bottom sheet, fully open. */
@Composable
fun AppExpandedPlayer(
    modifier: Modifier = Modifier,
    onCollapse: () -> Unit = {},
    onQueue: () -> Unit = {},
    onAlternativeSource: () -> Unit = {},
    onExpandLyrics: () -> Unit = {},
    /** Something covers the open player, such as the full lyrics. */
    isObscured: Boolean = false,
    audioPlayer: AudioPlayerInterface = koinInject(),
    audioPlayerQueue: AudioPlayerQueue = koinInject(),
    viewModel: NowPlayingViewModel = koinViewModel(),
    lyricsViewModel: LyricsViewModel = koinViewModel(),
    playerOptionsViewModel: PlayerOptionsViewModel = koinViewModel(),
) {
    val player = rememberPlayerUiState(audioPlayer, audioPlayerQueue, observePosition = false)
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val lyrics by lyricsViewModel.uiState.collectAsStateWithLifecycle()
    val options by playerOptionsViewModel.uiState.collectAsStateWithLifecycle()
    val artworkColor by rememberArtworkColor(player.coverModel)
    val onEvent = rememberHapticPlayerEvents(viewModel::onEvent)
    // Pages open beneath the player, so get out of the way.
    val onOpenPage: (PlayerEvent) -> Unit = { event ->
        onEvent(event)
        onCollapse()
    }
    // The shell keeps the player composed while collapsed; the video and the lyrics clock rest meanwhile.
    var isOpen by remember { mutableStateOf(false) }

    val isShown = isOpen && !isObscured

    PlayerOptionDialogs(viewModel = playerOptionsViewModel)

    ExpandedPlayerContent(
        player = player,
        uiState = uiState,
        lyrics = lyrics,
        lyricsClock = if (isShown) lyricsViewModel.clock else remember { MutableStateFlow(LyricsClockAnchor()) },
        canvasUrl =
            lyrics.nowPlayingCanvasUrl.takeIf {
                isShown && lyrics.trackId == (player.currentQueueEntry as? QueueEntry.StreamingTrack)?.track?.id
            },
        artworkColor = artworkColor,
        onEvent = onEvent,
        onArtist = { onOpenPage(PlayerEvent.OpenArtist(it)) },
        onCollapse = onCollapse,
        onLyrics = onExpandLyrics,
        onQueue = onQueue,
        heart = { PlayerHeartButton() },
        timeline = { NowPlayingTimeline(player, uiState.controls.canControlQueue, onEvent, audioPlayer) },
        audioOutput = { AudioOutputButton(side = AnchorSide.Top, alignment = AnchorAlignment.Start) },
        options = {
            NowPlayingOptionsButton(
                expanded = options.isMoreOptionsSheetOpen,
                onExpandedChange = { open ->
                    if (open) playerOptionsViewModel.showMoreOptionsSheet() else playerOptionsViewModel.dismissMoreOptionsSheet()
                },
                player = player,
                items =
                    nowPlayingMenuItems(
                        options = nowPlayingOptions(uiState.controls),
                        download = uiState.download,
                        sleepTimerRemainingMs = options.sleepTimerRemainingMs,
                    ) { option ->
                        when (option) {
                            NowPlayingOption.AddToPlaylist -> onEvent(PlayerEvent.Track(TrackOptionsAction.AddToPlaylist))
                            NowPlayingOption.StartRadio -> onEvent(PlayerEvent.Track(TrackOptionsAction.StartRadio))
                            NowPlayingOption.Share -> onEvent(PlayerEvent.Track(TrackOptionsAction.Share))
                            NowPlayingOption.Download -> viewModel.download()
                            NowPlayingOption.GoToAlbum -> onOpenPage(PlayerEvent.OpenAlbum)
                            is NowPlayingOption.GoToArtist -> onOpenPage(PlayerEvent.OpenArtist(option.id))
                            NowPlayingOption.AlternativeSource -> onAlternativeSource()
                            NowPlayingOption.SleepTimer -> playerOptionsViewModel.showSleepTimerDialog()
                            NowPlayingOption.Equalizer -> playerOptionsViewModel.showEqualizer()
                            NowPlayingOption.Details -> playerOptionsViewModel.showTrackDetails()
                        }
                    },
            )
        },
        modifier =
            modifier.onGloballyPositioned { coordinates ->
                isOpen = coordinates.size.height > 0 &&
                    coordinates.boundsInWindow().height > coordinates.size.height / 2f
            },
    )
}

@Composable
internal fun ExpandedPlayerContent(
    player: PlayerUiState,
    uiState: NowPlayingUiState,
    lyrics: LyricsUiState,
    lyricsClock: StateFlow<LyricsClockAnchor>,
    canvasUrl: String?,
    artworkColor: Color?,
    onEvent: (PlayerEvent) -> Unit,
    onArtist: (String) -> Unit,
    onCollapse: () -> Unit,
    onLyrics: () -> Unit,
    onQueue: () -> Unit,
    heart: @Composable () -> Unit,
    timeline: @Composable () -> Unit,
    audioOutput: @Composable () -> Unit,
    options: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val root = AppComponents.slot(PlayersSlots.ExpandedPlayerRoot)[AppState.Default]
    val layout = AppComponents.slot(NowPlayingSlots.Layout)[AppState.Default]
    val art = AppComponents.slot(PlayersSlots.ExpandedPlayerArtwork)[AppState.Default]
    val info = AppComponents.slot(PlayersSlots.ExpandedPlayerInfo)[AppState.Default]
    val transport = AppComponents.slot(PlayersSlots.ExpandedPlayerTransport)[AppState.Default]
    val lyricsLook = AppComponents.slot(PlayersSlots.ExpandedPlayerLyrics)[AppState.Default]

    // The artwork and the title below it move together.
    val swipe = rememberPlayerSwipe(player, uiState.controls.canControlQueue && uiState.controls.hasTrack, onEvent)
    val artwork: @Composable (Modifier) -> Unit = { artworkModifier ->
        SwipePager(swipe, artworkModifier, spacing = layout.paneSpacing) { entry ->
            val isCurrent = entry == player.currentQueueEntry
            NowPlayingArtwork(
                player = if (isCurrent) player else player.showing(entry),
                canvasUrl = canvasUrl.takeIf { isCurrent },
                shape = art.shape,
                background = art.background,
            )
        }
    }
    val controls: @Composable ColumnScope.(titleLines: Int) -> Unit = { titleLines ->
        Row(
            modifier = Modifier.fillMaxWidth().overhang(0.dp, layout.iconOverhang).padding(info.rowPadding),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SwipePager(
                swipe = swipe,
                modifier = Modifier.weight(1f).clipToBounds(),
                spacing = layout.paneSpacing,
                accessibilityActions = false,
            ) { entry ->
                val shown = if (entry == player.currentQueueEntry) player else player.showing(entry)
                Column {
                    Text(shown.title, style = info.titleStyle, maxLines = titleLines, overflow = TextOverflow.Ellipsis)
                    PlayerArtistsText(
                        artists = shown.artistList,
                        onArtistClick = onArtist,
                        style = info.artistStyle,
                        color = info.artistStyle.color,
                    )
                }
            }
            heart()
        }
        Column(Modifier.padding(transport.seekPadding)) { timeline() }
        NowPlayingTransport(player, uiState.controls, onEvent, Modifier.overhang(layout.iconOverhang).padding(transport.controlsPadding))
        ActionRow(
            hasLyrics = lyrics.isLoading || lyrics.lines.isNotEmpty() || lyrics.error != null,
            onLyrics = onLyrics,
            onQueue = onQueue,
            audioOutput = audioOutput,
            modifier = Modifier.overhang(layout.iconOverhang),
        )
    }

    val scroll = rememberScrollState()
    BoxWithConstraints(modifier.fillMaxSize()) {
        val sideBySide = maxWidth > maxHeight
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .appBackground()
                .artworkBackdrop(artworkColor, mutedOnWash = sideBySide) { scroll.value }
                .windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
            val viewport = maxHeight
            val showsLyrics = lyrics.lines.isNotEmpty()
            // Larger text needs more room before the artwork has nothing left to give.
            val fontScale = LocalDensity.current.fontScale.coerceIn(1f, 1.5f)
            val minHeight = (if (sideBySide) layout.minWidePageHeight else layout.minPageHeight) * fontScale
            val peek by animateDpAsState(
                targetValue = if (showsLyrics && viewport - layout.lyricsPeek >= layout.twoLineTitleHeight) layout.lyricsPeek else 0.dp,
                animationSpec = if (LocalReducedMotion.current) snap() else spring(),
                label = "lyricsPeek",
            )
            val pageHeight = maxOf(viewport - peek, minHeight)

            Column(
                modifier = Modifier.fillMaxSize().verticalScroll(scroll).padding(root.contentPadding),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Column(
                    modifier =
                        Modifier
                            .then(if (sideBySide) Modifier.fillMaxWidth() else Modifier.widthIn(max = layout.maxContentWidth))
                            .height(pageHeight),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    PlayerHeader(uiState, onCollapse, options, Modifier.overhang(layout.iconOverhang).padding(top = root.topSpacing))
                    if (sideBySide) {
                        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(art.padding)) {
                            val artSize = minOf(maxWidth * layout.paneArtworkFraction, maxHeight)
                            Row(
                                modifier = Modifier.fillMaxSize(),
                                horizontalArrangement = Arrangement.spacedBy(layout.paneSpacing, Alignment.CenterHorizontally),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                artwork(Modifier.size(artSize))
                                Column(
                                    modifier = Modifier.weight(1f, fill = false).widthIn(max = layout.maxContentWidth).fillMaxHeight(),
                                    verticalArrangement = Arrangement.Center,
                                ) { controls(1) }
                            }
                        }
                    } else {
                        BoxWithConstraints(
                            modifier = Modifier.weight(1f).fillMaxWidth().padding(art.padding),
                            contentAlignment = Alignment.Center,
                        ) {
                            artwork(Modifier.size(minOf(maxWidth * art.widthFraction, maxHeight)))
                        }
                        controls(if (pageHeight >= layout.twoLineTitleHeight) 2 else 1)
                    }
                }
                if (showsLyrics) {
                    LyricsPreviewCard(
                        lyrics = lyrics,
                        clock = lyricsClock,
                        onExpand = onLyrics,
                        modifier =
                            Modifier
                                .widthIn(max = layout.maxContentWidth)
                                .fillMaxWidth()
                                .padding(lyricsLook.outerPadding),
                    )
                }
            }
        }
    }
}

/** Swiping between the shown track and the ones around it in the queue. */
@Composable
internal fun rememberPlayerSwipe(
    player: PlayerUiState,
    enabled: Boolean,
    onEvent: (PlayerEvent) -> Unit,
): SwipeToSkipState<QueueEntry?> =
    rememberSwipeToSkip(
        current = player.currentQueueEntry,
        previous = player.neighbours.previous,
        next = player.neighbours.next,
        key = { it.swipeKey },
        skippedBack = player.skippedBack,
        enabled = enabled,
        onEvent = onEvent,
    )

/** What tells one queue entry from the next while swiping; streamed ones may not have a url yet. */
internal val QueueEntry.swipeKey: String
    get() =
        when (this) {
            is QueueEntry.StreamingTrack -> track.id.ifBlank { url }
            is QueueEntry.LocalTrack -> url
        }

@Composable
private fun PlayerHeader(
    uiState: NowPlayingUiState,
    onCollapse: () -> Unit,
    options: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val root = AppComponents.slot(PlayersSlots.ExpandedPlayerRoot)[AppState.Default]
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        MillenniumIconButton(onClick = onCollapse, style = MillenniumIconButtonStyle.Quiet) {
            AppIcon(
                Iconsax.IconsaxArrowDown4,
                contentDescription = stringResource(Res.string.player_collapse_content_description),
            )
        }
        PlayingFromLabel(uiState.playingFrom, root.headerStyle, TextAlign.Center, Modifier.weight(1f))
        options()
    }
}

@Composable
private fun ActionRow(
    hasLyrics: Boolean,
    onLyrics: () -> Unit,
    onQueue: () -> Unit,
    audioOutput: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val look = AppComponents.slot(NowPlayingSlots.Actions)[AppState.Default]
    Row(
        modifier = modifier.fillMaxWidth().padding(look.padding),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box { audioOutput() }
        Row {
            ActionButton(Iconsax.IconsaxMusic, stringResource(Res.string.player_lyrics), look.iconSize, look.tint, onLyrics, hasLyrics)
            ActionButton(Iconsax.IconsaxMusicFilter, stringResource(Res.string.queue_title), look.iconSize, look.tint, onQueue)
        }
    }
}

@Composable
private fun ActionButton(
    icon: ImageVector,
    label: String,
    iconSize: Dp,
    tint: Color,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    MillenniumIconButton(onClick = onClick, enabled = enabled, style = MillenniumIconButtonStyle.Quiet) {
        AppIcon(icon, contentDescription = label, size = iconSize, tint = tint)
    }
}

@Composable
private fun LyricsPreviewCard(
    lyrics: LyricsUiState,
    clock: StateFlow<LyricsClockAnchor>,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val look = AppComponents.slot(PlayersSlots.ExpandedPlayerLyrics)[AppState.Default]
    val scale = AppComponents.slot(NowPlayingSlots.Lyrics)[AppState.Default].previewScale
    val settings =
        remember(lyrics.settings, scale) {
            lyrics.settings.copy(sizePercent = (lyrics.settings.sizePercent * scale).toInt())
        }
    val expandLabel = stringResource(Res.string.player_expand_lyrics_content_description)
    MillenniumCard(
        modifier = modifier.clickable(onClickLabel = expandLabel, onClick = onExpand),
        contentPadding = look.contentPadding,
        contentSpacing = look.contentSpacing,
        shadowElevation = look.shadowElevation,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(Res.string.player_lyrics), style = look.titleStyle)
            // The whole card opens the lyrics; the icon only says so.
            AppIcon(Iconsax.IconsaxArrowSquareUp, contentDescription = null, tint = look.iconTint)
        }
        LyricsView(
            lines = lyrics.lines,
            focusIndex = lyrics.focusIndex,
            activeIndices = lyrics.activeIndices,
            clock = clock,
            settings = settings,
            songwriters = lyrics.songwriters,
            attribution = lyrics.attribution,
            // Preview is a peek, not a remote: a tap on a line opens the full screen.
            onSeek = { onExpand() },
            modifier = Modifier.fillMaxWidth().height(look.previewHeight),
        )
    }
}
