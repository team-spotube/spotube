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

package org.spotube.spotube.modules.shell.player_queue

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.composeunstyled.Text
import kotlinx.coroutines.flow.distinctUntilChanged
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel
import org.spotube.millennium.composables.MillenniumDropdownMenuItem
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.millennium.composables.MillenniumListTile
import org.spotube.millennium.composables.MillenniumSeparator
import org.spotube.millennium.composables.MillenniumTextField
import org.spotube.millennium.composables.MillenniumTooltip
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.jam.JamParticipant
import org.spotube.spotube.core.ui.component.AdaptiveDialogBottomSheet
import org.spotube.spotube.core.ui.component.AdaptiveDropdownBottomSheet
import org.spotube.spotube.core.ui.component.AdaptiveMenuItem
import org.spotube.spotube.core.ui.component.verticalScrollbar
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.DesktopSlots
import org.spotube.spotube.core.ui.theming.engine.PlayersSlots
import org.spotube.spotube.modules.library.playlist.PlaylistFormSheet
import org.spotube.spotube.modules.library.playlist.PlaylistFormSource
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.Iconsax3DotsMore
import org.spotube.spotube.resources.iconsax.IconsaxCd
import org.spotube.spotube.resources.iconsax.IconsaxCloseSquare
import org.spotube.spotube.resources.iconsax.IconsaxDirectboxReceive
import org.spotube.spotube.resources.iconsax.IconsaxDragHandle
import org.spotube.spotube.resources.iconsax.IconsaxMusicPlaylist
import org.spotube.spotube.resources.iconsax.IconsaxMusicSquareRemove
import org.spotube.spotube.resources.iconsax.IconsaxNext
import org.spotube.spotube.resources.iconsax.IconsaxPlay
import org.spotube.spotube.resources.iconsax.IconsaxShare
import org.spotube.spotube.resources.iconsax.IconsaxTrash
import org.spotube.spotube.resources.iconsax.IconsaxUserRemove
import org.spotube.spotube.resources.iconsax.User
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import spotube.composeapp.generated.resources.*
import kotlin.math.roundToInt

@Composable
fun PlayerQueueContent(
    viewModel: PlayerQueueContentViewModel = koinViewModel<PlayerQueueContentViewModel>(),
    modifier: Modifier = Modifier,
    /** False where the surroundings already say "Queue", such as the side panel's tab. */
    showTitle: Boolean = true,
) {
    val state by viewModel.queueContentUiState.collectAsState()
    val saveQueueFormState by viewModel.saveQueueFormState.collectAsState()
    var selectedParticipant by remember { mutableStateOf<JamParticipant?>(null) }

    QueueList(state, viewModel, onParticipantClick = { selectedParticipant = it }, modifier = modifier, showTitle = showTitle)

    selectedParticipant?.let { participant ->
        ParticipantDialog(
            participant = participant,
            isJamHost = state.isJamHost,
            onDismiss = { selectedParticipant = null },
            onKick = { viewModel.kickParticipant(participant.id) },
            onBan = { viewModel.banParticipant(participant.id) },
            onRemoveSuggestions = { viewModel.removeParticipantTracks(participant.id) },
        )
    }

    PlaylistFormSheet(
        visible = state.showSaveQueueDialog,
        formState = saveQueueFormState,
        onDismiss = viewModel::dismissSaveQueueDialog,
        onSubmit = viewModel::saveQueueAsPlaylist,
        onImagePicked = viewModel::onSaveQueueImagePicked,
        showSourceChoice = state.hasStreamingTracks && state.hasLocalTracks,
        defaultSource = if (state.hasStreamingTracks) PlaylistFormSource.Online else PlaylistFormSource.Local,
    )

    if (state.trackPathForLocalPlaylistPicker != null) {
        val title = stringResource(Res.string.local_playlist_picker_title)
        AdaptiveDialogBottomSheet(
            onDismiss = viewModel::dismissAddToPlaylist,
            title = { Text(title, style = AppTheme.typography.titleMedium) },
            dialogTitle = title,
        ) {
            if (state.localPlaylists.isEmpty()) {
                Text(
                    stringResource(Res.string.local_playlist_picker_empty),
                    style = AppTheme.typography.bodyMedium,
                    color = AppTheme.colors.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    state.localPlaylists.forEach { playlist ->
                        MillenniumListTile(
                            onClick = { viewModel.addTrackToLocalPlaylist(playlist.id) },
                            leading = {
                                AppIcon(Iconsax.IconsaxMusicPlaylist, null, tint = AppTheme.colors.primary)
                            },
                            title = { Text(playlist.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            subtitle = {
                                Text(
                                    pluralStringResource(
                                        Res.plurals.library_local_tracks_count,
                                        playlist.trackPaths.size,
                                        playlist.trackPaths.size,
                                    ),
                                    style = AppTheme.typography.bodySmall,
                                    color = AppTheme.colors.onSurfaceVariant,
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}

/** What the rows and the header of the queue can do. */
internal interface QueueActions {
    fun setQueueFilter(query: String)

    fun openSaveQueueDialog()

    fun clearQueue()

    /** The list was scrolled to this row; more of a long queue may have to be loaded. */
    fun onQueueVisibleRangeChanged(lastVisibleRow: Int)

    fun playQueueItem(index: Int)

    fun moveQueueItemNext(fromIndex: Int)

    fun removeQueueItem(index: Int)

    fun openAddToPlaylist(item: QueueItemUi)

    fun downloadTrack(track: MetadataTrack)

    fun shareTrack(track: MetadataTrack)

    fun goToAlbum(albumId: String)

    fun goToArtist(artistId: String)

    fun onDragStart()

    fun onMove(
        fromKey: Any,
        toKey: Any,
    )

    fun onDragStop()
}

@Composable
internal fun QueueList(
    state: QueueContentUiState,
    actions: QueueActions,
    onParticipantClick: (JamParticipant) -> Unit,
    modifier: Modifier = Modifier,
    showTitle: Boolean = true,
) {
    val isFiltered = state.isFiltered
    val isReadOnly = state.isReadOnly
    val queueTheme = AppComponents.slot(PlayersSlots.PlayerQueueRoot)[AppState.Default]

    val lazyListState = rememberLazyListState()
    val hasRows = state.rows.isNotEmpty()
    LaunchedEffect(hasRows) {
        if (hasRows) lazyListState.scrollToItem(state.nowPlayingRow)
    }
    LaunchedEffect(lazyListState, state.hasMore) {
        if (!state.hasMore) return@LaunchedEffect
        snapshotFlow {
            lazyListState.layoutInfo.visibleItemsInfo
                .lastOrNull()
                ?.index ?: -1
        }.distinctUntilChanged()
            .collect { lastVisible ->
                if (lastVisible >= 0) {
                    actions.onQueueVisibleRangeChanged(lastVisible)
                }
            }
    }
    val reorderableLazyListState =
        rememberReorderableLazyListState(
            lazyListState,
            onMove = { from, to ->
                if (isFiltered || isReadOnly) return@rememberReorderableLazyListState
                actions.onMove(from.key, to.key)
            },
        )

    Box(modifier = modifier) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(queueTheme.contentPadding),
            verticalArrangement = Arrangement.spacedBy(queueTheme.spacing),
        ) {
            if (showTitle) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(Res.string.queue_title),
                        style = queueTheme.titleStyle,
                    )
                    QueueCount(state)
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(queueTheme.filterSpacing),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val filterState = rememberTextFieldState(state.filterQuery)
                LaunchedEffect(filterState.text) {
                    actions.setQueueFilter(filterState.text.toString())
                }
                MillenniumTextField(
                    state = filterState,
                    label = "",
                    placeholder = stringResource(Res.string.queue_filter_queue),
                    modifier = Modifier.weight(1f),
                )
                if (state.canSaveAsPlaylist) {
                    MillenniumTooltip(stringResource(Res.string.queue_save_as_playlist)) {
                        MillenniumIconButton(
                            onClick = actions::openSaveQueueDialog,
                            style = MillenniumIconButtonStyle.Quiet,
                        ) {
                            AppIcon(
                                Iconsax.IconsaxMusicPlaylist,
                                contentDescription = stringResource(Res.string.queue_save_as_playlist),
                            )
                        }
                    }
                }
                if (!isReadOnly && state.loadedCount > 0) {
                    MillenniumTooltip(stringResource(Res.string.queue_clear_queue)) {
                        MillenniumIconButton(
                            onClick = actions::clearQueue,
                            style = MillenniumIconButtonStyle.Quiet,
                        ) {
                            AppIcon(
                                Iconsax.IconsaxTrash,
                                contentDescription = stringResource(Res.string.queue_clear_queue),
                            )
                        }
                    }
                }
            }

            if (!showTitle && isFiltered) QueueCount(state)

            if (state.rows.isEmpty()) {
                Text(
                    text = stringResource(Res.string.queue_no_queue_entries),
                    style = queueTheme.emptyStyle,
                )
            } else {
                LazyColumn(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .verticalScrollbar(lazyListState),
                    state = lazyListState,
                    contentPadding = queueTheme.listPadding,
                ) {
                    items(
                        state.rows,
                        key = { it.key },
                        contentType = { it is QueueRow.Heading },
                    ) { row ->
                        val item =
                            when (row) {
                                is QueueRow.Heading -> {
                                    QueueSectionHeading(row.section)
                                    return@items
                                }

                                is QueueRow.Track -> {
                                    row.item
                                }
                            }
                        ReorderableItem(reorderableLazyListState, key = item.id) { isDragging ->
                            QueueItemRow(
                                item = item,
                                reorderScope = if (isFiltered || isReadOnly) null else this,
                                onPlayClick = { actions.playQueueItem(item.originalIndex) },
                                onPlayNextClick = { actions.moveQueueItemNext(item.originalIndex) },
                                onAddToPlaylistClick = { actions.openAddToPlaylist(item) },
                                onDownloadClick = { item.streamingTrack?.let(actions::downloadTrack) },
                                onGoToAlbumClick = {
                                    item.streamingTrack
                                        ?.album
                                        ?.id
                                        ?.takeIf { it.isNotBlank() }
                                        ?.let(actions::goToAlbum)
                                },
                                onGoToArtistClick = {
                                    item.streamingTrack
                                        ?.artists
                                        ?.firstOrNull { it.id.isNotBlank() }
                                        ?.id
                                        ?.let(actions::goToArtist)
                                },
                                onShareClick = { item.streamingTrack?.let(actions::shareTrack) },
                                onRemoveClick = { actions.removeQueueItem(item.originalIndex) },
                                onDragStarted = { actions.onDragStart() },
                                onDragStopped = { actions.onDragStop() },
                                isReadOnly = isReadOnly,
                                enabled = !isReadOnly,
                                onParticipantClick = onParticipantClick,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QueueCount(state: QueueContentUiState) {
    if (state.loadedCount > 0) {
        val countLabel =
            when {
                state.isFiltered -> {
                    stringResource(
                        Res.string.queue_track_count_filtered,
                        state.shownCount,
                        state.loadedCount,
                    )
                }

                state.hasMore && state.totalCount != null -> {
                    stringResource(
                        Res.string.queue_track_count_lazy,
                        state.loadedCount,
                        state.totalCount!!,
                    )
                }

                state.hasMore -> {
                    stringResource(
                        Res.string.queue_track_count_lazy_more,
                        state.loadedCount,
                    )
                }

                else -> {
                    pluralStringResource(
                        Res.plurals.queue_track_count,
                        state.loadedCount,
                        state.loadedCount,
                    )
                }
            }
        Text(
            text = countLabel,
            style = AppTheme.typography.bodySmall,
            color = AppTheme.colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun QueueSectionHeading(section: QueueSection) {
    val style = AppComponents.slot(DesktopSlots.PlayerQueueSection)[AppState.Default]
    Text(
        text =
            stringResource(
                when (section) {
                    QueueSection.Played -> Res.string.queue_section_played
                    QueueSection.NowPlaying -> Res.string.queue_section_now_playing
                    QueueSection.NextUp -> Res.string.queue_section_next_up
                },
            ),
        style = style.textStyle,
        modifier = Modifier.padding(style.padding).semantics { heading() },
    )
}

@Composable
private fun ParticipantDialog(
    participant: JamParticipant,
    isJamHost: Boolean,
    onDismiss: () -> Unit,
    onKick: () -> Unit,
    onBan: () -> Unit,
    onRemoveSuggestions: () -> Unit,
) {
    AdaptiveDialogBottomSheet(
        onDismiss = onDismiss,
        title = { Text(participant.displayName, style = AppTheme.typography.titleLarge) },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(vertical = 8.dp),
            ) {
                ParticipantAvatar(participant, size = 40)
                Text(
                    text = participant.displayName,
                    style = AppTheme.typography.bodyLarge,
                )
                if (participant.isHost) {
                    Text(
                        text = stringResource(Res.string.jam_participants_host),
                        style = AppTheme.typography.labelSmall,
                        color = AppTheme.colors.primary,
                    )
                }
            }

            if (isJamHost && !participant.isHost) {
                MillenniumSeparator(
                    modifier = Modifier.fillMaxWidth(),
                )
                MillenniumListTile(
                    onClick = {
                        onKick()
                        onDismiss()
                    },
                    leading = {
                        AppIcon(
                            imageVector = Iconsax.IconsaxCloseSquare,
                            contentDescription = null,
                            tint = AppTheme.colors.error,
                        )
                    },
                    title = { Text(stringResource(Res.string.queue_participant_kick)) },
                    subtitle = { Text(stringResource(Res.string.queue_participant_kick_description)) },
                )
                MillenniumListTile(
                    onClick = {
                        onBan()
                        onDismiss()
                    },
                    leading = {
                        AppIcon(
                            imageVector = Iconsax.IconsaxUserRemove,
                            contentDescription = null,
                            tint = AppTheme.colors.error,
                        )
                    },
                    title = { Text(stringResource(Res.string.jam_participants_ban)) },
                    subtitle = { Text(stringResource(Res.string.queue_participant_ban_description)) },
                )
                MillenniumListTile(
                    onClick = {
                        onRemoveSuggestions()
                        onDismiss()
                    },
                    leading = {
                        AppIcon(
                            imageVector = Iconsax.IconsaxMusicSquareRemove,
                            contentDescription = null,
                        )
                    },
                    title = { Text(stringResource(Res.string.queue_participant_remove_suggestions)) },
                    subtitle = { Text(stringResource(Res.string.queue_participant_remove_suggestions_description)) },
                )
            }
        }
    }
}

@Composable
private fun ParticipantAvatar(
    participant: JamParticipant,
    size: Int,
) {
    Box(
        modifier =
            Modifier
                .size(size.dp)
                .clip(CircleShape)
                .background(AppTheme.colors.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text =
                participant.displayName
                    .firstOrNull()
                    ?.uppercase()
                    ?.take(1) ?: "?",
            style = AppTheme.typography.labelMedium,
            color = AppTheme.colors.onPrimaryContainer,
        )
    }
}

@Composable
private fun QueueItemRow(
    item: QueueItemUi,
    reorderScope: sh.calvin.reorderable.ReorderableCollectionItemScope?,
    onPlayClick: () -> Unit,
    onPlayNextClick: () -> Unit,
    onAddToPlaylistClick: () -> Unit,
    onDownloadClick: () -> Unit,
    onGoToAlbumClick: () -> Unit,
    onGoToArtistClick: () -> Unit,
    onShareClick: () -> Unit,
    onRemoveClick: () -> Unit,
    onDragStarted: () -> Unit,
    onDragStopped: () -> Unit,
    isReadOnly: Boolean = false,
    enabled: Boolean = true,
    onParticipantClick: (JamParticipant) -> Unit = {},
) {
    val row = AppComponents.slot(PlayersSlots.PlayerQueueRow)[if (item.isCurrent) AppState.Selected else AppState.Default]
    var buttonMenuOpen by remember { mutableStateOf(false) }
    var contextMenuOpen by remember { mutableStateOf(false) }
    var contextMenuOffset by remember { mutableStateOf<Offset?>(null) }

    val hasMenuActions = !isReadOnly || item.streamingTrack != null || item.localTrackPath != null
    val menuItems =
        if ((buttonMenuOpen || contextMenuOpen) && hasMenuActions) {
            buildList {
                if (!isReadOnly && !item.isCurrent) {
                    add(
                        AdaptiveMenuItem(
                            icon = Iconsax.IconsaxPlay,
                            label = stringResource(Res.string.queue_play_now),
                            onClick = onPlayClick,
                        ),
                    )
                    add(
                        AdaptiveMenuItem(
                            icon = Iconsax.IconsaxNext,
                            label = stringResource(Res.string.queue_play_next),
                            onClick = onPlayNextClick,
                        ),
                    )
                }
                if (item.streamingTrack != null || item.localTrackPath != null) {
                    add(
                        AdaptiveMenuItem(
                            icon = Iconsax.IconsaxMusicPlaylist,
                            label = stringResource(Res.string.track_options_add_to_playlist),
                            onClick = onAddToPlaylistClick,
                        ),
                    )
                }
                item.streamingTrack?.let { track ->
                    add(
                        AdaptiveMenuItem(
                            icon = Iconsax.IconsaxDirectboxReceive,
                            label = stringResource(Res.string.track_options_download),
                            onClick = onDownloadClick,
                        ),
                    )
                    if (track.album?.id?.isNotBlank() == true) {
                        add(
                            AdaptiveMenuItem(
                                icon = Iconsax.IconsaxCd,
                                label = stringResource(Res.string.player_go_to_album),
                                onClick = onGoToAlbumClick,
                            ),
                        )
                    }
                    if (track.artists.any { it.id.isNotBlank() }) {
                        add(
                            AdaptiveMenuItem(
                                icon = Iconsax.User,
                                label = stringResource(Res.string.queue_go_to_artist),
                                onClick = onGoToArtistClick,
                            ),
                        )
                    }
                    if (!track.externalUri.isNullOrBlank()) {
                        add(
                            AdaptiveMenuItem(
                                icon = Iconsax.IconsaxShare,
                                label = stringResource(Res.string.track_options_share),
                                onClick = onShareClick,
                            ),
                        )
                    }
                }
                if (!isReadOnly) {
                    add(
                        AdaptiveMenuItem(
                            icon = Iconsax.IconsaxMusicSquareRemove,
                            label = stringResource(Res.string.queue_remove_from_queue),
                            dividerBefore = isNotEmpty(),
                            onClick = onRemoveClick,
                        ),
                    )
                }
            }
        } else {
            emptyList()
        }

    Box(modifier = Modifier.fillMaxWidth()) {
        MillenniumListTile(
            onClick = onPlayClick,
            onRightClick =
                if (hasMenuActions) {
                    (
                        { point ->
                            contextMenuOffset = point
                            contextMenuOpen = true
                        }
                    )
                } else {
                    null
                },
            enabled = enabled,
            selected = item.isCurrent,
            modifier = Modifier,
            leading = {
                Row(
                    modifier =
                        Modifier
                            .height(row.height),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppIcon(
                        Iconsax.IconsaxDragHandle,
                        contentDescription = if (reorderScope != null) stringResource(Res.string.queue_reorder_content_description) else null,
                        modifier =
                            Modifier
                                .size(row.handleSize)
                                .then(
                                    if (reorderScope != null) {
                                        with(reorderScope) {
                                            Modifier.draggableHandle(
                                                onDragStarted = { onDragStarted() },
                                                onDragStopped = onDragStopped,
                                            )
                                        }
                                    } else {
                                        Modifier
                                    },
                                ),
                        tint = row.handleTint,
                    )

                    Box(
                        modifier =
                            Modifier
                                .size(row.thumbSize)
                                .clip(row.thumbShape)
                                .background(row.thumbBackground),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (item.artwork != null) {
                            AsyncImage(
                                model = item.artwork,
                                contentDescription = null,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop,
                            )
                        } else {
                            Text(
                                text = "${item.originalIndex + 1}",
                                style = row.thumbIndexStyle,
                            )
                        }
                    }
                }
            },
            title = {
                Text(
                    text = item.title,
                    style = row.titleStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            subtitle = {
                Text(
                    text = item.addedByParticipant?.let { stringResource(Res.string.queue_item_subtitle_added_by, item.subtitle, it.displayName) } ?: item.subtitle,
                    style = row.subtitleStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            trailing = {
                Text(
                    text = item.durationLabel,
                    style = row.durationStyle,
                )

                Spacer(modifier = Modifier.width(row.trailingSpacing))

                item.addedByParticipant?.let { participant ->
                    Box(
                        modifier =
                            Modifier
                                .size(row.participantSize)
                                .clip(CircleShape)
                                .background(row.participantBackground)
                                .clickable { onParticipantClick(participant) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text =
                                participant.displayName
                                    .firstOrNull()
                                    ?.uppercase()
                                    ?.take(1) ?: "?",
                            style = row.participantStyle,
                        )
                    }
                    Spacer(modifier = Modifier.width(row.trailingSpacing))
                }

                if (hasMenuActions) {
                    AdaptiveDropdownBottomSheet(
                        expanded = buttonMenuOpen,
                        onExpandedChange = { buttonMenuOpen = it },
                        items = menuItems,
                        trigger = { onClick ->
                            MillenniumIconButton(
                                onClick = onClick,
                                style = MillenniumIconButtonStyle.Quiet,
                            ) {
                                AppIcon(
                                    Iconsax.Iconsax3DotsMore,
                                    contentDescription = stringResource(Res.string.player_more_options_content_description),
                                )
                            }
                        },
                    )
                }
            },
        )
        contextMenuOffset?.let { point ->
            AdaptiveDropdownBottomSheet(
                expanded = contextMenuOpen,
                onExpandedChange = {
                    contextMenuOpen = it
                    if (!it) contextMenuOffset = null
                },
                items = menuItems,
                passThroughOutsideClicks = true,
                modifier = Modifier.offset { IntOffset(point.x.roundToInt(), point.y.roundToInt()) },
                trigger = { Spacer(Modifier.size(1.dp)) },
            )
        }
    }
}
