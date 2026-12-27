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

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.composeunstyled.Text
import com.composeunstyled.currentWindowWidthBreakpoint
import compose.icons.FeatherIcons
import compose.icons.feathericons.CheckSquare
import compose.icons.feathericons.X
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.adaptive.WindowBreakpoints
import org.spotube.millennium.composables.MillenniumCheckbox
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.millennium.composables.MillenniumListTile
import org.spotube.millennium.composables.MillenniumSeparator
import org.spotube.millennium.composables.MillenniumTextField
import org.spotube.millennium.theme.millenniumSurface
import org.spotube.plugin_interfaces.plugin_apis.metadata.album.MetadataAlbum
import org.spotube.plugin_interfaces.plugin_apis.metadata.album.MetadataAlbumType
import org.spotube.plugin_interfaces.plugin_apis.metadata.artist.MetadataArtist
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.Thumbnail
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.ui.image.artworkModel
import org.spotube.spotube.core.ui.misc.SkeletonTree
import org.spotube.spotube.core.ui.misc.TextWithShimmer
import org.spotube.spotube.core.ui.misc.shimmerApply
import org.spotube.spotube.core.ui.misc.uniqueLazyKeys
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.core.ui.theming.appBackground
import org.spotube.spotube.core.ui.theming.appRowWash
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.CollectionsSlots
import org.spotube.spotube.core.ui.theming.engine.ContentSlots
import org.spotube.spotube.core.ui.theming.engine.ThemeItemScope
import org.spotube.spotube.core.ui.theming.engine.TrackRowProps
import org.spotube.spotube.getPlatform
import org.spotube.spotube.isDesktop
import org.spotube.spotube.modules.shell.LocalAppShellBottomInset
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.Iconsax3DotsMore
import org.spotube.spotube.resources.iconsax.IconsaxAddSquare
import org.spotube.spotube.resources.iconsax.IconsaxCd
import org.spotube.spotube.resources.iconsax.IconsaxDirectboxReceive
import org.spotube.spotube.resources.iconsax.IconsaxMusic
import org.spotube.spotube.resources.iconsax.IconsaxMusicPlaylist
import org.spotube.spotube.resources.iconsax.IconsaxNext
import org.spotube.spotube.resources.iconsax.IconsaxPause
import org.spotube.spotube.resources.iconsax.IconsaxPlay
import org.spotube.spotube.resources.iconsax.IconsaxSort
import org.spotube.spotube.resources.iconsax.User
import spotube.composeapp.generated.resources.*
import kotlin.math.roundToInt

private const val SHIMMER_ROW_COUNT = 6

private const val TRACK_CARD_TOP_KEY = "track-card-top"
private const val TRACK_CARD_ROW_KEY_PREFIX = "track-card-row:"
private const val TRACK_CARD_DISC_KEY_PREFIX = "track-card-disc:"
private const val TRACK_CARD_FOOTER_KEY = "track-card-footer"
private const val TRACK_CARD_BOTTOM_KEY = "track-card-bottom"

private fun Any.isTrackCardKey() = this is String && startsWith("track-card-")

/**
 * Sizes the panel drawn behind a [TrackList]'s rows to the rows the list has laid out. Edges that
 * are scrolled away are pushed a few viewports past the screen, far enough that the panel's rounded
 * corners, shadow and edge gradient stay off-screen, while the height stays bounded for huge lists.
 */
private fun Modifier.trackCardBounds(
    listState: LazyListState,
    edgeInsetPx: Int,
): Modifier =
    layout { measurable, constraints ->
        val info = listState.layoutInfo
        val cardItems = info.visibleItemsInfo.filter { it.key.isTrackCardKey() }
        if (cardItems.isEmpty()) return@layout layout(constraints.maxWidth, constraints.maxHeight) {}

        // Item offsets are relative to the viewport start, which is negative by the top padding.
        val toLocal = -info.viewportStartOffset
        val viewport = info.viewportEndOffset - info.viewportStartOffset
        val overscan = viewport * 3
        val first = cardItems.first()
        val last = cardItems.last()
        val top = if (first.key == TRACK_CARD_TOP_KEY) first.offset + toLocal + edgeInsetPx else -overscan
        val bottom =
            if (last.key == TRACK_CARD_BOTTOM_KEY) {
                last.offset + last.size + toLocal - edgeInsetPx
            } else {
                viewport + overscan
            }
        val height = (bottom - top).coerceAtLeast(0)
        val placeable =
            measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
        layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(0, top) }
    }

enum class TrackSortOption(
    val label: StringResource,
) {
    None(Res.string.track_list_sort_original),
    Title(Res.string.track_list_sort_title),
    Artist(Res.string.track_list_sort_artist),
    Album(Res.string.track_list_sort_album),
    Duration(Res.string.track_list_sort_duration),
}

/** What a track list shows. */
@Immutable
data class TrackListState(
    val tracks: List<MetadataTrack> = emptyList(),
    val error: String? = null,
    val hasMore: Boolean = false,
    val isLoading: Boolean = false,
    val isLoadingNextPage: Boolean = false,
    val currentTrackId: String? = null,
    val isCurrentTrackPlaying: Boolean = false,
    val isInJam: Boolean = false,
    val isJamGuest: Boolean = false,
)

/** What a track list can ask for. */
data class TrackListActions(
    val onTrackClick: (MetadataTrack) -> Unit = {},
    val onTrackOptionsAction: (MetadataTrack, TrackOptionsAction) -> Unit = { _, _ -> },
    val onArtistClick: (MetadataArtist.Basic) -> Unit = {},
    val onAlbumClick: (MetadataAlbum.Detailed) -> Unit = {},
    val onLoadNextPage: () -> Unit = {},
    val onBulkDownload: (List<MetadataTrack>) -> Unit = {},
    val onBulkAddToQueue: (List<MetadataTrack>) -> Unit = {},
    val onBulkPlayNext: (List<MetadataTrack>) -> Unit = {},
    val onBulkAddToPlaylist: (List<MetadataTrack>) -> Unit = {},
    val onBulkAddToJam: (List<MetadataTrack>) -> Unit = {},
    /** Pauses or resumes from the playing row; null hides that control. */
    val onTogglePlayback: (() -> Unit)? = null,
    /** Offered next to [TrackListState.error]; null shows the message alone. */
    val onRetry: (() -> Unit)? = null,
)

/** How a track list is put together. */
@Immutable
data class TrackListLayout(
    /** No filter, sort and select bar. */
    val simplified: Boolean = false,
    /** False when the list sits inside another scrolling container. */
    val scrollable: Boolean = true,
    val showEmptyMessage: Boolean = true,
    /** An album's own page: rows carry the track number instead of the shared cover, grouped by disc. */
    val albumPage: Boolean = false,
)

/** One lazy item of a track list. */
internal sealed interface TrackListItem {
    data class Disc(
        val number: Int,
    ) : TrackListItem

    data class Row(
        val track: MetadataTrack,
        val position: Int,
    ) : TrackListItem
}

/** Rows in order; with [groupByDisc], a header wherever the disc changes, if there is more than one disc. */
internal fun trackListItems(
    tracks: List<MetadataTrack>,
    groupByDisc: Boolean,
): List<TrackListItem> {
    val multiDisc = groupByDisc && tracks.mapNotNullTo(HashSet()) { it.discNumber }.size > 1
    val items = ArrayList<TrackListItem>(tracks.size + 2)
    var disc: Int? = null
    tracks.forEachIndexed { index, track ->
        if (multiDisc && track.discNumber != null && track.discNumber != disc) {
            disc = track.discNumber
            items += TrackListItem.Disc(track.discNumber!!)
        }
        items += TrackListItem.Row(track, index + 1)
    }
    return items
}

internal fun filterAndSortTracks(
    tracks: List<MetadataTrack>,
    query: String,
    sortBy: TrackSortOption,
): List<MetadataTrack> {
    val needle = query.trim().lowercase()
    val filtered =
        if (needle.isEmpty()) {
            tracks
        } else {
            tracks.filter { track ->
                buildString {
                    append(track.title).append(' ')
                    append(track.album?.title.orEmpty()).append(' ')
                    append(track.artists.joinToString(" ") { it.name })
                }.lowercase().contains(needle)
            }
        }
    return when (sortBy) {
        TrackSortOption.None -> {
            filtered
        }

        TrackSortOption.Title -> {
            filtered.sortedBy { it.title.lowercase() }
        }

        TrackSortOption.Artist -> {
            filtered.sortedBy {
                it.artists
                    .firstOrNull()
                    ?.name
                    ?.lowercase()
                    .orEmpty()
            }
        }

        TrackSortOption.Album -> {
            filtered.sortedBy { it.album?.title?.lowercase() }
        }

        TrackSortOption.Duration -> {
            filtered.sortedBy { it.durationMs }
        }
    }
}

/** Convenience over the [TrackListState] form for screens that keep their values apart. */
@Composable
fun TrackList(
    tracks: List<MetadataTrack> = emptyList(),
    error: String? = null,
    hasMore: Boolean = false,
    isLoading: Boolean = false,
    isLoadingNextPage: Boolean = false,
    showEmptyMessage: Boolean = true,
    headerContent: (@Composable () -> Unit)? = null,
    footerContent: (@Composable () -> Unit)? = null,
    onLoadNextPage: () -> Unit = {},
    onTrackClick: (MetadataTrack) -> Unit = {},
    onTrackOptionsAction: (MetadataTrack, TrackOptionsAction) -> Unit = { _, _ -> },
    onArtistClick: (MetadataArtist.Basic) -> Unit = {},
    onAlbumClick: (MetadataAlbum.Detailed) -> Unit = {},
    /** Unused: "+N more" opens a menu of the artists, which report through [onArtistClick]. */
    onArtistsOverflowClick: (MetadataTrack) -> Unit = {},
    onBulkDownload: (List<MetadataTrack>) -> Unit = {},
    onBulkAddToQueue: (List<MetadataTrack>) -> Unit = {},
    onBulkPlayNext: (List<MetadataTrack>) -> Unit = {},
    onBulkAddToPlaylist: (List<MetadataTrack>) -> Unit = {},
    onBulkAddToJam: (List<MetadataTrack>) -> Unit = {},
    isInJam: Boolean = false,
    isJamGuest: Boolean = false,
    currentTrackId: String? = null,
    isCurrentTrackPlaying: Boolean = false,
    trackOptionsState: (MetadataTrack) -> TrackOptionsState = { TrackOptionsState() },
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(bottom = LocalAppShellBottomInset.current),
    simplified: Boolean = false,
    scrollable: Boolean = true,
    state: LazyListState? = null,
) {
    TrackList(
        list =
            TrackListState(
                tracks = tracks,
                error = error,
                hasMore = hasMore,
                isLoading = isLoading,
                isLoadingNextPage = isLoadingNextPage,
                currentTrackId = currentTrackId,
                isCurrentTrackPlaying = isCurrentTrackPlaying,
                isInJam = isInJam,
                isJamGuest = isJamGuest,
            ),
        actions =
            TrackListActions(
                onTrackClick = onTrackClick,
                onTrackOptionsAction = onTrackOptionsAction,
                onArtistClick = onArtistClick,
                onAlbumClick = onAlbumClick,
                onLoadNextPage = onLoadNextPage,
                onBulkDownload = onBulkDownload,
                onBulkAddToQueue = onBulkAddToQueue,
                onBulkPlayNext = onBulkPlayNext,
                onBulkAddToPlaylist = onBulkAddToPlaylist,
                onBulkAddToJam = onBulkAddToJam,
            ),
        modifier = modifier,
        layout = TrackListLayout(simplified = simplified, scrollable = scrollable, showEmptyMessage = showEmptyMessage),
        trackOptionsState = trackOptionsState,
        headerContent = headerContent,
        footerContent = footerContent,
        contentPadding = contentPadding,
        listState = state,
    )
}

/** Which of a row's columns exist, decided once per list. */
private data class RowColumns(
    val number: Boolean,
    val artwork: Boolean,
    val album: Boolean,
    val duration: Boolean,
    val albumPage: Boolean,
    val dropdownMenu: Boolean,
)

@Composable
fun TrackList(
    list: TrackListState,
    actions: TrackListActions,
    modifier: Modifier = Modifier,
    layout: TrackListLayout = TrackListLayout(),
    trackOptionsState: (MetadataTrack) -> TrackOptionsState = { TrackOptionsState() },
    headerContent: (@Composable () -> Unit)? = null,
    footerContent: (@Composable () -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(bottom = LocalAppShellBottomInset.current),
    listState: LazyListState? = null,
) {
    val tracks = list.tracks
    val filterState = rememberTextFieldState()
    val filterQuery = filterState.text.toString()
    var sortBy by rememberSaveable { mutableStateOf(TrackSortOption.None) }
    var sheetTrack by remember { mutableStateOf<MetadataTrack?>(null) }
    var isSelectionMode by rememberSaveable { mutableStateOf(false) }
    var selectedTrackIds by rememberSaveable { mutableStateOf<Set<String>>(emptySet()) }

    val visibleTracks = remember(tracks, filterQuery, sortBy) { filterAndSortTracks(tracks, filterQuery, sortBy) }
    val grouped = layout.albumPage && sortBy == TrackSortOption.None && filterQuery.isBlank()
    val items = remember(visibleTracks, grouped) { trackListItems(visibleTracks, grouped) }
    // Ids of tracks a filter hides stay selected; only the visible ones are acted on.
    val selected = if (isSelectionMode) visibleTracks.filter { it.id in selectedTrackIds } else emptyList()

    val exitSelection = {
        isSelectionMode = false
        selectedTrackIds = emptySet()
    }
    val select = { track: MetadataTrack ->
        isSelectionMode = true
        selectedTrackIds =
            if (track.id in selectedTrackIds) selectedTrackIds - track.id else selectedTrackIds + track.id
    }

    val lazyState = listState ?: rememberLazyListState()
    val density = LocalDensity.current
    val shouldLoadMore =
        remember(density) {
            derivedStateOf {
                val loadMoreThreshold = with(density) { 200.dp.toPx() }
                val cardItem = lazyState.layoutInfo.visibleItemsInfo.find { it.key == TRACK_CARD_BOTTOM_KEY }
                // Trigger when the bottom of the rows is close to/inside the viewport, which means the user has
                // scrolled through (or is about to scroll through) all loaded tracks.
                cardItem != null && cardItem.offset + cardItem.size <= lazyState.layoutInfo.viewportEndOffset + loadMoreThreshold
            }
        }

    LaunchedEffect(shouldLoadMore.value) {
        val idle = !list.isLoading && !list.isLoadingNextPage
        if (shouldLoadMore.value && list.hasMore && idle) {
            actions.onLoadNextPage()
        }
    }

    val widthBreakpoint = currentWindowWidthBreakpoint()
    val isCompact = widthBreakpoint isBelow WindowBreakpoints.Medium
    val isDesktop = remember { getPlatform().isDesktop() }
    val columns =
        RowColumns(
            number = layout.albumPage || widthBreakpoint isAtLeast WindowBreakpoints.Expanded,
            artwork = !layout.albumPage,
            album = !layout.albumPage && !isCompact,
            duration = !isCompact || layout.albumPage,
            albumPage = layout.albumPage,
            dropdownMenu = isDesktop && !isCompact,
        )
    val cardLook = AppComponents.slot(ContentSlots.TrackListCard)[AppState.Default]
    val surface = AppComponents.slot(CollectionsSlots.TrackSurface)[AppState.Default]
    val sidePadding = if (isCompact) surface.compactHorizontalPadding else surface.horizontalPadding

    val trackRow: @Composable (TrackListItem.Row) -> Unit = { item ->
        val track = item.track
        val isCurrent = track.id == list.currentTrackId
        val isPlaying = isCurrent && list.isCurrentTrackPlaying
        // Lets JSON themes style the current row (`ctx.item.current` / `ctx.item.playing`); free when unused.
        val itemContext = remember(isCurrent, isPlaying) { mapOf("current" to isCurrent, "playing" to isPlaying) }
        ThemeItemScope(itemContext) {
            TrackListRow(
                number = if (layout.albumPage) track.trackNumber ?: item.position else item.position,
                track = track,
                columns = columns,
                isCurrentTrack = isCurrent,
                // Only the current row depends on it, so play/pause/buffering flips don't recompose every row.
                isCurrentTrackPlaying = isPlaying,
                isSelectionMode = isSelectionMode,
                isSelected = isSelectionMode && track.id in selectedTrackIds,
                onTrackClick = {
                    when {
                        isSelectionMode -> select(track)
                        list.isJamGuest -> actions.onTrackOptionsAction(track, TrackOptionsAction.AddToJam)
                        else -> actions.onTrackClick(track)
                    }
                },
                onSelect = { select(track) },
                onTogglePlayback = actions.onTogglePlayback,
                onTrackOptionsAction = { actions.onTrackOptionsAction(track, it) },
                trackOptionsState = trackOptionsState(track),
                isInJam = list.isInJam,
                isJamGuest = list.isJamGuest,
                onShowOptionsClick = { sheetTrack = track },
                onArtistClick = actions.onArtistClick,
                onAlbumClick = actions.onAlbumClick,
            )
        }
    }

    // Shimmer, error, empty and next-page rows after the tracks.
    val trackFooter: @Composable () -> Unit = {
        if (list.isLoading && tracks.isEmpty()) {
            repeat(SHIMMER_ROW_COUNT) { ShimmerTrackListRow(it + 1, columns) }
        }
        list.error?.let { TrackListError(it, actions.onRetry) }
        val isEmpty = !list.isLoading && visibleTracks.isEmpty() && list.error == null
        if (layout.showEmptyMessage && isEmpty) {
            TrackListFeedbackRow(stringResource(Res.string.track_list_no_tracks))
        }
        if (list.isLoadingNextPage) ShimmerTrackListRow(visibleTracks.size + 1, columns)
    }

    // Its actions need tracks; while they load it keeps its place as part of the skeleton.
    val loadingFirstPage = list.isLoading && tracks.isEmpty()
    val showToolbar = !layout.simplified && (tracks.isNotEmpty() || loadingFirstPage)
    val toolbar: @Composable () -> Unit = {
        SkeletonTree(loadingFirstPage) {
            TrackToolbar(
                filterState = filterState,
                sortBy = sortBy,
                onSortChange = { sortBy = it },
                isSelectionMode = isSelectionMode,
                onToggleSelectionMode = { if (isSelectionMode) exitSelection() else isSelectionMode = true },
                bulkItems = {
                    bulkMenuItems(
                        targets = selected.ifEmpty { visibleTracks },
                        isAll = selected.isEmpty() || selected.size == visibleTracks.size,
                        isInJam = list.isInJam,
                        isJamGuest = list.isJamGuest,
                        actions = actions,
                    )
                },
            )
        }
    }

    val selectionBar: @Composable () -> Unit = {
        SelectionBar(
            selected = selected,
            allSelected = visibleTracks.isNotEmpty() && selected.size == visibleTracks.size,
            onToggleAll = {
                selectedTrackIds =
                    if (selected.size == visibleTracks.size) emptySet() else visibleTracks.mapTo(HashSet()) { it.id }
            },
            onClose = exitSelection,
            isCompact = isCompact,
            isInJam = list.isInJam,
            isJamGuest = list.isJamGuest,
            actions = actions,
        )
    }

    val optionsSheet: @Composable () -> Unit = {
        if (!columns.dropdownMenu) {
            sheetTrack?.let { track ->
                TrackOptionsBottomSheet(
                    track = track,
                    state = trackOptionsState(track),
                    onDismiss = { sheetTrack = null },
                    onAction = { action ->
                        actions.onTrackOptionsAction(track, action)
                        sheetTrack = null
                    },
                    onAlbumClick = { track.album?.let(actions.onAlbumClick) },
                    isInJam = list.isInJam,
                    isJamGuest = list.isJamGuest,
                    onArtistClick = actions.onArtistClick,
                    onSelect = { select(track) },
                    showGoToAlbum = !layout.albumPage,
                )
            }
        }
    }

    val rowKeys = uniqueLazyKeys(visibleTracks) { it.id }
    val separated: @Composable (Int) -> Unit = { index ->
        if (index > 0 && surface.separatorColor.alpha > 0f) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = cardLook.separatorInset)
                    .height(1.dp)
                    .background(surface.separatorColor),
            )
        }
    }
    val discRow: @Composable (TrackListItem.Disc) -> Unit = { DiscHeader(it.number) }

    if (layout.scrollable) {
        val layoutDirection = LocalLayoutDirection.current
        val listContentPadding =
            PaddingValues(
                start = contentPadding.calculateStartPadding(layoutDirection),
                top = contentPadding.calculateTopPadding(),
                end = contentPadding.calculateEndPadding(layoutDirection),
                bottom = contentPadding.calculateBottomPadding(),
            )
        Box(modifier = modifier.fillMaxWidth().clipToBounds()) {
            Box(
                modifier =
                    Modifier
                        .widthIn(max = surface.maxWidth)
                        .align(Alignment.TopCenter)
                        .clipToBounds()
                        .padding(horizontal = sidePadding),
            ) {
                // Rows are separate lazy items (only on-screen ones are composed, #3200), so a theme's panel
                // is drawn once behind the list, spanning the laid-out rows.
                if (surface.background != null || surface.borderWidth > 0.dp) {
                    Box(
                        Modifier
                            .matchParentSize()
                            .trackCardBounds(lazyState, with(density) { cardLook.outerPadding.roundToPx() })
                            .millenniumSurface(
                                background =
                                    surface.background ?: androidx.compose.ui.graphics
                                        .SolidColor(Color.Transparent),
                                shape = surface.shape,
                                borderColor = surface.borderColor,
                                borderWidth = surface.borderWidth,
                            ),
                    )
                }
                // No arrangement spacing: it would also open gaps inside a theme's panel.
                LazyColumn(
                    modifier = Modifier.fillMaxSize().verticalScrollbar(lazyState),
                    state = lazyState,
                    contentPadding = listContentPadding,
                ) {
                    if (headerContent != null) item { headerContent() }
                    if (showToolbar) item { toolbar() }
                    item(key = TRACK_CARD_TOP_KEY) {
                        Spacer(Modifier.fillMaxWidth().height(cardLook.outerPadding))
                    }
                    items(items.size, key = { index ->
                        when (val item = items[index]) {
                            // Plugin ids can repeat (the same track twice in a playlist).
                            is TrackListItem.Row -> TRACK_CARD_ROW_KEY_PREFIX + rowKeys[item.position - 1]

                            is TrackListItem.Disc -> TRACK_CARD_DISC_KEY_PREFIX + index
                        }
                    }) { index ->
                        when (val item = items[index]) {
                            is TrackListItem.Disc -> {
                                discRow(item)
                            }

                            is TrackListItem.Row -> {
                                Column(Modifier.fillMaxWidth()) {
                                    separated(index)
                                    trackRow(item)
                                }
                            }
                        }
                    }
                    item(key = TRACK_CARD_FOOTER_KEY) {
                        Column(Modifier.fillMaxWidth()) { trackFooter() }
                    }
                    item(key = TRACK_CARD_BOTTOM_KEY) {
                        Spacer(Modifier.fillMaxWidth().height(cardLook.outerPadding + cardLook.innerPadding))
                    }
                    if (footerContent != null) item { footerContent() }
                    // Room to scroll the last rows out from under the selection bar.
                    if (isSelectionMode) item { Spacer(Modifier.height(72.dp)) }
                }
            }

            if (isSelectionMode) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = contentPadding.calculateBottomPadding()),
                ) { selectionBar() }
            }
            optionsSheet()
        }
    } else {
        Column(modifier = modifier.fillMaxWidth().padding(horizontal = sidePadding)) {
            headerContent?.invoke()
            if (showToolbar) toolbar()
            if (isSelectionMode) selectionBar()
            items.forEachIndexed { index, item ->
                when (item) {
                    is TrackListItem.Disc -> {
                        discRow(item)
                    }

                    is TrackListItem.Row -> {
                        separated(index)
                        trackRow(item)
                    }
                }
            }
            trackFooter()
            footerContent?.invoke()
        }
        optionsSheet()
    }
}

@Composable
private fun TrackToolbar(
    filterState: androidx.compose.foundation.text.input.TextFieldState,
    sortBy: TrackSortOption,
    onSortChange: (TrackSortOption) -> Unit,
    isSelectionMode: Boolean,
    onToggleSelectionMode: () -> Unit,
    bulkItems: @Composable () -> List<AdaptiveMenuItem>,
) {
    val look = AppComponents.slot(CollectionsSlots.TrackToolbar)[AppState.Default]
    Row(
        modifier = Modifier.fillMaxWidth().padding(look.padding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(look.spacing),
    ) {
        Box(Modifier.weight(1f)) {
            MillenniumTextField(
                state = filterState,
                label = "",
                placeholder = stringResource(Res.string.track_list_filter_placeholder),
                modifier = Modifier.widthIn(max = look.fieldMaxWidth).fillMaxWidth(),
            )
        }
        AdaptiveDropdownBottomSheet(
            items =
                TrackSortOption.entries.map { option ->
                    AdaptiveMenuItem(
                        label = stringResource(option.label),
                        onClick = { onSortChange(option) },
                        selected = sortBy == option,
                    )
                },
            trigger = { onClick ->
                MillenniumIconButton(onClick = onClick, style = MillenniumIconButtonStyle.Quiet) {
                    AppIcon(
                        imageVector = Iconsax.IconsaxSort,
                        contentDescription = stringResource(Res.string.track_list_sort),
                    )
                }
            },
        )
        MillenniumIconButton(onClick = onToggleSelectionMode, style = MillenniumIconButtonStyle.Quiet) {
            AppIcon(
                imageVector = FeatherIcons.CheckSquare,
                contentDescription =
                    stringResource(if (isSelectionMode) Res.string.track_selection_close else Res.string.track_select_tracks),
                tint = if (isSelectionMode) AppTheme.colors.primary else null,
            )
        }
        AdaptiveDropdownBottomSheet(
            items = bulkItems(),
            trigger = { onClick ->
                MillenniumIconButton(onClick = onClick, style = MillenniumIconButtonStyle.Quiet) {
                    AppIcon(
                        imageVector = Iconsax.Iconsax3DotsMore,
                        contentDescription = stringResource(Res.string.track_list_bulk_actions),
                    )
                }
            },
        )
    }
}

@Composable
private fun bulkMenuItems(
    targets: List<MetadataTrack>,
    isAll: Boolean,
    isInJam: Boolean,
    isJamGuest: Boolean,
    actions: TrackListActions,
): List<AdaptiveMenuItem> =
    buildList {
        val count = targets.size
        if (!isJamGuest) {
            add(
                AdaptiveMenuItem(
                    icon = Iconsax.IconsaxNext,
                    label =
                        if (isAll) {
                            stringResource(Res.string.track_list_play_all_next)
                        } else {
                            stringResource(Res.string.track_list_play_count_next, count)
                        },
                    onClick = { actions.onBulkPlayNext(targets) },
                ),
            )
            add(
                AdaptiveMenuItem(
                    icon = Iconsax.IconsaxAddSquare,
                    label =
                        if (isAll) {
                            stringResource(Res.string.track_list_add_all_to_queue)
                        } else {
                            stringResource(Res.string.track_list_add_count_to_queue, count)
                        },
                    onClick = { actions.onBulkAddToQueue(targets) },
                ),
            )
        }
        if (isInJam) {
            add(
                AdaptiveMenuItem(
                    icon = Iconsax.IconsaxAddSquare,
                    label =
                        if (isAll) {
                            stringResource(Res.string.track_list_add_all_to_jam)
                        } else {
                            stringResource(Res.string.track_list_add_count_to_jam, count)
                        },
                    onClick = { actions.onBulkAddToJam(targets) },
                ),
            )
        }
        add(
            AdaptiveMenuItem(
                icon = Iconsax.IconsaxMusicPlaylist,
                label =
                    if (isAll) {
                        stringResource(Res.string.track_list_add_all_to_playlist)
                    } else {
                        stringResource(Res.string.track_list_add_count_to_playlist, count)
                    },
                onClick = { actions.onBulkAddToPlaylist(targets) },
            ),
        )
        add(
            AdaptiveMenuItem(
                icon = Iconsax.IconsaxDirectboxReceive,
                label =
                    if (isAll) {
                        stringResource(Res.string.track_list_download_all)
                    } else {
                        stringResource(Res.string.track_list_download_count, count)
                    },
                onClick = { actions.onBulkDownload(targets) },
            ),
        )
    }

@Composable
private fun SelectionBar(
    selected: List<MetadataTrack>,
    allSelected: Boolean,
    onToggleAll: () -> Unit,
    onClose: () -> Unit,
    isCompact: Boolean,
    isInJam: Boolean,
    isJamGuest: Boolean,
    actions: TrackListActions,
) {
    val look = AppComponents.slot(CollectionsSlots.SelectionBar)[AppState.Default]
    val items =
        if (selected.isEmpty()) {
            emptyList()
        } else {
            bulkMenuItems(selected, isAll = false, isInJam, isJamGuest, actions)
        }
    Row(
        modifier =
            Modifier
                .padding(look.margin)
                .widthIn(max = look.maxWidth)
                .fillMaxWidth()
                .millenniumSurface(
                    background = look.background,
                    shape = look.shape,
                    borderColor = look.borderColor,
                    borderWidth = look.borderWidth,
                    shadowElevation = look.shadowElevation,
                ).padding(look.padding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(look.spacing),
    ) {
        MillenniumIconButton(onClick = onClose, style = MillenniumIconButtonStyle.Quiet) {
            AppIcon(FeatherIcons.X, stringResource(Res.string.track_selection_close))
        }
        Text(
            text = pluralStringResource(Res.plurals.track_selected_count, selected.size, selected.size),
            style = look.textStyle,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        MillenniumCheckbox(
            checked = allSelected,
            onCheckedChange = { onToggleAll() },
            label = "",
            modifier =
                Modifier.semantics { }.withDescription(stringResource(if (allSelected) Res.string.track_select_none else Res.string.track_select_all)),
        )
        if (items.isNotEmpty()) {
            if (!isCompact) {
                items.forEach { item ->
                    MillenniumIconButton(onClick = item.onClick, style = MillenniumIconButtonStyle.Quiet) {
                        AppIcon(item.icon ?: Iconsax.IconsaxMusic, item.label)
                    }
                }
            } else {
                AdaptiveDropdownBottomSheet(
                    items = items,
                    trigger = { onClick ->
                        MillenniumIconButton(onClick = onClick, style = MillenniumIconButtonStyle.Quiet) {
                            AppIcon(Iconsax.Iconsax3DotsMore, stringResource(Res.string.track_list_bulk_actions))
                        }
                    },
                )
            }
        }
    }
}

private fun Modifier.withDescription(description: String) = semantics { contentDescription = description }

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TrackListRow(
    number: Int,
    track: MetadataTrack,
    columns: RowColumns,
    isCurrentTrack: Boolean,
    isCurrentTrackPlaying: Boolean,
    isSelectionMode: Boolean,
    isSelected: Boolean,
    onTrackClick: () -> Unit,
    onSelect: () -> Unit,
    onTogglePlayback: (() -> Unit)?,
    onTrackOptionsAction: (TrackOptionsAction) -> Unit,
    trackOptionsState: TrackOptionsState,
    isInJam: Boolean,
    isJamGuest: Boolean,
    onShowOptionsClick: () -> Unit,
    onArtistClick: (MetadataArtist.Basic) -> Unit,
    onAlbumClick: (MetadataAlbum.Detailed) -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val isHovered by interaction.collectIsHoveredAsState()
    val isPressed by interaction.collectIsPressedAsState()
    val isFocused by interaction.collectIsFocusedAsState()
    // One precompiled lookup per row (rows sit in a ThemeItemScope, so `ctx.item.*` rules apply to it).
    val look =
        AppComponents.slot(ContentSlots.TrackRow)[
            when {
                isSelected || isCurrentTrack -> AppState.Selected
                trackOptionsState.isBlacklisted -> AppState.Error
                else -> AppState.Default
            },
        ]
    val surface = AppComponents.slot(CollectionsSlots.TrackSurface)[AppState.Default]
    val wash =
        appRowWash(
            amount =
                when {
                    isPressed -> surface.pressWash
                    isHovered || isFocused -> surface.hoverWash
                    else -> 0f
                },
            pressed = isPressed,
        )
    // The tile only remembers the first lambda; the row's track can change under the same key.
    val click by rememberUpdatedState(onTrackClick)
    val longClick by rememberUpdatedState(onSelect)

    var contextMenuOffset by remember { mutableStateOf<Offset?>(null) }
    val active = isHovered || isFocused

    Box(modifier = modifier) {
        MillenniumListTile(
            modifier =
                Modifier.combinedClickable(
                    interactionSource = interaction,
                    indication = null,
                    onClick = { click() },
                    onLongClick = { longClick() },
                ),
            selected = isSelected,
            background =
                wash.takeIf { !isSelected }
                    ?: look.background
                    ?: look.selectedBackground.takeIf { isCurrentTrack && !isSelected },
            selectedBackground = look.selectedBackground,
            onClick = null,
            onRightClick = { contextMenuOffset = it },
            title = {
                TextWithShimmer(
                    text = track.title,
                    style = look.titleStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            subtitle = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (track.explicit == true) ExplicitBadge()
                    ArtistChips(look = look, artists = track.artists, onArtistClick = onArtistClick)
                }
            },
            leading = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(look.leadingSpacing),
                ) {
                    if (isSelectionMode) {
                        Box(Modifier.width(look.indexWidth), contentAlignment = Alignment.Center) {
                            MillenniumCheckbox(
                                checked = isSelected,
                                onCheckedChange = { onSelect() },
                                label = "",
                                modifier = Modifier.withDescription(track.title),
                            )
                        }
                    } else if (columns.number) {
                        Box(Modifier.width(look.indexWidth).height(look.artworkSize), contentAlignment = Alignment.Center) {
                            when {
                                active && !isJamGuest && (!isCurrentTrack || onTogglePlayback != null) -> {
                                    RowPlayButton(
                                        pause = isCurrentTrack && isCurrentTrackPlaying,
                                        tint = null,
                                        look = look,
                                        onClick = if (isCurrentTrack) onTogglePlayback!! else onTrackClick,
                                    )
                                }

                                isCurrentTrack -> {
                                    PlayingIndicator(isCurrentTrackPlaying)
                                }

                                else -> {
                                    TextWithShimmer(
                                        text = number.toString(),
                                        style = look.indexStyle,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                            }
                        }
                    }

                    if (columns.artwork) {
                        Box(
                            modifier = Modifier.size(look.artworkSize).clip(look.artworkShape).shimmerApply(),
                            contentAlignment = Alignment.Center,
                        ) {
                            val model = track.artworkModel()
                            if (model == null) {
                                AppIcon(
                                    imageVector = Iconsax.IconsaxMusic,
                                    contentDescription = null,
                                    tint = AppTheme.colors.onSurfaceVariant,
                                    modifier = Modifier.size(look.overlayIconSize),
                                )
                            } else {
                                AsyncImage(
                                    model = model,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                            // Without a number column the artwork carries the playing mark.
                            if (!columns.number && isCurrentTrack) {
                                Box(
                                    Modifier.fillMaxSize().background(look.artworkOverlay),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    PlayingIndicator(isCurrentTrackPlaying, color = look.overlayIconTint)
                                }
                            }
                        }
                    }
                }
            },
            trailing = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(look.trailingSpacing),
                ) {
                    if (columns.album) {
                        Box(Modifier.width(look.albumMaxWidth)) {
                            track.album?.let { AlbumLink(it, look, onAlbumClick) }
                        }
                    }
                    if (columns.duration) {
                        TextWithShimmer(
                            text = track.durationMs.toDurationString(),
                            style = look.durationStyle,
                            textAlign = TextAlign.End,
                            modifier = Modifier.width(look.durationWidth),
                        )
                    }
                    when {
                        isSelectionMode -> {
                            Unit
                        }

                        columns.dropdownMenu -> {
                            TrackOptions(
                                track = track,
                                state = trackOptionsState,
                                onAction = onTrackOptionsAction,
                                onAlbumClick = { track.album?.let(onAlbumClick) },
                                isInJam = isInJam,
                                isJamGuest = isJamGuest,
                                onArtistClick = onArtistClick,
                                onSelect = onSelect,
                                showGoToAlbum = !columns.albumPage,
                            )
                        }

                        else -> {
                            MillenniumIconButton(
                                onClick = onShowOptionsClick,
                                style = MillenniumIconButtonStyle.Quiet,
                            ) {
                                AppIcon(
                                    imageVector = Iconsax.Iconsax3DotsMore,
                                    contentDescription = stringResource(Res.string.track_options_title),
                                    tint = AppTheme.colors.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            },
        )

        contextMenuOffset?.let { point ->
            AdaptiveDropdownBottomSheet(
                expanded = true,
                onExpandedChange = { if (!it) contextMenuOffset = null },
                items =
                    buildTrackMenuItems(
                        track = track,
                        state = trackOptionsState,
                        onAction = onTrackOptionsAction,
                        onAlbumClick = { track.album?.let(onAlbumClick) },
                        isInJam = isInJam,
                        isJamGuest = isJamGuest,
                        onArtistClick = onArtistClick,
                        onSelect = onSelect,
                        showGoToAlbum = !columns.albumPage,
                    ),
                headerDisplayMode = HeaderDisplayMode.OnlyInBottomSheet,
                menuMinWidth = surface.menuWidth,
                menuMaxHeight = surface.menuMaxHeight,
                header = { TrackOptionsSheetHeader(track = track) },
                passThroughOutsideClicks = true,
                modifier = Modifier.offset { IntOffset(point.x.roundToInt(), point.y.roundToInt()) },
                trigger = { Spacer(Modifier.size(1.dp)) },
            )
        }
    }
}

/** Play (or pause) where the track number was, while the row is hovered or focused. */
@Composable
private fun RowPlayButton(
    pause: Boolean,
    tint: Color?,
    look: TrackRowProps,
    onClick: () -> Unit,
) {
    val description =
        stringResource(if (pause) Res.string.player_pause_content_description else Res.string.player_play_content_description)
    Box(
        Modifier.fillMaxSize().clickable(interactionSource = null, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        AppIcon(
            imageVector = if (pause) Iconsax.IconsaxPause else Iconsax.IconsaxPlay,
            contentDescription = description,
            tint = tint,
            modifier = Modifier.size(look.overlayIconSize),
        )
    }
}

@Composable
private fun AlbumLink(
    album: MetadataAlbum.Detailed,
    look: TrackRowProps,
    onAlbumClick: (MetadataAlbum.Detailed) -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val isHovered by interaction.collectIsHoveredAsState()
    val isPressed by interaction.collectIsPressedAsState()
    val underlineColor = look.albumStyle.color.takeIf { it != Color.Unspecified } ?: AppTheme.colors.onSurfaceVariant
    TextWithShimmer(
        text = album.title,
        style = look.albumStyle,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier =
            Modifier
                .hoverable(interaction)
                .clickable(indication = null, interactionSource = interaction) { onAlbumClick(album) }
                .then(
                    if (isHovered || isPressed) {
                        Modifier.drawWithCache {
                            val height = 1.dp.toPx()
                            onDrawWithContent {
                                drawContent()
                                drawLine(
                                    color = underlineColor,
                                    start = Offset(0f, size.height - height),
                                    end = Offset(size.width, size.height - height),
                                    strokeWidth = height,
                                )
                            }
                        }
                    } else {
                        Modifier
                    },
                ),
    )
}

@Composable
private fun ExplicitBadge() {
    val look = AppComponents.slot(CollectionsSlots.ExplicitBadge)[AppState.Default]
    val description = stringResource(Res.string.track_explicit)
    Box(
        Modifier
            .padding(end = look.spacing)
            .size(look.size)
            .clip(look.shape)
            .background(look.background)
            .shimmerApply()
            .withDescription(description),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = stringResource(Res.string.track_explicit_letter), style = look.textStyle)
    }
}

@Composable
private fun ArtistChips(
    look: TrackRowProps,
    artists: List<MetadataArtist.Basic>,
    onArtistClick: (MetadataArtist.Basic) -> Unit,
) {
    val visibleArtists = artists.take(2)
    val remaining = artists.size - visibleArtists.size
    Row(
        horizontalArrangement = Arrangement.spacedBy(look.artistSpacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        visibleArtists.forEachIndexed { index, artist ->
            val last = index == visibleArtists.lastIndex
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f, fill = false),
            ) {
                val interaction = remember { MutableInteractionSource() }
                val isHovered by interaction.collectIsHoveredAsState()
                val isPressed by interaction.collectIsPressedAsState()
                TextWithShimmer(
                    text = artist.name,
                    style = look.artistStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textDecoration = if (isHovered || isPressed) TextDecoration.Underline else null,
                    modifier =
                        Modifier
                            .weight(1f, fill = false)
                            .clickable(indication = null, interactionSource = interaction) { onArtistClick(artist) },
                )
                if (!last) Text(",", style = look.artistSeparatorStyle)
            }
        }

        if (remaining > 0) {
            val description = stringResource(Res.string.track_all_artists)
            AdaptiveDropdownBottomSheet(
                items =
                    artists.map { artist ->
                        AdaptiveMenuItem(icon = Iconsax.User, label = artist.name, onClick = { onArtistClick(artist) })
                    },
                trigger = { onClick ->
                    TextWithShimmer(
                        text = stringResource(Res.string.track_list_more_artists, remaining),
                        style = look.artistStyle,
                        maxLines = 1,
                        modifier =
                            Modifier
                                .clickable(onClickLabel = description, onClick = onClick),
                    )
                },
            )
        }
    }
}

@Composable
private fun DiscHeader(number: Int) {
    val look = AppComponents.slot(CollectionsSlots.DiscHeader)[AppState.Default]
    Row(
        modifier = Modifier.fillMaxWidth().padding(look.padding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(look.spacing),
    ) {
        AppIcon(
            imageVector = Iconsax.IconsaxCd,
            contentDescription = null,
            tint = look.iconTint,
            modifier = Modifier.size(look.iconSize),
        )
        Text(text = stringResource(Res.string.track_disc_header, number), style = look.textStyle)
    }
}

@Composable
private fun ShimmerTrackListRow(
    index: Int,
    columns: RowColumns,
) {
    val dummyTrack = remember(index) { dummyTrackForShimmer(index) }
    SkeletonTree(true) {
        TrackListRow(
            number = index,
            track = dummyTrack,
            columns = columns,
            isCurrentTrack = false,
            isCurrentTrackPlaying = false,
            isSelectionMode = false,
            isSelected = false,
            onTrackClick = {},
            onSelect = {},
            onTogglePlayback = null,
            onTrackOptionsAction = {},
            trackOptionsState = TrackOptionsState(),
            isInJam = false,
            isJamGuest = false,
            onShowOptionsClick = {},
            onArtistClick = {},
            onAlbumClick = {},
        )
    }
}

private fun dummyTrackForShimmer(index: Int): MetadataTrack {
    val artist =
        MetadataArtist.Basic(id = "shimmer_artist_$index", name = "Artist Name", thumbnails = emptyList(), externalUri = null)
    return MetadataTrack(
        id = "shimmer_track_$index",
        title = "Track Title Here",
        durationMs = 210_000,
        trackNumber = index,
        discNumber = 1,
        artists = listOf(artist),
        album =
            MetadataAlbum.Detailed(
                releaseDate = null,
                genres = emptyList(),
                trackCount = 10,
                id = "shimmer_album_$index",
                title = "Album Name",
                description = null,
                thumbnails = emptyList(),
                albumType = MetadataAlbumType.Album,
                artists = listOf(artist),
                externalUri = null,
            ),
        thumbnails = null,
        explicit = false,
        popularity = 0,
        isrcCode = null,
        externalUri = null,
    )
}

@Composable
private fun TrackListError(
    message: String,
    onRetry: (() -> Unit)?,
) {
    val look = AppComponents.slot(ContentSlots.TrackListCard)[AppState.Default]
    if (onRetry == null) {
        TrackListFeedbackRow(message, isError = true)
        return
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(look.feedbackPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(Res.string.track_load_more_failed),
            style = look.feedbackStyle,
            color = look.errorColor,
            modifier = Modifier.weight(1f),
        )
        org.spotube.millennium.composables.MillenniumButton(
            onClick = onRetry,
            style = org.spotube.millennium.composables.MillenniumButtonStyle.Secondary,
        ) {
            Text(stringResource(Res.string.common_retry))
        }
    }
}

@Composable
private fun TrackListFeedbackRow(
    message: String,
    isError: Boolean = false,
) {
    val look = AppComponents.slot(ContentSlots.TrackListCard)[AppState.Default]
    TextWithShimmer(
        text = message,
        color = if (isError) look.errorColor else Color.Unspecified,
        style = look.feedbackStyle,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(look.feedbackPadding),
    )
}

internal fun Long.toDurationString(): String {
    val totalSeconds = (this / 1000).coerceAtLeast(0)
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "$minutes:${seconds.toString().padStart(2, '0')}"
}

fun previewTracks(): List<MetadataTrack> {
    val artists =
        listOf("Aria Vale", "Neon Harbor", "Echo Drift").mapIndexed { index, name ->
            MetadataArtist.Basic(id = "artist_${index + 1}", name = name, thumbnails = emptyList(), externalUri = null)
        }
    val album =
        MetadataAlbum.Detailed(
            releaseDate = null,
            genres = emptyList(),
            trackCount = 10,
            id = "album_1",
            title = "Night Drive Archives",
            description = null,
            thumbnails = listOf(Thumbnail(url = "https://picsum.photos/120", width = 120, height = 120)),
            albumType = MetadataAlbumType.Album,
            artists = artists.take(2),
            externalUri = null,
        )

    return listOf("Signal Bloom", "Static Horizon", "Last Train Echo").mapIndexed { index, title ->
        MetadataTrack(
            id = "track_${index + 1}",
            title = title,
            durationMs = 198_000L + index * 24_000L,
            trackNumber = index + 1,
            discNumber = 1,
            artists = artists.take(3 - index),
            album = album,
            thumbnails = null,
            explicit = index == 1,
            popularity = 80,
            isrcCode = null,
            externalUri = null,
        )
    }
}

@Composable
@Preview
private fun TrackListPreview() {
    Box(modifier = Modifier.fillMaxSize().appBackground()) {
        TrackList(
            tracks = previewTracks(),
            hasMore = true,
            isLoadingNextPage = true,
        )
    }
}
