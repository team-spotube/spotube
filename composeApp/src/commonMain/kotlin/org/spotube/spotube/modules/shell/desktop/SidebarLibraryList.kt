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

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Pin
import com.composables.icons.lucide.PinOff
import com.composeunstyled.Text
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.composables.MillenniumTooltip
import org.spotube.spotube.core.library.CollectionKind
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.core.playback.CollectionPlaybackState
import org.spotube.spotube.core.ui.component.AdaptiveDropdownBottomSheet
import org.spotube.spotube.core.ui.component.AdaptiveMenuItem
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.DesktopSlots
import org.spotube.spotube.core.ui.theming.engine.SidebarLibraryRowProps
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxCd
import org.spotube.spotube.resources.iconsax.IconsaxMusicPlaylist
import org.spotube.spotube.resources.iconsax.IconsaxPause
import org.spotube.spotube.resources.iconsax.IconsaxPlay
import org.spotube.spotube.resources.iconsax.IconsaxVolumeHigh
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.player_pause_content_description
import spotube.composeapp.generated.resources.player_play_content_description
import spotube.composeapp.generated.resources.sidebar_kind_album
import spotube.composeapp.generated.resources.sidebar_kind_local_album
import spotube.composeapp.generated.resources.sidebar_kind_local_playlist
import spotube.composeapp.generated.resources.sidebar_kind_playlist
import spotube.composeapp.generated.resources.sidebar_pin
import spotube.composeapp.generated.resources.sidebar_pinned
import spotube.composeapp.generated.resources.sidebar_playing
import spotube.composeapp.generated.resources.sidebar_unpin
import spotube.composeapp.generated.resources.sidebar_your_library
import kotlin.math.roundToInt

@Composable
internal fun SidebarLibraryHeading() {
    val theme = AppComponents.slot(DesktopSlots.SidebarLibrarySection)[AppState.Default]
    Text(
        stringResource(Res.string.sidebar_your_library),
        style = theme.textStyle,
        modifier = Modifier.padding(theme.padding).semantics { heading() },
    )
}

@Composable
internal fun SidebarLibraryList(
    items: List<SidebarCollection>,
    /** [SidebarCollection.key] of the open page. */
    selectedKey: String?,
    collapsed: Boolean,
    onOpen: (SidebarCollection) -> Unit,
    onTogglePin: (SidebarCollection) -> Unit,
    onTogglePlayback: (SidebarCollection) -> Unit,
) {
    val theme = AppComponents.slot(DesktopSlots.SidebarLibrarySection)[AppState.Default]
    Column(Modifier.fillMaxWidth().padding(theme.listPadding), verticalArrangement = Arrangement.spacedBy(theme.spacing)) {
        items.forEach { item ->
            key(item.key) {
                CollectionRow(
                    item,
                    item.key == selectedKey,
                    collapsed,
                    onOpen = { onOpen(item) },
                    onTogglePin = { onTogglePin(item) },
                    onTogglePlayback = { onTogglePlayback(item) },
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CollectionRow(
    item: SidebarCollection,
    selected: Boolean,
    collapsed: Boolean,
    onOpen: () -> Unit,
    onTogglePin: () -> Unit,
    onTogglePlayback: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val theme = AppComponents.slot(DesktopSlots.SidebarLibraryRow)[interaction.collectAppState(selected)]
    var menuAt by remember { mutableStateOf<Offset?>(null) }
    val kind = stringResource(item.kind.label)
    val description =
        listOfNotNull(
            item.title,
            kind,
            stringResource(Res.string.sidebar_pinned).takeIf { item.isPinned },
            stringResource(Res.string.sidebar_playing).takeIf { item.playback == CollectionPlaybackState.Playing },
        ).joinToString(", ")

    Box(Modifier.fillMaxWidth()) {
        val row: @Composable () -> Unit = {
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(theme.height)
                    .clip(theme.shape)
                    .then(theme.background?.let { Modifier.background(it) } ?: Modifier)
                    .border(theme.borderWidth, theme.borderColor, theme.shape)
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent()
                                if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                                    event.changes.forEach { it.consume() }
                                    menuAt = event.changes.first().position
                                }
                            }
                        }
                    }.onKeyEvent { event ->
                        val opensMenu = event.key == Key.Menu || (event.key == Key.F10 && event.isShiftPressed)
                        if (opensMenu && event.type == KeyEventType.KeyDown) menuAt = Offset.Zero
                        opensMenu
                    }.hoverable(interaction)
                    .combinedClickable(
                        interactionSource = interaction,
                        indication = null,
                        role = Role.Button,
                        onLongClick = { menuAt = Offset.Zero },
                        onClick = onOpen,
                    ).semantics(mergeDescendants = true) { contentDescription = description }
                    .padding(theme.padding),
                horizontalArrangement = if (collapsed) Arrangement.Center else Arrangement.spacedBy(theme.spacing),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CollectionArtwork(item, theme, showIndicator = collapsed)
                if (!collapsed) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            item.title,
                            style = if (item.playback.isCurrent) theme.playingTitleStyle else theme.titleStyle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (item.isPinned) {
                                AppIcon(Lucide.Pin, contentDescription = null, tint = theme.pinTint, modifier = Modifier.size(theme.pinSize))
                            }
                            Text(kind, style = theme.subtitleStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (item.playback == CollectionPlaybackState.Playing) {
                        AppIcon(
                            Iconsax.IconsaxVolumeHigh,
                            contentDescription = null,
                            tint = theme.playingTint,
                            modifier = Modifier.size(theme.indicatorSize),
                        )
                    }
                }
            }
        }
        if (collapsed) MillenniumTooltip(item.title, anchor = row) else row()

        menuAt?.let { point ->
            AdaptiveDropdownBottomSheet(
                expanded = true,
                onExpandedChange = { if (!it) menuAt = null },
                items = collectionMenu(item, onTogglePlayback, onTogglePin),
                passThroughOutsideClicks = true,
                modifier = Modifier.offset { IntOffset(point.x.roundToInt(), point.y.roundToInt()) },
                trigger = { Spacer(Modifier.size(1.dp)) },
            )
        }
    }
}

@Composable
private fun collectionMenu(
    item: SidebarCollection,
    onTogglePlayback: () -> Unit,
    onTogglePin: () -> Unit,
): List<AdaptiveMenuItem> =
    buildList {
        if (item.canPlay) {
            val playing = item.playback == CollectionPlaybackState.Playing
            add(
                AdaptiveMenuItem(
                    icon = if (playing) Iconsax.IconsaxPause else Iconsax.IconsaxPlay,
                    label =
                        stringResource(if (playing) Res.string.player_pause_content_description else Res.string.player_play_content_description),
                    onClick = onTogglePlayback,
                ),
            )
        }
        add(
            AdaptiveMenuItem(
                icon = if (item.isPinned) Lucide.PinOff else Lucide.Pin,
                label = stringResource(if (item.isPinned) Res.string.sidebar_unpin else Res.string.sidebar_pin),
                onClick = onTogglePin,
            ),
        )
    }

@Composable
private fun CollectionArtwork(
    item: SidebarCollection,
    theme: SidebarLibraryRowProps,
    showIndicator: Boolean,
) {
    Box(
        Modifier.size(theme.artworkSize).clip(theme.artworkShape).background(theme.artworkBackground),
        contentAlignment = Alignment.Center,
    ) {
        // Under the picture, so it also stands in for one that fails to load.
        AppIcon(
            if (item.kind == CollectionKind.Album || item.kind == CollectionKind.LocalAlbum) Iconsax.IconsaxCd else Iconsax.IconsaxMusicPlaylist,
            contentDescription = null,
            tint = theme.placeholderTint,
            modifier = Modifier.size(theme.placeholderSize),
        )
        if (item.artwork != null) {
            AsyncImage(item.artwork, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        if (showIndicator && item.playback.isCurrent) {
            Box(Modifier.fillMaxSize().border(theme.borderWidth, theme.playingTint, theme.artworkShape))
        }
    }
}

private val CollectionKind.label
    get() =
        when (this) {
            CollectionKind.Playlist -> Res.string.sidebar_kind_playlist
            CollectionKind.Album -> Res.string.sidebar_kind_album
            CollectionKind.LocalPlaylist -> Res.string.sidebar_kind_local_playlist
            CollectionKind.LocalAlbum -> Res.string.sidebar_kind_local_album
        }

/** The key of the sidebar row [route] belongs to. */
internal fun sidebarKeyOf(route: Any?): String? =
    when (route) {
        is Routes.Playlist -> "${CollectionKind.Playlist}:${route.playlistId}"
        is Routes.Album -> "${CollectionKind.Album}:${route.albumId}"
        is Routes.LocalPlaylist -> "${CollectionKind.LocalPlaylist}:${route.playlistId}"
        is Routes.LocalAlbum -> "${CollectionKind.LocalAlbum}:${route.name}"
        else -> null
    }
