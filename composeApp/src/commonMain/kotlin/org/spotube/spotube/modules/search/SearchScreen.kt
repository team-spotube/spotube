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

@file:Suppress("MatchingDeclarationName")

package org.spotube.spotube.modules.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composeunstyled.Text
import com.composeunstyled.currentWindowWidthBreakpoint
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel
import org.spotube.millennium.adaptive.WindowBreakpoints
import org.spotube.millennium.composables.MillenniumButton
import org.spotube.millennium.composables.MillenniumButtonStyle
import org.spotube.millennium.theme.millenniumActionPointer
import org.spotube.millennium.theme.millenniumSurface
import org.spotube.plugin_interfaces.plugin_apis.metadata.artist.MetadataArtist
import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseGenre
import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseItem
import org.spotube.plugin_interfaces.plugin_apis.metadata.search.MetadataSupportedSearchType
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.history.RecentCollection
import org.spotube.spotube.core.jam.JamRole
import org.spotube.spotube.core.ui.component.AdaptiveDialogBottomSheet
import org.spotube.spotube.core.ui.component.ApplicationMainBar
import org.spotube.spotube.core.ui.component.ErrorDisplay
import org.spotube.spotube.core.ui.component.TrackList
import org.spotube.spotube.core.ui.component.TrackOptionsAction
import org.spotube.spotube.core.ui.component.cards.AvatarListTile
import org.spotube.spotube.core.ui.component.cards.MediaArtwork
import org.spotube.spotube.core.ui.component.cards.MediaEmptyState
import org.spotube.spotube.core.ui.component.verticalScrollbar
import org.spotube.spotube.core.ui.image.asArtworkModel
import org.spotube.spotube.core.ui.misc.MeasuredPage
import org.spotube.spotube.core.ui.misc.PageWidth
import org.spotube.spotube.core.ui.misc.currentPageWidth
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.core.ui.theming.appBackground
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.DiscoverSlots
import org.spotube.spotube.getPlatform
import org.spotube.spotube.isDesktop
import org.spotube.spotube.modules.home.BrowseGrid
import org.spotube.spotube.modules.home.BrowseItemCard
import org.spotube.spotube.modules.home.CardRow
import org.spotube.spotube.modules.home.FeaturedItem
import org.spotube.spotube.modules.home.LoadMoreFailed
import org.spotube.spotube.modules.home.Paged
import org.spotube.spotube.modules.home.PlayToggle
import org.spotube.spotube.modules.home.RowSkeleton
import org.spotube.spotube.modules.home.SectionTitle
import org.spotube.spotube.modules.home.TabStrip
import org.spotube.spotube.modules.home.artwork
import org.spotube.spotube.modules.home.title
import org.spotube.spotube.modules.shell.LocalAppShellBottomInset
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxMusic
import org.spotube.spotube.resources.iconsax.IconsaxSearch
import org.spotube.spotube.resources.iconsax.User
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.library_tab_albums
import spotube.composeapp.generated.resources.library_tab_artists
import spotube.composeapp.generated.resources.library_tab_playlists
import spotube.composeapp.generated.resources.media_artist
import spotube.composeapp.generated.resources.media_playlist
import spotube.composeapp.generated.resources.media_user
import spotube.composeapp.generated.resources.search_artists_title
import spotube.composeapp.generated.resources.search_everything
import spotube.composeapp.generated.resources.search_kind_album
import spotube.composeapp.generated.resources.search_kind_by
import spotube.composeapp.generated.resources.search_kind_track
import spotube.composeapp.generated.resources.search_no_albums_for
import spotube.composeapp.generated.resources.search_no_artists_for
import spotube.composeapp.generated.resources.search_no_playlists_for
import spotube.composeapp.generated.resources.search_no_tracks_for
import spotube.composeapp.generated.resources.search_no_users_for
import spotube.composeapp.generated.resources.search_nothing_for
import spotube.composeapp.generated.resources.search_nothing_hint
import spotube.composeapp.generated.resources.search_section_tracks
import spotube.composeapp.generated.resources.search_section_users
import spotube.composeapp.generated.resources.search_tab_all
import spotube.composeapp.generated.resources.search_top_result
import spotube.composeapp.generated.resources.search_unsupported_message
import spotube.composeapp.generated.resources.search_unsupported_title

/** What Search's content sends back. */
internal class SearchEvents(
    val onQueryChange: (String) -> Unit = {},
    val onSubmit: () -> Unit = {},
    val onRecentSearchClick: (String) -> Unit = {},
    val onRemoveRecentSearch: (String) -> Unit = {},
    val onClearRecentSearches: () -> Unit = {},
    val onOpenCategory: (MetadataBrowseGenre) -> Unit = {},
    val onOpenRecentPlay: (RecentCollection) -> Unit = {},
    val onToggleRecentPlay: (RecentCollection) -> Unit = {},
    val onSelectTab: (MetadataSupportedSearchType) -> Unit = {},
    val onRetry: () -> Unit = {},
    val onLoadMore: () -> Unit = {},
    val onItemsVisible: (Int?, Int) -> Unit = { _, _ -> },
    val onResultOpened: () -> Unit = {},
    val onOpenTop: (FeaturedItem) -> Unit = {},
    val onToggleTop: (FeaturedItem) -> Unit = {},
    val onPlayTrack: (MetadataTrack) -> Unit = {},
    val onTrackAction: (MetadataTrack, TrackOptionsAction) -> Unit = { _, _ -> },
    val onBulkAction: (List<MetadataTrack>, BulkTrackAction) -> Unit = { _, _ -> },
    val onOpenArtist: (String) -> Unit = {},
    val onOpenAlbum: (String) -> Unit = {},
    val onShowArtists: (MetadataTrack) -> Unit = {},
    val onDismissArtists: () -> Unit = {},
)

@Composable
fun SearchScreen(viewModel: SearchScreenViewModel = koinViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val events =
        remember(viewModel) {
            SearchEvents(
                onQueryChange = viewModel::onQueryChange,
                onSubmit = viewModel::onSubmit,
                onRecentSearchClick = viewModel::onRecentSearchClick,
                onRemoveRecentSearch = viewModel::removeRecentSearch,
                onClearRecentSearches = viewModel::clearRecentSearches,
                onOpenCategory = viewModel::openCategory,
                onOpenRecentPlay = viewModel::openRecentPlay,
                onToggleRecentPlay = viewModel::toggleRecentPlay,
                onSelectTab = viewModel::selectTab,
                onRetry = viewModel::retry,
                onLoadMore = viewModel::loadMore,
                onItemsVisible = viewModel::onItemsVisible,
                onResultOpened = viewModel::onResultOpened,
                onOpenTop = viewModel::openTopResult,
                onToggleTop = viewModel::toggleTopResult,
                onPlayTrack = viewModel::playTrack,
                onTrackAction = viewModel::onTrackAction,
                onBulkAction = viewModel::onBulkAction,
                onOpenArtist = viewModel::openArtist,
                onOpenAlbum = viewModel::openAlbum,
                onShowArtists = viewModel::showArtists,
                onDismissArtists = viewModel::dismissArtists,
            )
        }
    val hasTitleBar = currentWindowWidthBreakpoint() isAtLeast WindowBreakpoints.Expanded && getPlatform().isDesktop()
    Column(Modifier.fillMaxSize().appBackground().windowInsetsPadding(WindowInsets.statusBars)) {
        if (hasTitleBar) ApplicationMainBar(backButton = false)
        MeasuredPage(Modifier.weight(1f)) { SearchPageContent(state, events) }
    }
}

@Composable
internal fun SearchPageContent(
    state: SearchUiState,
    events: SearchEvents,
    card: @Composable (MetadataBrowseItem, Modifier) -> Unit = { item, modifier -> BrowseItemCard(item, modifier) },
) {
    val page = AppComponents.slot(DiscoverSlots.SearchPage)[AppState.Default]
    // The cards open and play by themselves, so the search is remembered from outside.
    val resultCard: @Composable (MetadataBrowseItem, Modifier) -> Unit = { item, modifier ->
        card(item, modifier.onActivated(events.onResultOpened))
    }
    Column(Modifier.fillMaxSize()) {
        SearchField(
            query = state.query,
            queryRevision = state.queryRevision,
            suggestions = state.suggestions,
            onQueryChange = events.onQueryChange,
            onSubmit = events.onSubmit,
            onSuggestionClick = events.onRecentSearchClick,
            onClearHistory = events.onClearRecentSearches,
            modifier = Modifier.padding(page.fieldPadding),
        )
        if (state.tabs.size > 1) {
            TabStrip(
                tabs = state.tabs,
                isSelected = { it == state.selectedTab },
                label = { stringResource(it.tabTitle) },
                onSelect = events.onSelectTab,
                padding = page.tabsPadding,
                spacing = page.tabsSpacing,
            )
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            // A list of its own per tab, so none opens at another one's scroll position.
            key(state.selectedTab, state.content::class) {
                when (val content = state.content) {
                    is SearchContent.Landing -> {
                        SearchLanding(content, events)
                    }

                    is SearchContent.Loading -> {
                        SearchSkeleton(content.type)
                    }

                    is SearchContent.Error -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            ErrorDisplay(content.message, events.onRetry)
                        }
                    }

                    SearchContent.Unsupported -> {
                        MediaEmptyState(
                            Iconsax.IconsaxSearch,
                            stringResource(Res.string.search_unsupported_title),
                            description = stringResource(Res.string.search_unsupported_message),
                        )
                    }

                    is SearchContent.NoResults -> {
                        NoResults(content, events)
                    }

                    is SearchContent.All -> {
                        AllResults(content, state.tabs, state.tracks, events, resultCard)
                    }

                    is SearchContent.Tracks -> {
                        TrackResults(content.page, state.tracks, events)
                    }

                    is SearchContent.Cards -> {
                        BrowseGrid(content.page, events.onLoadMore, events.onItemsVisible, resultCard)
                    }
                }
            }
        }
    }
    if (state.artistChoice.isNotEmpty()) {
        ArtistChoice(state.artistChoice, events.onOpenArtist, events.onDismissArtists)
    }
}

@Composable
private fun NoResults(
    state: SearchContent.NoResults,
    events: SearchEvents,
) {
    MediaEmptyState(
        Iconsax.IconsaxSearch,
        stringResource(state.type.emptyTitle, state.query),
        description = if (state.canSearchAll) null else stringResource(Res.string.search_nothing_hint),
        action =
            if (!state.canSearchAll) {
                null
            } else {
                {
                    MillenniumButton(
                        onClick = { events.onSelectTab(MetadataSupportedSearchType.ALL) },
                        style = MillenniumButtonStyle.Secondary,
                    ) { Text(stringResource(Res.string.search_everything)) }
                }
            },
    )
}

@Composable
private fun AllResults(
    results: SearchContent.All,
    tabs: List<MetadataSupportedSearchType>,
    context: TrackListContext,
    events: SearchEvents,
    card: @Composable (MetadataBrowseItem, Modifier) -> Unit,
) {
    val page = AppComponents.slot(DiscoverSlots.SearchPage)[AppState.Default]
    val listState = rememberLazyListState()
    val sideBySide = currentPageWidth() == PageWidth.Expanded
    // The mixed results may hold kinds the plugin can't search on their own.
    val seeAll = { type: MetadataSupportedSearchType ->
        if (type in tabs) ({ events.onSelectTab(type) }) else null
    }
    val seeTracks = seeAll(MetadataSupportedSearchType.TRACK)
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().verticalScrollbar(listState),
        contentPadding =
            PaddingValues(top = page.sectionSpacing / 2, bottom = page.sectionSpacing + LocalAppShellBottomInset.current),
        verticalArrangement = Arrangement.spacedBy(page.sectionSpacing),
    ) {
        if (sideBySide && results.tracks.isNotEmpty()) {
            item(key = "top") {
                Row(Modifier.fillMaxWidth()) {
                    TopSection(results.top, events, Modifier.weight(2f))
                    TracksSection(results.tracks, context, events, seeTracks, Modifier.weight(3f))
                }
            }
        } else {
            item(key = "top") { TopSection(results.top, events) }
            if (results.tracks.isNotEmpty()) {
                item(key = "tracks") { TracksSection(results.tracks, context, events, seeTracks) }
            }
        }
        items(results.rows.size, key = { results.rows[it].type }) { index ->
            val row = results.rows[index]
            CardRow(
                title = stringResource(row.type.tabTitle),
                items = row.items,
                onSeeAll = seeAll(row.type),
                card = card,
            )
        }
    }
}

@Composable
private fun TopSection(
    item: FeaturedItem,
    events: SearchEvents,
    modifier: Modifier = Modifier,
) {
    val page = AppComponents.slot(DiscoverSlots.SearchPage)[AppState.Default]
    val action = AppComponents.slot(DiscoverSlots.SectionAction)[AppState.Default]
    Column(modifier, verticalArrangement = Arrangement.spacedBy(page.titleSpacing)) {
        Box(Modifier.heightIn(min = action.actionHeight), contentAlignment = Alignment.CenterStart) {
            SectionTitle(stringResource(Res.string.search_top_result))
        }
        TopResult(
            item,
            { events.onOpenTop(item) },
            { events.onToggleTop(item) },
            Modifier.padding(horizontal = page.horizontalPadding),
        )
    }
}

@Composable
private fun TopResult(
    item: FeaturedItem,
    onOpen: () -> Unit,
    onTogglePlay: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val look = AppComponents.slot(DiscoverSlots.TopResult)[interaction.appState(item.playback.isCurrent)]
    val isPerson = item.item is MetadataBrowseItem.Artist || item.item is MetadataBrowseItem.User
    val canOpen = item.item !is MetadataBrowseItem.User
    Row(
        modifier
            .widthIn(max = look.maxWidth)
            .fillMaxWidth()
            .millenniumSurface(
                background = look.background,
                shape = look.shape,
                borderColor = look.borderColor,
                borderWidth = look.borderWidth,
            ).clip(look.shape)
            .then(
                if (!canOpen) {
                    Modifier
                } else {
                    Modifier.millenniumActionPointer().clickable(interaction, indication = null, role = Role.Button, onClick = onOpen)
                },
            ).padding(look.padding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(look.spacing),
    ) {
        MediaArtwork(
            model = item.item.artwork(),
            title = item.item.title,
            modifier = Modifier.size(look.artworkSize),
            shape = if (isPerson) CircleShape else look.artworkShape,
            placeholderIcon = if (isPerson) Iconsax.User else Iconsax.IconsaxMusic,
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(look.textSpacing)) {
            Text(item.item.title, style = look.titleStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(item.item.kindAndArtists(), style = look.subtitleStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (!isPerson) {
            PlayToggle(item.playback, item.item.title, onTogglePlay, look.playSize, look.playIconSize)
        }
    }
}

@Composable
private fun TracksSection(
    tracks: List<MetadataTrack>,
    context: TrackListContext,
    events: SearchEvents,
    onSeeAll: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        SectionTitle(stringResource(Res.string.search_section_tracks), onAction = onSeeAll)
        SearchTrackList(Paged(tracks, isLoading = false), context, events, scrollable = false)
    }
}

@Composable
private fun TrackResults(
    page: Paged<MetadataTrack>,
    context: TrackListContext,
    events: SearchEvents,
) = SearchTrackList(page, context, events, scrollable = true)

@Composable
private fun SearchTrackList(
    page: Paged<MetadataTrack>,
    context: TrackListContext,
    events: SearchEvents,
    scrollable: Boolean,
) {
    TrackList(
        tracks = page.items,
        // A failed page waits for the retry below instead of failing again on every scroll.
        hasMore = page.hasMore && !page.loadMoreFailed,
        isLoadingNextPage = page.isLoadingMore,
        footerContent = if (page.loadMoreFailed) ({ LoadMoreFailed(events.onLoadMore) }) else null,
        onLoadNextPage = events.onLoadMore,
        onTrackClick = events.onPlayTrack,
        onTrackOptionsAction = events.onTrackAction,
        onArtistClick = { events.onOpenArtist(it.id) },
        onAlbumClick = { events.onOpenAlbum(it.id) },
        onArtistsOverflowClick = events.onShowArtists,
        onBulkDownload = { events.onBulkAction(it, BulkTrackAction.Download) },
        onBulkAddToQueue = { events.onBulkAction(it, BulkTrackAction.AddToQueue) },
        onBulkPlayNext = { events.onBulkAction(it, BulkTrackAction.PlayNext) },
        onBulkAddToPlaylist = { events.onBulkAction(it, BulkTrackAction.AddToPlaylist) },
        onBulkAddToJam = { events.onBulkAction(it, BulkTrackAction.AddToJam) },
        isInJam = context.jamRole != null,
        isJamGuest = context.jamRole == JamRole.Guest,
        currentTrackId = context.options.currentTrackId,
        isCurrentTrackPlaying = context.isPlaying,
        trackOptionsState = context.options::stateFor,
        simplified = true,
        scrollable = scrollable,
    )
}

@Composable
private fun SearchSkeleton(type: MetadataSupportedSearchType?) {
    val page = AppComponents.slot(DiscoverSlots.SearchPage)[AppState.Default]
    when (type) {
        null, MetadataSupportedSearchType.ALL -> {
            Column(
                Modifier.fillMaxSize().padding(top = page.sectionSpacing / 2),
                verticalArrangement = Arrangement.spacedBy(page.sectionSpacing),
            ) {
                TrackList(isLoading = true, simplified = true, scrollable = false)
                RowSkeleton()
            }
        }

        MetadataSupportedSearchType.TRACK -> {
            TrackList(isLoading = true, simplified = true)
        }

        else -> {
            BrowseGrid(Paged(), {}, { _, _ -> }, card = { _, _ -> })
        }
    }
}

/** Songs with more artists than their row can show. */
@Composable
private fun ArtistChoice(
    artists: List<MetadataArtist.Basic>,
    onOpen: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val title = stringResource(Res.string.search_artists_title)
    AdaptiveDialogBottomSheet(
        onDismiss = onDismiss,
        title = { Text(title, style = AppTheme.typography.titleMedium) },
        dialogTitle = title,
    ) {
        Column {
            for (artist in artists) {
                AvatarListTile(
                    title = artist.name,
                    imageModel = artist.thumbnails.asArtworkModel(),
                    onClick = { onOpen(artist.id) },
                )
            }
        }
    }
}

/** Tells that what is inside was tapped or pressed, without getting in its way. */
private fun Modifier.onActivated(action: () -> Unit): Modifier =
    this
        .pointerInput(action) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                if (waitForUpOrCancellation(PointerEventPass.Initial) != null) action()
            }
        }.onPreviewKeyEvent { event ->
            if (event.type == KeyEventType.KeyUp && (event.key == Key.Enter || event.key == Key.Spacebar)) action()
            false
        }

@Composable
private fun MetadataBrowseItem.kindAndArtists(): String {
    val kind =
        stringResource(
            when (this) {
                is MetadataBrowseItem.Album -> Res.string.search_kind_album
                is MetadataBrowseItem.Artist -> Res.string.media_artist
                is MetadataBrowseItem.Playlist -> Res.string.media_playlist
                is MetadataBrowseItem.Track -> Res.string.search_kind_track
                is MetadataBrowseItem.User -> Res.string.media_user
            },
        )
    val by =
        when (this) {
            is MetadataBrowseItem.Album -> data.artists.joinToString { it.name }
            is MetadataBrowseItem.Track -> data.artists.joinToString { it.name }
            is MetadataBrowseItem.Playlist -> data.owner?.let { it.displayName ?: it.username }.orEmpty()
            is MetadataBrowseItem.Artist, is MetadataBrowseItem.User -> ""
        }
    return if (by.isBlank()) kind else stringResource(Res.string.search_kind_by, kind, by)
}

private val MetadataSupportedSearchType.tabTitle: StringResource
    get() =
        when (this) {
            MetadataSupportedSearchType.ALL -> Res.string.search_tab_all
            MetadataSupportedSearchType.TRACK -> Res.string.search_section_tracks
            MetadataSupportedSearchType.PLAYLIST -> Res.string.library_tab_playlists
            MetadataSupportedSearchType.ALBUM -> Res.string.library_tab_albums
            MetadataSupportedSearchType.ARTIST -> Res.string.library_tab_artists
            MetadataSupportedSearchType.USER -> Res.string.search_section_users
        }

private val MetadataSupportedSearchType.emptyTitle: StringResource
    get() =
        when (this) {
            MetadataSupportedSearchType.ALL -> Res.string.search_nothing_for
            MetadataSupportedSearchType.TRACK -> Res.string.search_no_tracks_for
            MetadataSupportedSearchType.PLAYLIST -> Res.string.search_no_playlists_for
            MetadataSupportedSearchType.ALBUM -> Res.string.search_no_albums_for
            MetadataSupportedSearchType.ARTIST -> Res.string.search_no_artists_for
            MetadataSupportedSearchType.USER -> Res.string.search_no_users_for
        }
