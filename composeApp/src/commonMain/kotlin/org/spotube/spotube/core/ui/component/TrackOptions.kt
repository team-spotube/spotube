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

package org.spotube.spotube.core.ui.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.composeunstyled.SheetDetent
import com.composeunstyled.Text
import com.composeunstyled.rememberModalBottomSheetState
import compose.icons.FeatherIcons
import compose.icons.feathericons.CheckSquare
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.millennium.composables.MillenniumModalBottomSheet
import org.spotube.millennium.composables.MillenniumSeparator
import org.spotube.plugin_interfaces.plugin_apis.metadata.artist.MetadataArtist
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.ui.image.artworkModel
import org.spotube.spotube.core.ui.misc.shimmerApply
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.CollectionsSlots
import org.spotube.spotube.core.ui.theming.engine.ContentSlots
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.Iconsax3DotsMore
import org.spotube.spotube.resources.iconsax.IconsaxAddSquare
import org.spotube.spotube.resources.iconsax.IconsaxCd
import org.spotube.spotube.resources.iconsax.IconsaxDirectboxReceive
import org.spotube.spotube.resources.iconsax.IconsaxHeart
import org.spotube.spotube.resources.iconsax.IconsaxHeart2
import org.spotube.spotube.resources.iconsax.IconsaxMusicCircle
import org.spotube.spotube.resources.iconsax.IconsaxMusicPlaylist
import org.spotube.spotube.resources.iconsax.IconsaxMusicSquareRemove
import org.spotube.spotube.resources.iconsax.IconsaxMusicSquareRemoveFilled
import org.spotube.spotube.resources.iconsax.IconsaxNext
import org.spotube.spotube.resources.iconsax.IconsaxShare
import org.spotube.spotube.resources.iconsax.User
import spotube.composeapp.generated.resources.*

sealed interface TrackOptionsAction {
    data object AddToJam : TrackOptionsAction

    data object StartRadio : TrackOptionsAction

    data object PlayNext : TrackOptionsAction

    data object AddToQueue : TrackOptionsAction

    data object RemoveFromQueue : TrackOptionsAction

    data object ToggleFavorite : TrackOptionsAction

    data object AddToPlaylist : TrackOptionsAction

    data object RemoveFromPlaylist : TrackOptionsAction

    data object Download : TrackOptionsAction

    data object ToggleBlacklist : TrackOptionsAction

    data object Share : TrackOptionsAction
}

data class TrackOptionsState(
    val isInQueue: Boolean = false,
    val isCurrentlyPlaying: Boolean = false,
    val isFavorite: Boolean = false,
    val isBlacklisted: Boolean = false,
    val canRemoveFromPlaylist: Boolean = false,
)

data class TrackOptionsContext(
    val currentTrackId: String? = null,
    val queueTrackIds: Set<String> = emptySet(),
    val savedTrackIds: Set<String> = emptySet(),
    val blacklistedTrackIds: Set<String> = emptySet(),
    val blacklistedArtistIds: Set<String> = emptySet(),
    val forceFavorite: Boolean = false,
) {
    fun stateFor(track: MetadataTrack): TrackOptionsState =
        TrackOptionsState(
            isInQueue = track.id in queueTrackIds,
            isCurrentlyPlaying = track.id == currentTrackId,
            isFavorite = forceFavorite || track.id in savedTrackIds,
            isBlacklisted =
                track.id in blacklistedTrackIds ||
                    track.artists.any { it.id in blacklistedArtistIds },
        )
}

/** How many "Go to artist" entries a menu lists; more would push the rest of it off screen. */
private const val MAX_ARTIST_ENTRIES = 3

@Composable
fun TrackOptions(
    track: MetadataTrack,
    state: TrackOptionsState,
    onAction: (TrackOptionsAction) -> Unit,
    onAlbumClick: () -> Unit,
    modifier: Modifier = Modifier,
    isInJam: Boolean = false,
    isJamGuest: Boolean = false,
    onArtistClick: ((MetadataArtist.Basic) -> Unit)? = null,
    onSelect: (() -> Unit)? = null,
    showGoToAlbum: Boolean = true,
) {
    AdaptiveDropdownBottomSheet(
        items =
            buildTrackMenuItems(
                track = track,
                state = state,
                onAction = onAction,
                onAlbumClick = onAlbumClick,
                isInJam = isInJam,
                isJamGuest = isJamGuest,
                onArtistClick = onArtistClick,
                onSelect = onSelect,
                showGoToAlbum = showGoToAlbum,
            ),
        menuMinWidth = AppComponents.slot(CollectionsSlots.TrackSurface)[AppState.Default].menuWidth,
        menuMaxHeight = AppComponents.slot(CollectionsSlots.TrackSurface)[AppState.Default].menuMaxHeight,
        trigger = { onClick ->
            MillenniumIconButton(
                onClick = onClick,
                style = MillenniumIconButtonStyle.Quiet,
            ) {
                AppIcon(
                    imageVector = Iconsax.Iconsax3DotsMore,
                    contentDescription = stringResource(Res.string.track_options_title),
                    modifier = Modifier.shimmerApply(),
                )
            }
        },
        headerDisplayMode = HeaderDisplayMode.OnlyInBottomSheet,
        header = { TrackOptionsSheetHeader(track = track) },
        modifier = modifier,
    )
}

@Composable
fun TrackOptionsBottomSheet(
    track: MetadataTrack,
    state: TrackOptionsState,
    onDismiss: () -> Unit,
    onAction: (TrackOptionsAction) -> Unit,
    onAlbumClick: () -> Unit,
    isInJam: Boolean = false,
    isJamGuest: Boolean = false,
    onArtistClick: ((MetadataArtist.Basic) -> Unit)? = null,
    onSelect: (() -> Unit)? = null,
    showGoToAlbum: Boolean = true,
) {
    val sheetState =
        rememberModalBottomSheetState(
            initialDetent = SheetDetent.Hidden,
            detents = listOf(SheetDetent.Hidden, SheetDetent.FullyExpanded),
        )
    var hasExpanded by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        sheetState.targetDetent = SheetDetent.FullyExpanded
    }
    LaunchedEffect(sheetState.currentDetent) {
        if (sheetState.currentDetent != SheetDetent.Hidden) {
            hasExpanded = true
        } else if (hasExpanded) {
            onDismiss()
        }
    }
    val dismissAnimated = { sheetState.targetDetent = SheetDetent.Hidden }
    val look = AppComponents.slot(ContentSlots.TrackOptions)[AppState.Default]
    val items =
        buildTrackMenuItems(
            track = track,
            state = state,
            onAction = onAction,
            onAlbumClick = onAlbumClick,
            isInJam = isInJam,
            isJamGuest = isJamGuest,
            onArtistClick = onArtistClick,
            onSelect = onSelect,
            showGoToAlbum = showGoToAlbum,
        )
    MillenniumModalBottomSheet(
        state = sheetState,
        modifier = Modifier.statusBarsPadding(),
        contentPadding = look.sheetPadding,
        contentSpacing = look.sheetSpacing,
    ) {
        TrackOptionsSheetContent(
            track = track,
            items =
                items.map { item ->
                    item.copy(onClick = {
                        item.onClick()
                        dismissAnimated()
                    })
                },
        )
    }
}

/** The sheet's body: the track, then its actions in groups. */
@Composable
internal fun TrackOptionsSheetContent(
    track: MetadataTrack,
    items: List<AdaptiveMenuItem>,
) {
    val look = AppComponents.slot(ContentSlots.TrackOptions)[AppState.Default]
    Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding()) {
        TrackOptionsSheetHeader(track = track)
        MillenniumSeparator()

        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(look.listPadding),
            verticalArrangement = Arrangement.spacedBy(look.itemSpacing),
        ) {
            items.forEach { item ->
                if (item.dividerBefore) MillenniumSeparator()
                val color =
                    if (item.enabled) {
                        look.labelStyle.color
                    } else {
                        look.labelStyle.color.copy(alpha = look.disabledAlpha)
                    }
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clickable(enabled = item.enabled, onClick = item.onClick)
                            .padding(look.itemPadding),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(look.itemGap),
                ) {
                    item.icon?.let { icon ->
                        AppIcon(
                            imageVector = icon,
                            contentDescription = null,
                            modifier = Modifier.size(look.iconSize),
                            tint = color,
                        )
                    } ?: Spacer(modifier = Modifier.size(look.iconSize))
                    Text(
                        text = item.label,
                        style = look.labelStyle,
                        color = color,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
fun TrackOptionsSheetHeader(track: MetadataTrack) {
    val look = AppComponents.slot(ContentSlots.TrackOptions)[AppState.Default]
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(look.headerPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(look.headerSpacing),
    ) {
        AsyncImage(
            model = track.artworkModel(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier =
                Modifier
                    .size(look.headerArtworkSize)
                    .clip(look.headerArtworkShape),
        )

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = look.headerTitleStyle,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = track.artists.joinToString(", ") { it.name },
                style = look.headerArtistStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            track.album?.let { album ->
                Text(
                    text = album.title,
                    style = look.headerAlbumStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * The track menu in groups, most used first: playing it, keeping it, going somewhere, everything else.
 * Entries that would do nothing are left out.
 */
@Composable
internal fun buildTrackMenuItems(
    track: MetadataTrack,
    state: TrackOptionsState,
    onAction: (TrackOptionsAction) -> Unit,
    onAlbumClick: () -> Unit,
    isInJam: Boolean = false,
    isJamGuest: Boolean = false,
    onArtistClick: ((MetadataArtist.Basic) -> Unit)? = null,
    onSelect: (() -> Unit)? = null,
    showGoToAlbum: Boolean = true,
): List<AdaptiveMenuItem> {
    fun item(
        icon: androidx.compose.ui.graphics.vector.ImageVector,
        label: String,
        action: TrackOptionsAction,
    ) = AdaptiveMenuItem(icon = icon, label = label, onClick = { onAction(action) })

    val playback =
        buildList {
            if (isInJam) {
                add(
                    item(
                        Iconsax.IconsaxAddSquare,
                        stringResource(Res.string.track_options_add_to_jam),
                        TrackOptionsAction.AddToJam,
                    ),
                )
            }
            // A guest's queue is the shared jam queue — mutating it locally is not
            // allowed, so queue actions are replaced by "Add to Jam".
            if (!isJamGuest) {
                if (!state.isCurrentlyPlaying) {
                    add(
                        item(
                            Iconsax.IconsaxNext,
                            stringResource(
                                if (state.isInQueue) {
                                    Res.string.track_options_move_to_next
                                } else {
                                    Res.string.track_options_play_next
                                },
                            ),
                            TrackOptionsAction.PlayNext,
                        ),
                    )
                }
                if (!state.isInQueue) {
                    add(
                        item(
                            Iconsax.IconsaxAddSquare,
                            stringResource(Res.string.player_add_to_queue_content_description),
                            TrackOptionsAction.AddToQueue,
                        ),
                    )
                } else {
                    add(
                        item(
                            Iconsax.IconsaxMusicSquareRemove,
                            stringResource(Res.string.track_options_remove_from_queue),
                            TrackOptionsAction.RemoveFromQueue,
                        ),
                    )
                }
                add(
                    item(
                        Iconsax.IconsaxMusicCircle,
                        stringResource(Res.string.track_options_start_radio),
                        TrackOptionsAction.StartRadio,
                    ),
                )
            }
        }

    val library =
        buildList {
            add(
                item(
                    if (state.isFavorite) Iconsax.IconsaxHeart2 else Iconsax.IconsaxHeart,
                    stringResource(
                        if (state.isFavorite) {
                            Res.string.track_options_remove_from_favorites
                        } else {
                            Res.string.track_options_save_as_favorite
                        },
                    ),
                    TrackOptionsAction.ToggleFavorite,
                ),
            )
            add(
                item(
                    Iconsax.IconsaxMusicPlaylist,
                    stringResource(Res.string.track_options_add_to_playlist),
                    TrackOptionsAction.AddToPlaylist,
                ),
            )
            if (state.canRemoveFromPlaylist) {
                add(
                    item(
                        Iconsax.IconsaxMusicSquareRemove,
                        stringResource(Res.string.track_options_remove_from_playlist),
                        TrackOptionsAction.RemoveFromPlaylist,
                    ),
                )
            }
            add(
                item(
                    Iconsax.IconsaxDirectboxReceive,
                    stringResource(Res.string.track_options_download),
                    TrackOptionsAction.Download,
                ),
            )
        }

    val places =
        buildList {
            if (showGoToAlbum && track.album != null) {
                add(
                    AdaptiveMenuItem(
                        icon = Iconsax.IconsaxCd,
                        label = stringResource(Res.string.player_go_to_album),
                        onClick = onAlbumClick,
                    ),
                )
            }
            if (onArtistClick != null) {
                track.artists.take(MAX_ARTIST_ENTRIES).forEach { artist ->
                    add(
                        AdaptiveMenuItem(
                            icon = Iconsax.User,
                            label = stringResource(Res.string.track_options_go_to_named_artist, artist.name),
                            onClick = { onArtistClick(artist) },
                        ),
                    )
                }
            }
        }

    val rest =
        buildList {
            if (onSelect != null) {
                add(
                    AdaptiveMenuItem(
                        icon = FeatherIcons.CheckSquare,
                        label = stringResource(Res.string.track_select),
                        onClick = onSelect,
                    ),
                )
            }
            if (!track.externalUri.isNullOrBlank()) {
                add(item(Iconsax.IconsaxShare, stringResource(Res.string.track_options_share), TrackOptionsAction.Share))
            }
            add(
                item(
                    Iconsax.IconsaxMusicSquareRemoveFilled,
                    stringResource(if (state.isBlacklisted) Res.string.blacklist_remove else Res.string.blacklist_add),
                    TrackOptionsAction.ToggleBlacklist,
                ),
            )
        }

    return listOf(playback, library, places, rest)
        .filter { it.isNotEmpty() }
        .flatMapIndexed { group, items ->
            if (group == 0) items else items.mapIndexed { index, item -> item.copy(dividerBefore = index == 0) }
        }
}
