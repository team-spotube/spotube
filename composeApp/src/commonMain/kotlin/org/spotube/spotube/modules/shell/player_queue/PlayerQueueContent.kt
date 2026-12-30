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


import org.spotube.millennium.composables.MillenniumDropdownMenuItem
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
import kotlinx.coroutines.flow.distinctUntilChanged
import org.spotube.spotube.core.ui.component.verticalScrollbar
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import coil3.compose.AsyncImage
import com.composeunstyled.Text
import org.koin.compose.koinInject
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.jam.JamParticipant
import org.spotube.spotube.core.ui.component.AdaptiveDialogBottomSheet
import org.spotube.spotube.core.ui.component.AdaptiveDropdownBottomSheet
import org.spotube.spotube.core.ui.component.AdaptiveMenuItem
import org.spotube.spotube.core.ui.component.PlayingEqualizerBars
import org.spotube.spotube.core.ui.component.cards.MediaEmptyState
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.PlayersSlots
import org.spotube.spotube.modules.library.playlist.AddToPlaylistPicker
import org.spotube.spotube.modules.library.playlist.PlaylistFormSheet
import org.spotube.spotube.modules.library.playlist.PlaylistFormSource
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.Iconsax3DotsMore
import org.spotube.spotube.resources.iconsax.IconsaxCd
import org.spotube.spotube.resources.iconsax.IconsaxCloseSquare
import org.spotube.spotube.resources.iconsax.IconsaxDirectboxReceive
import org.spotube.spotube.resources.iconsax.IconsaxDragHandle
import org.spotube.spotube.resources.iconsax.IconsaxMusicFilter
import org.spotube.spotube.resources.iconsax.IconsaxMusicPlaylist
import org.spotube.spotube.resources.iconsax.IconsaxMusicSquareRemove
import org.spotube.spotube.resources.iconsax.IconsaxNext
import org.spotube.spotube.resources.iconsax.IconsaxPlay
import org.spotube.spotube.resources.iconsax.IconsaxShare
import org.spotube.spotube.resources.iconsax.IconsaxTrash
import org.spotube.spotube.resources.iconsax.IconsaxUserRemove
import org.spotube.spotube.resources.iconsax.User
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.millennium.composables.MillenniumListTile
import org.spotube.millennium.composables.MillenniumSeparator
import org.spotube.millennium.composables.MillenniumTextField
import org.spotube.millennium.composables.MillenniumTooltip
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import spotube.composeapp.generated.resources.*

@Composable
fun PlayerQueueContent(
    viewModel: PlayerQueueContentViewModel = koinViewModel<PlayerQueueContentViewModel>(),
    modifier: Modifier = Modifier,
    audioPlayer: AudioPlayerInterface = koinInject()
) {
    val state by viewModel.queueContentUiState.collectAsState()
    val playerState by audioPlayer.playerStateFlow.collectAsStateWithLifecycle()
    val isPlaybackActive = playerState == PlayerState.PLAYING
    val saveQueueFormState by viewModel.saveQueueFormState.collectAsState()
    val displayItems = state.displayItems
    val filterQuery = state.filterQuery
    val isFiltered = state.isFiltered
    val isReadOnly = state.isReadOnly
    val queueTheme = AppComponents.slot(PlayersSlots.PlayerQueueRoot)[AppState.Default]
    var selectedParticipant by remember { mutableStateOf<JamParticipant?>(null) }

    val lazyListState = rememberLazyListState()
    LaunchedEffect(lazyListState, state.hasMore) {
        if (!state.hasMore) return@LaunchedEffect
        snapshotFlow { lazyListState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .distinctUntilChanged()
            .collect { lastVisible ->
                if (lastVisible >= 0) {
                    viewModel.onQueueVisibleRangeChanged(lastVisible)
                }
            }
    }
    val reorderableLazyListState = rememberReorderableLazyListState(
        lazyListState,
        onMove = { from, to ->
            if (isFiltered || isReadOnly) return@rememberReorderableLazyListState
            viewModel.onMove(from.index, to.index)
        })

    Box(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(queueTheme.contentPadding),
            verticalArrangement = Arrangement.spacedBy(queueTheme.spacing)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(Res.string.queue_title),
                    style = queueTheme.titleStyle
                )
                if (state.loadedCount > 0) {
                    val countLabel = when {
                        state.isFiltered -> stringResource(
                            Res.string.queue_track_count_filtered,
                            displayItems.size,
                            state.loadedCount
                        )
                        state.hasMore && state.totalCount != null -> stringResource(
                            Res.string.queue_track_count_lazy,
                            state.loadedCount,
                            state.totalCount!!
                        )
                        state.hasMore -> stringResource(
                            Res.string.queue_track_count_lazy_more,
                            state.loadedCount
                        )
                        else -> pluralStringResource(
                            Res.plurals.queue_track_count,
                            state.loadedCount,
                            state.loadedCount
                        )
                    }
                    Text(
                        text = countLabel,
                        style = AppTheme.typography.labelSmall.copy(
                            color = AppTheme.colors.onSurfaceVariant,
                            fontWeight = FontWeight.Medium
                        ),
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(AppTheme.colors.surfaceVariant)
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(queueTheme.filterSpacing),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val filterState = rememberTextFieldState(filterQuery)
                LaunchedEffect(filterState.text) {
                    viewModel.setQueueFilter(filterState.text.toString())
                }
                MillenniumTextField(
                    state = filterState,
                    label = "",
                    placeholder = stringResource(Res.string.queue_filter_queue),
                    modifier = Modifier.weight(1f)
                )
                if (state.canSaveAsPlaylist) {
                    MillenniumTooltip(stringResource(Res.string.queue_save_as_playlist)) {
                        MillenniumIconButton(
                            onClick = viewModel::openSaveQueueDialog,
                            style = MillenniumIconButtonStyle.Quiet
                        ) {
                            AppIcon(
                                Iconsax.IconsaxMusicPlaylist,
                                contentDescription = stringResource(Res.string.queue_save_as_playlist)
                            )
                        }
                    }
                }
                if (!isReadOnly) {
                    MillenniumTooltip(stringResource(Res.string.queue_clear_queue)) {
                        MillenniumIconButton(
                            onClick = viewModel::clearQueue,
                            style = MillenniumIconButtonStyle.Quiet
                        ) {
                            AppIcon(
                                Iconsax.IconsaxTrash,
                                contentDescription = stringResource(Res.string.queue_clear_queue)
                            )
                        }
                    }
                }
            }

            if (displayItems.isEmpty()) {
                MediaEmptyState(
                    icon = Iconsax.IconsaxMusicFilter,
                    title = stringResource(Res.string.queue_no_queue_entries),
                    description = stringResource(Res.string.queue_empty_description),
                    modifier = Modifier.weight(1f).fillMaxWidth()
                )
            } else {

                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScrollbar(lazyListState),
                    state = lazyListState,
                    contentPadding = queueTheme.listPadding
                ) {
                    items(displayItems, key = { it.id }) { item ->
                        ReorderableItem(reorderableLazyListState, key = item.id) { isDragging ->
                            QueueItemRow(
                                item = item,
                                isPlaying = item.isCurrent && isPlaybackActive,
                                reorderScope = if (isFiltered || isReadOnly) null else this,
                                onPlayClick = { viewModel.playQueueItem(item.originalIndex) },
                                onPlayNextClick = { viewModel.moveQueueItemNext(item.originalIndex) },
                                onAddToPlaylistClick = { viewModel.openAddToPlaylist(item) },
                                onDownloadClick = { item.streamingTrack?.let(viewModel::downloadTrack) },
                                onGoToAlbumClick = {
                                    item.streamingTrack?.album?.id?.takeIf { it.isNotBlank() }?.let(viewModel::goToAlbum)
                                },
                                onGoToArtistClick = {
                                    item.streamingTrack?.artists?.firstOrNull { it.id.isNotBlank() }?.id?.let(viewModel::goToArtist)
                                },
                                onShareClick = { item.streamingTrack?.let(viewModel::shareTrack) },
                                onRemoveClick = { viewModel.removeQueueItem(item.originalIndex) },
                                onDragStarted = { viewModel.onDragStart() },
                                onDragStopped = { viewModel.onDragStop() },
                                isReadOnly = isReadOnly,
                                enabled = !isReadOnly,
                                onParticipantClick = { selectedParticipant = it })
                        }
                    }
                }
            }

            selectedParticipant?.let { participant ->
                ParticipantDialog(
                    participant = participant,
                    isJamHost = state.isJamHost,
                    onDismiss = { selectedParticipant = null },
                    onKick = { viewModel.kickParticipant(participant.id) },
                    onBan = { viewModel.banParticipant(participant.id) },
                    onRemoveSuggestions = { viewModel.removeParticipantTracks(participant.id) })
            }

            PlaylistFormSheet(
                visible = state.showSaveQueueDialog,
                formState = saveQueueFormState,
                onDismiss = viewModel::dismissSaveQueueDialog,
                onSubmit = viewModel::saveQueueAsPlaylist,
                onImagePicked = viewModel::onSaveQueueImagePicked,
                showSourceChoice = state.hasStreamingTracks && state.hasLocalTracks,
                defaultSource = if (state.hasStreamingTracks) PlaylistFormSource.Online else PlaylistFormSource.Local
            )

            AddToPlaylistPicker(
                visible = state.trackForOnlinePlaylistPicker != null,
                currentUserId = state.currentUserId,
                onDismiss = viewModel::dismissAddToPlaylist,
                onPlaylistSelected = viewModel::addTrackToOnlinePlaylist
            )

            if (state.trackPathForLocalPlaylistPicker != null) {
                val title = stringResource(Res.string.local_playlist_picker_title)
                AdaptiveDialogBottomSheet(
                    onDismiss = viewModel::dismissAddToPlaylist,
                    title = { Text(title, style = AppTheme.typography.titleMedium) },
                    dialogTitle = title
                ) {
                    if (state.localPlaylists.isEmpty()) {
                        Text(
                            stringResource(Res.string.local_playlist_picker_empty),
                            style = AppTheme.typography.bodyMedium,
                            color = AppTheme.colors.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 12.dp)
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
                                                playlist.trackPaths.size
                                            ),
                                            style = AppTheme.typography.bodySmall,
                                            color = AppTheme.colors.onSurfaceVariant
                                        )
                                    }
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
private fun ParticipantDialog(
    participant: JamParticipant,
    isJamHost: Boolean,
    onDismiss: () -> Unit,
    onKick: () -> Unit,
    onBan: () -> Unit,
    onRemoveSuggestions: () -> Unit
) {
    AdaptiveDialogBottomSheet(
        onDismiss = onDismiss,
        title = { Text(participant.displayName, style = AppTheme.typography.titleLarge) }) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(vertical = 8.dp)
            ) {
                ParticipantAvatar(participant, size = 40)
                Text(
                    text = participant.displayName,
                    style = AppTheme.typography.bodyLarge
                )
                if (participant.isHost) {
                    Text(
                        text = stringResource(Res.string.jam_participants_host),
                        style = AppTheme.typography.labelSmall,
                        color = AppTheme.colors.primary
                    )
                }
            }

            if (isJamHost && !participant.isHost) {
                MillenniumSeparator(
                    modifier = Modifier.fillMaxWidth()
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
                            tint = AppTheme.colors.error
                        )
                    },
                    title = { Text(stringResource(Res.string.queue_participant_kick)) },
                    subtitle = { Text(stringResource(Res.string.queue_participant_kick_description)) })
                MillenniumListTile(
                    onClick = {
                        onBan()
                        onDismiss()
                    },
                    leading = {
                        AppIcon(
                            imageVector = Iconsax.IconsaxUserRemove,
                            contentDescription = null,
                            tint = AppTheme.colors.error
                        )
                    },
                    title = { Text(stringResource(Res.string.jam_participants_ban)) },
                    subtitle = { Text(stringResource(Res.string.queue_participant_ban_description)) })
                MillenniumListTile(
                    onClick = {
                        onRemoveSuggestions()
                        onDismiss()
                    },
                    leading = {
                        AppIcon(
                            imageVector = Iconsax.IconsaxMusicSquareRemove,
                            contentDescription = null
                        )
                    },
                    title = { Text(stringResource(Res.string.queue_participant_remove_suggestions)) },
                    subtitle = { Text(stringResource(Res.string.queue_participant_remove_suggestions_description)) })
            }
        }
    }
}

@Composable
private fun ParticipantAvatar(participant: JamParticipant, size: Int) {
    Box(
        modifier = Modifier
            .size(size.dp)
            .clip(CircleShape)
            .background(AppTheme.colors.primaryContainer),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = participant.displayName.firstOrNull()?.uppercase()?.take(1) ?: "?",
            style = AppTheme.typography.labelMedium,
            color = AppTheme.colors.onPrimaryContainer
        )
    }
}

@Composable
private fun QueueItemRow(
    item: QueueItemUi,
    isPlaying: Boolean = false,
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
    onParticipantClick: (JamParticipant) -> Unit = {}
) {
    val row = AppComponents.slot(PlayersSlots.PlayerQueueRow)[if (item.isCurrent) AppState.Selected else AppState.Default]
    var buttonMenuOpen by remember { mutableStateOf(false) }
    var contextMenuOpen by remember { mutableStateOf(false) }
    var contextMenuOffset by remember { mutableStateOf<Offset?>(null) }

    val hasMenuActions = !isReadOnly || item.streamingTrack != null || item.localTrackPath != null
    val menuItems = if ((buttonMenuOpen || contextMenuOpen) && hasMenuActions) {
        buildList {
            if (!isReadOnly && !item.isCurrent) {
                add(
                    AdaptiveMenuItem(
                        icon = Iconsax.IconsaxPlay,
                        label = stringResource(Res.string.queue_play_now),
                        onClick = onPlayClick
                    )
                )
                add(
                    AdaptiveMenuItem(
                        icon = Iconsax.IconsaxNext,
                        label = stringResource(Res.string.queue_play_next),
                        onClick = onPlayNextClick
                    )
                )
            }
            if (item.streamingTrack != null || item.localTrackPath != null) {
                add(
                    AdaptiveMenuItem(
                        icon = Iconsax.IconsaxMusicPlaylist,
                        label = stringResource(Res.string.track_options_add_to_playlist),
                        onClick = onAddToPlaylistClick
                    )
                )
            }
            item.streamingTrack?.let { track ->
                add(
                    AdaptiveMenuItem(
                        icon = Iconsax.IconsaxDirectboxReceive,
                        label = stringResource(Res.string.track_options_download),
                        onClick = onDownloadClick
                    )
                )
                if (track.album?.id?.isNotBlank() == true) {
                    add(
                        AdaptiveMenuItem(
                            icon = Iconsax.IconsaxCd,
                            label = stringResource(Res.string.player_go_to_album),
                            onClick = onGoToAlbumClick
                        )
                    )
                }
                if (track.artists.any { it.id.isNotBlank() }) {
                    add(
                        AdaptiveMenuItem(
                            icon = Iconsax.User,
                            label = stringResource(Res.string.queue_go_to_artist),
                            onClick = onGoToArtistClick
                        )
                    )
                }
                if (!track.externalUri.isNullOrBlank()) {
                    add(
                        AdaptiveMenuItem(
                            icon = Iconsax.IconsaxShare,
                            label = stringResource(Res.string.track_options_share),
                            onClick = onShareClick
                        )
                    )
                }
            }
            if (!isReadOnly) {
                add(
                    AdaptiveMenuItem(
                        icon = Iconsax.IconsaxMusicSquareRemove,
                        label = stringResource(Res.string.queue_remove_from_queue),
                        dividerBefore = isNotEmpty(),
                        onClick = onRemoveClick
                    )
                )
            }
        }
    } else {
        emptyList()
    }

    Box(modifier = Modifier.fillMaxWidth()) {
    MillenniumListTile(
        onClick = onPlayClick,
        onRightClick = if (hasMenuActions) ({ point ->
            contextMenuOffset = point
            contextMenuOpen = true
        }) else null,
        enabled = enabled,
        selected = item.isCurrent,
        modifier = Modifier,
        leading = {
            Row(
                modifier = Modifier
                    .height(row.height),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AppIcon(
                    Iconsax.IconsaxDragHandle,
                    contentDescription = if (reorderScope != null) stringResource(Res.string.queue_reorder_content_description) else null,
                    modifier = Modifier
                        .size(row.handleSize)
                        .then(
                            if (reorderScope != null) {
                                with(reorderScope) {
                                    Modifier.draggableHandle(
                                        onDragStarted = { onDragStarted() },
                                        onDragStopped = onDragStopped
                                    )
                                }
                            } else {
                                Modifier
                            }),
                    tint = row.handleTint)

                Box(
                    modifier = Modifier
                        .size(row.thumbSize)
                        .clip(row.thumbShape)
                        .background(row.thumbBackground),
                    contentAlignment = Alignment.Center
                ) {
                    if (item.artwork != null) {
                        AsyncImage(
                            model = item.artwork,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    } else {
                        Text(
                            text = "${item.originalIndex + 1}",
                            style = row.thumbIndexStyle
                        )
                    }
                    if (item.isCurrent) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = 0.48f)),
                            contentAlignment = Alignment.Center
                        ) {
                            PlayingEqualizerBars(
                                isPlaying = isPlaying,
                                color = Color.White,
                                size = 14.dp
                            )
                        }
                    }
                }
            }
        },
        title = {
            Text(
                text = item.title,
                style = if (item.isCurrent) {
                    row.titleStyle.copy(
                        color = AppTheme.colors.primary,
                        fontWeight = FontWeight.SemiBold
                    )
                } else {
                    row.titleStyle
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        subtitle = {
            Text(
                text = item.addedByParticipant?.let { stringResource(Res.string.queue_item_subtitle_added_by, item.subtitle, it.displayName) } ?: item.subtitle,
                style = row.subtitleStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        trailing = {
            Text(
                text = item.durationLabel,
                style = row.durationStyle
            )

            Spacer(modifier = Modifier.width(row.trailingSpacing))

            item.addedByParticipant?.let { participant ->
                Box(
                    modifier = Modifier
                        .size(row.participantSize)
                        .clip(CircleShape)
                        .background(row.participantBackground)
                        .clickable { onParticipantClick(participant) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = participant.displayName.firstOrNull()?.uppercase()?.take(1) ?: "?",
                        style = row.participantStyle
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
                            style = MillenniumIconButtonStyle.Quiet
                        ) {
                            AppIcon(
                                Iconsax.Iconsax3DotsMore,
                                contentDescription = stringResource(Res.string.player_more_options_content_description)
                            )
                        }
                    }
                )
            }
        }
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
            trigger = { Spacer(Modifier.size(1.dp)) }
        )
    }
    }
}
