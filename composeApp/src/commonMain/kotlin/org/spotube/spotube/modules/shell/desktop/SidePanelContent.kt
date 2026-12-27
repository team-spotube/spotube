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

package org.spotube.spotube.modules.shell.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import coil3.compose.AsyncImage
import com.composeunstyled.Text
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel
import org.spotube.millennium.composables.MillenniumBarsLoader
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.spotube.core.shortcuts.ShortcutTooltip
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.DesktopSlots
import org.spotube.spotube.core.ui.theming.engine.SidePanelTrackProps
import org.spotube.spotube.modules.lyrics.LyricsClockAnchor
import org.spotube.spotube.modules.lyrics.LyricsUiState
import org.spotube.spotube.modules.lyrics.LyricsView
import org.spotube.spotube.modules.lyrics.LyricsViewModel
import org.spotube.spotube.modules.shell.PlayerArtist
import org.spotube.spotube.modules.shell.PlayerArtistsText
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxArrowSquareUp
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.lyrics_no_lyrics
import spotube.composeapp.generated.resources.panel_details_genres
import spotube.composeapp.generated.resources.panel_details_length
import spotube.composeapp.generated.resources.panel_details_quality_lossless
import spotube.composeapp.generated.resources.panel_details_quality_lossy
import spotube.composeapp.generated.resources.panel_details_released
import spotube.composeapp.generated.resources.panel_details_title
import spotube.composeapp.generated.resources.panel_details_track_number
import spotube.composeapp.generated.resources.panel_lyrics_full_screen
import spotube.composeapp.generated.resources.panel_nothing_playing
import spotube.composeapp.generated.resources.panel_source_local
import spotube.composeapp.generated.resources.panel_source_local_message
import spotube.composeapp.generated.resources.panel_source_none
import spotube.composeapp.generated.resources.panel_source_title
import kotlin.math.roundToInt

@Composable
internal fun LyricsPanel(
    onOpenFullScreen: () -> Unit,
    viewModel: LyricsViewModel = koinViewModel(),
) {
    val state by viewModel.uiState.collectAsState()
    LyricsPanelContent(state, viewModel.clock, viewModel::seekToMs, onOpenFullScreen)
}

@Composable
internal fun LyricsPanelContent(
    state: LyricsUiState,
    clock: StateFlow<LyricsClockAnchor>,
    onSeek: (Long) -> Unit,
    onOpenFullScreen: () -> Unit,
) {
    val slot = AppComponents.slot(DesktopSlots.SidePanelLyrics)
    val theme = slot[AppState.Default]
    when {
        state.isLoading -> {
            Box(Modifier.fillMaxSize(), Alignment.Center) { MillenniumBarsLoader() }
        }

        state.error != null -> {
            PanelMessage(state.error, slot[AppState.Error].messageStyle, theme.messagePadding)
        }

        state.lines.isEmpty() -> {
            PanelMessage(
                stringResource(if (state.trackTitle.isEmpty()) Res.string.panel_nothing_playing else Res.string.lyrics_no_lyrics),
                theme.messageStyle,
                theme.messagePadding,
            )
        }

        else -> {
            Box(Modifier.fillMaxSize()) {
                LyricsView(
                    lines = state.lines,
                    focusIndex = state.focusIndex,
                    activeIndices = state.activeIndices,
                    clock = clock,
                    settings = state.settings.copy(sizePercent = (state.settings.sizePercent * theme.textScale).roundToInt()),
                    songwriters = state.songwriters,
                    attribution = state.attribution,
                    onSeek = onSeek,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(Modifier.align(Alignment.TopEnd)) {
                    val label = stringResource(Res.string.panel_lyrics_full_screen)
                    ShortcutTooltip(label) {
                        MillenniumIconButton(onClick = onOpenFullScreen, style = MillenniumIconButtonStyle.Quiet) {
                            AppIcon(Iconsax.IconsaxArrowSquareUp, contentDescription = label)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PanelMessage(
    text: String,
    style: TextStyle,
    padding: PaddingValues,
) {
    Box(Modifier.fillMaxSize().padding(padding), Alignment.Center) {
        Text(text, style = style, textAlign = TextAlign.Center)
    }
}

/** [alternatives] to the current track's source; on-device tracks have none. */
@Composable
internal fun SourcePanel(
    viewModel: TrackPanelViewModel = koinViewModel(),
    alternatives: @Composable () -> Unit,
) {
    val state by viewModel.uiState.collectAsState()
    if (state.hasTrack && !state.isLocal) {
        alternatives()
    } else {
        val theme = AppComponents.slot(DesktopSlots.SidePanelLyrics)[AppState.Default]
        val message = if (state.isLocal) Res.string.panel_source_local_message else Res.string.panel_nothing_playing
        PanelMessage(stringResource(message), theme.messageStyle, theme.messagePadding)
    }
}

@Composable
internal fun TrackPanel(viewModel: TrackPanelViewModel = koinViewModel()) {
    val state by viewModel.uiState.collectAsState()
    TrackPanelContent(state, viewModel::openAlbum, viewModel::openArtist)
}

@Composable
internal fun TrackPanelContent(
    state: TrackPanelUiState,
    onOpenAlbum: () -> Unit,
    onOpenArtist: (String) -> Unit,
) {
    if (!state.hasTrack) {
        val lyrics = AppComponents.slot(DesktopSlots.SidePanelLyrics)[AppState.Default]
        PanelMessage(stringResource(Res.string.panel_nothing_playing), lyrics.messageStyle, lyrics.messagePadding)
        return
    }
    val theme = AppComponents.slot(DesktopSlots.SidePanelTrack)[AppState.Default]
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(theme.contentPadding),
        verticalArrangement = Arrangement.spacedBy(theme.sectionSpacing),
    ) {
        AsyncImage(
            model = state.artwork,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier =
                Modifier
                    .align(Alignment.CenterHorizontally)
                    .widthIn(max = theme.artworkMaxSize)
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .shadow(theme.artworkElevation, theme.artworkShape)
                    .clip(theme.artworkShape)
                    .background(theme.artworkBackground),
        )
        Column(verticalArrangement = Arrangement.spacedBy(theme.spacing)) {
            Text(state.title, style = theme.titleStyle, maxLines = 3, overflow = TextOverflow.Ellipsis)
            PlayerArtistsText(state.artists, onOpenArtist, theme.artistStyle, theme.artistStyle.color)
            state.album?.let { album ->
                PlayerArtistsText(
                    // A single link, styled and announced like the artists above it.
                    listOf(PlayerArtist(id = album.takeIf { state.canOpenAlbum }, name = album)),
                    onArtistClick = { onOpenAlbum() },
                    style = theme.albumStyle,
                    color = theme.albumStyle.color,
                )
            }
        }
        PanelSection(stringResource(Res.string.panel_source_title), theme) {
            val source = state.source
            when {
                state.isLocal -> {
                    Text(stringResource(Res.string.panel_source_local), style = theme.valueStyle)
                }

                source == null -> {
                    Text(stringResource(Res.string.panel_source_none), style = theme.labelStyle)
                }

                else -> {
                    Column(verticalArrangement = Arrangement.spacedBy(theme.spacing)) {
                        Text(source.title, style = theme.valueStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val about = listOfNotNull(source.artist?.takeIf { it.isNotBlank() }, source.quality?.label())
                        if (about.isNotEmpty()) {
                            Text(about.joinToString(" • "), style = theme.labelStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        if (state.details.isNotEmpty()) {
            PanelSection(stringResource(Res.string.panel_details_title), theme) {
                state.details.forEach { (detail, value) ->
                    Row(horizontalArrangement = Arrangement.spacedBy(theme.rowSpacing)) {
                        Text(stringResource(detail.label), style = theme.labelStyle)
                        Spacer(Modifier.weight(1f))
                        Text(value, style = theme.valueStyle, textAlign = TextAlign.End, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun PanelSection(
    title: String,
    theme: SidePanelTrackProps,
    content: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(theme.rowSpacing)) {
        Text(title, style = theme.sectionTitleStyle, modifier = Modifier.semantics { heading() })
        content()
    }
}

@Composable
private fun StreamQuality.label(): String =
    when (this) {
        is StreamQuality.Lossy -> stringResource(Res.string.panel_details_quality_lossy, codec, kbps)
        is StreamQuality.Lossless -> stringResource(Res.string.panel_details_quality_lossless, codec, kiloHertz)
    }

private val TrackPanelDetail.label
    get() =
        when (this) {
            TrackPanelDetail.Released -> Res.string.panel_details_released
            TrackPanelDetail.TrackNumber -> Res.string.panel_details_track_number
            TrackPanelDetail.Length -> Res.string.panel_details_length
            TrackPanelDetail.Genres -> Res.string.panel_details_genres
        }
