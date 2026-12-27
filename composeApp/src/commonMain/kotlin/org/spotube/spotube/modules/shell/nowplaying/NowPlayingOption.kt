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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import coil3.compose.AsyncImage
import com.composeunstyled.AnchorAlignment
import com.composeunstyled.AnchorSide
import com.composeunstyled.Text
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.spotube.core.playback.PlayerControls
import org.spotube.spotube.core.ui.component.AdaptiveDropdownBottomSheet
import org.spotube.spotube.core.ui.component.AdaptiveMenuItem
import org.spotube.spotube.core.ui.component.HeaderDisplayMode
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.ContentSlots
import org.spotube.spotube.modules.downloads.DownloadItem
import org.spotube.spotube.modules.downloads.DownloadStatus
import org.spotube.spotube.modules.shell.PlayerUiState
import org.spotube.spotube.modules.shell.formatRemainingTime
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.Iconsax3DotsMore
import org.spotube.spotube.resources.iconsax.IconsaxCd
import org.spotube.spotube.resources.iconsax.IconsaxCheckCircle
import org.spotube.spotube.resources.iconsax.IconsaxDirectboxReceive
import org.spotube.spotube.resources.iconsax.IconsaxInformation
import org.spotube.spotube.resources.iconsax.IconsaxMoon
import org.spotube.spotube.resources.iconsax.IconsaxMusicCircle
import org.spotube.spotube.resources.iconsax.IconsaxMusicPlaylist
import org.spotube.spotube.resources.iconsax.IconsaxRefreshRight
import org.spotube.spotube.resources.iconsax.IconsaxShare
import org.spotube.spotube.resources.iconsax.IconsaxVerticalSetting
import org.spotube.spotube.resources.iconsax.SwapHorizontal2
import org.spotube.spotube.resources.iconsax.User
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.downloads_status_downloading
import spotube.composeapp.generated.resources.downloads_status_queued
import spotube.composeapp.generated.resources.now_playing_download_retry
import spotube.composeapp.generated.resources.now_playing_go_to_artist
import spotube.composeapp.generated.resources.now_playing_go_to_artist_named
import spotube.composeapp.generated.resources.now_playing_sleep_timer_running
import spotube.composeapp.generated.resources.player_alternative_source
import spotube.composeapp.generated.resources.player_download
import spotube.composeapp.generated.resources.player_download_status_downloaded
import spotube.composeapp.generated.resources.player_equalizer
import spotube.composeapp.generated.resources.player_go_to_album
import spotube.composeapp.generated.resources.player_options_content_description
import spotube.composeapp.generated.resources.player_sleep_timer
import spotube.composeapp.generated.resources.player_track_details
import spotube.composeapp.generated.resources.track_options_add_to_playlist
import spotube.composeapp.generated.resources.track_options_share
import spotube.composeapp.generated.resources.track_options_start_radio

/** One entry of the Now Playing menu. */
internal sealed interface NowPlayingOption {
    data object AddToPlaylist : NowPlayingOption

    data object Download : NowPlayingOption

    data object StartRadio : NowPlayingOption

    data object GoToAlbum : NowPlayingOption

    /** [name] is set when the track has several artists to choose from. */
    data class GoToArtist(
        val id: String,
        val name: String?,
    ) : NowPlayingOption

    data object Share : NowPlayingOption

    data object AlternativeSource : NowPlayingOption

    data object SleepTimer : NowPlayingOption

    data object Equalizer : NowPlayingOption

    data object Details : NowPlayingOption
}

/** What the menu offers for the shown track: only what can be done with it. */
internal fun nowPlayingOptions(controls: PlayerControls): List<NowPlayingOption> =
    buildList {
        val track = controls.track
        if (track != null) {
            add(NowPlayingOption.AddToPlaylist)
            add(NowPlayingOption.Download)
            // It replaces or extends the queue, which is the host's in a jam.
            if (controls.canControlQueue) add(NowPlayingOption.StartRadio)
        }
        if (controls.canOpenAlbum) add(NowPlayingOption.GoToAlbum)
        val artists =
            track
                ?.artists
                .orEmpty()
                .filter { it.id.isNotBlank() }
                .distinctBy { it.id }
        artists.forEach { add(NowPlayingOption.GoToArtist(it.id, it.name.takeIf { artists.size > 1 })) }
        if (track != null) {
            if (!track.externalUri.isNullOrBlank()) add(NowPlayingOption.Share)
            add(NowPlayingOption.AlternativeSource)
        }
        if (controls.hasTrack) add(NowPlayingOption.SleepTimer)
        add(NowPlayingOption.Equalizer)
        if (track != null) add(NowPlayingOption.Details)
    }

@Composable
internal fun nowPlayingMenuItems(
    options: List<NowPlayingOption>,
    download: DownloadItem?,
    sleepTimerRemainingMs: Long?,
    onOption: (NowPlayingOption) -> Unit,
): List<AdaptiveMenuItem> =
    options.map { option ->
        val onClick = { onOption(option) }
        when (option) {
            NowPlayingOption.AddToPlaylist -> {
                AdaptiveMenuItem(Iconsax.IconsaxMusicPlaylist, stringResource(Res.string.track_options_add_to_playlist), onClick)
            }

            NowPlayingOption.Download -> {
                downloadItem(download, onClick)
            }

            NowPlayingOption.StartRadio -> {
                AdaptiveMenuItem(Iconsax.IconsaxMusicCircle, stringResource(Res.string.track_options_start_radio), onClick)
            }

            NowPlayingOption.GoToAlbum -> {
                AdaptiveMenuItem(Iconsax.IconsaxCd, stringResource(Res.string.player_go_to_album), onClick)
            }

            is NowPlayingOption.GoToArtist -> {
                AdaptiveMenuItem(
                    icon = Iconsax.User,
                    label =
                        option.name?.let { stringResource(Res.string.now_playing_go_to_artist_named, it) }
                            ?: stringResource(Res.string.now_playing_go_to_artist),
                    onClick = onClick,
                )
            }

            NowPlayingOption.Share -> {
                AdaptiveMenuItem(Iconsax.IconsaxShare, stringResource(Res.string.track_options_share), onClick)
            }

            NowPlayingOption.AlternativeSource -> {
                AdaptiveMenuItem(Iconsax.SwapHorizontal2, stringResource(Res.string.player_alternative_source), onClick)
            }

            NowPlayingOption.SleepTimer -> {
                AdaptiveMenuItem(
                    icon = Iconsax.IconsaxMoon,
                    label = stringResource(Res.string.player_sleep_timer),
                    subtitle = sleepTimerRemainingMs?.let { stringResource(Res.string.now_playing_sleep_timer_running, formatRemainingTime(it)) },
                    onClick = onClick,
                )
            }

            NowPlayingOption.Equalizer -> {
                AdaptiveMenuItem(Iconsax.IconsaxVerticalSetting, stringResource(Res.string.player_equalizer), onClick)
            }

            NowPlayingOption.Details -> {
                AdaptiveMenuItem(Iconsax.IconsaxInformation, stringResource(Res.string.player_track_details), onClick)
            }
        }
    }

@Composable
private fun downloadItem(
    download: DownloadItem?,
    onClick: () -> Unit,
): AdaptiveMenuItem =
    when (val status = download?.status) {
        null -> {
            AdaptiveMenuItem(Iconsax.IconsaxDirectboxReceive, stringResource(Res.string.player_download), onClick)
        }

        DownloadStatus.Completed -> {
            AdaptiveMenuItem(Iconsax.IconsaxCheckCircle, stringResource(Res.string.player_download_status_downloaded), onClick, enabled = false)
        }

        DownloadStatus.Queued -> {
            AdaptiveMenuItem(Iconsax.IconsaxDirectboxReceive, stringResource(Res.string.downloads_status_queued), onClick, enabled = false)
        }

        DownloadStatus.Downloading -> {
            AdaptiveMenuItem(
                icon = Iconsax.IconsaxDirectboxReceive,
                label = stringResource(Res.string.downloads_status_downloading, (download.progress.coerceIn(0f, 1f) * 100).toInt()),
                onClick = onClick,
                enabled = false,
            )
        }

        DownloadStatus.Cancelled, is DownloadStatus.Failed -> {
            AdaptiveMenuItem(
                icon = Iconsax.IconsaxRefreshRight,
                label = stringResource(Res.string.now_playing_download_retry),
                subtitle = download.errorMessage ?: (status as? DownloadStatus.Failed)?.error,
                onClick = onClick,
            )
        }
    }

/** The menu button and its menu: a sheet on phones, a dropdown on larger windows. */
@Composable
internal fun NowPlayingOptionsButton(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    player: PlayerUiState,
    items: List<AdaptiveMenuItem>,
) {
    AdaptiveDropdownBottomSheet(
        expanded = expanded,
        onExpandedChange = onExpandedChange,
        items = items,
        side = AnchorSide.Bottom,
        alignment = AnchorAlignment.End,
        headerDisplayMode = HeaderDisplayMode.OnlyInBottomSheet,
        header = { NowPlayingOptionsHeader(player) },
        trigger = { open ->
            MillenniumIconButton(onClick = open, style = MillenniumIconButtonStyle.Quiet) {
                AppIcon(Iconsax.Iconsax3DotsMore, contentDescription = stringResource(Res.string.player_options_content_description))
            }
        },
    )
}

/** The shown track atop the sheet, in the look of the track menus' header. */
@Composable
private fun NowPlayingOptionsHeader(player: PlayerUiState) {
    val look = AppComponents.slot(ContentSlots.TrackOptions)[AppState.Default]
    Row(
        modifier = Modifier.fillMaxWidth().padding(look.headerPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(look.headerSpacing),
    ) {
        player.coverModel?.let { cover ->
            AsyncImage(
                model = cover,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(look.headerArtworkSize).clip(look.headerArtworkShape),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(player.title, style = look.headerTitleStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(player.artists, style = look.headerArtistStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (player.album.isNotBlank()) {
                Text(player.album, style = look.headerAlbumStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
