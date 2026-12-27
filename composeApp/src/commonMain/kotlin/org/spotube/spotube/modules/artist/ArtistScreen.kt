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

package org.spotube.spotube.modules.artist

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composeunstyled.Text
import com.composeunstyled.currentWindowWidthBreakpoint
import compose.icons.FeatherIcons
import compose.icons.feathericons.Share2
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.spotube.millennium.adaptive.WindowBreakpoints
import org.spotube.plugin_interfaces.plugin_apis.metadata.album.MetadataAlbum
import org.spotube.plugin_interfaces.plugin_apis.metadata.artist.MetadataArtist
import org.spotube.plugin_interfaces.plugin_apis.metadata.playlist.MetadataPlaylist
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.jam.JamRole
import org.spotube.spotube.core.jam.JamRoomService
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.core.playback.CollectionPlaybackState
import org.spotube.spotube.core.ui.component.AdaptiveMenuItem
import org.spotube.spotube.core.ui.component.AlbumCard
import org.spotube.spotube.core.ui.component.ArtistCard
import org.spotube.spotube.core.ui.component.CollectionDetails
import org.spotube.spotube.core.ui.component.CollectionPageScaffold
import org.spotube.spotube.core.ui.component.CollectionTopBar
import org.spotube.spotube.core.ui.component.DefaultCollectionTopBar
import org.spotube.spotube.core.ui.component.ErrorDisplay
import org.spotube.spotube.core.ui.component.PlaylistCard
import org.spotube.spotube.core.ui.component.TrackList
import org.spotube.spotube.core.ui.component.TrackListActions
import org.spotube.spotube.core.ui.component.TrackListLayout
import org.spotube.spotube.core.ui.component.TrackListState
import org.spotube.spotube.core.ui.component.TrackOptionsState
import org.spotube.spotube.core.ui.component.albumTypeLabel
import org.spotube.spotube.core.ui.component.dragScrollable
import org.spotube.spotube.core.ui.component.releaseYear
import org.spotube.spotube.core.ui.component.verticalScrollbar
import org.spotube.spotube.core.ui.image.asArtworkModel
import org.spotube.spotube.core.ui.misc.SkeletonTree
import org.spotube.spotube.core.ui.misc.itemsWithUniqueKeys
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.CollectionsSlots
import org.spotube.spotube.core.ui.theming.engine.ContentSlots
import org.spotube.spotube.modules.shell.LocalAppShellBottomInset
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxAddSquare
import org.spotube.spotube.resources.iconsax.IconsaxUserRemove
import org.spotube.spotube.resources.iconsax.User
import spotube.composeapp.generated.resources.*
import kotlin.math.roundToInt

@Composable
fun ArtistScreen(
    viewModel: ArtistViewModel,
    audioPlayer: AudioPlayerInterface,
    navigationCommands: NavigationCommands,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val playback by viewModel.playback.collectAsStateWithLifecycle()
    val playbackUiState by viewModel.playbackUiState.collectAsStateWithLifecycle()
    val jamRoomService: JamRoomService = koinInject()
    val jamRole by jamRoomService.role.collectAsStateWithLifecycle()
    val playerState by audioPlayer.playerStateFlow.collectAsStateWithLifecycle()
    val savedArtistIds by viewModel.savedArtistIds.collectAsStateWithLifecycle()
    val blacklistedArtistIds by viewModel.blacklistedArtistIds.collectAsStateWithLifecycle()
    val trackOptionsContext by viewModel.trackOptionsContext.collectAsStateWithLifecycle()

    val loaded = state as? ArtistScreenState.Loaded
    val artistId = loaded?.artist?.id

    ArtistPage(
        state = state,
        playback = playback,
        isSaved = artistId in savedArtistIds,
        isBlacklisted = artistId in blacklistedArtistIds,
        isShuffleLoading = playbackUiState.isShuffleLoading,
        isAddToQueueLoading = playbackUiState.isAddToQueueLoading,
        list =
            TrackListState(
                tracks = loaded?.topTracks.orEmpty(),
                isLoading = state is ArtistScreenState.Loading,
                currentTrackId = trackOptionsContext.currentTrackId,
                isCurrentTrackPlaying = playerState == PlayerState.PLAYING || playerState == PlayerState.BUFFERING,
                isInJam = jamRole != null,
                isJamGuest = jamRole == JamRole.Guest,
            ),
        listActions =
            TrackListActions(
                onTrackClick = viewModel::playTopTracksFromTrack,
                onTrackOptionsAction = viewModel::handleTrackOptionsAction,
                onArtistClick = { navigationCommands.navigateTo(Routes.Artist(it.id)) },
                onAlbumClick = { navigationCommands.navigateTo(Routes.Album(it.id)) },
                onBulkDownload = viewModel::downloadTracks,
                onBulkAddToQueue = viewModel::addTracksToQueue,
                onBulkPlayNext = viewModel::playTracksNext,
                onBulkAddToPlaylist = viewModel::addToPlaylist,
                onBulkAddToJam = viewModel::addTracksToJam,
                onTogglePlayback = viewModel::togglePlayback,
            ),
        actions =
            ArtistPageActions(
                onPlay = viewModel::playTopTracks,
                onShuffle = viewModel::shuffleTopTracks,
                onAddToQueue = viewModel::addTopTracksToQueue,
                onToggleSaved = viewModel::toggleSavedArtist,
                onToggleBlacklist = { loaded?.artist?.let(viewModel::toggleArtistBlacklist) },
                onShare = viewModel::share,
                onRetry = viewModel::refresh,
                onAddToJam = { viewModel.addTracksToJam(loaded?.topTracks.orEmpty()) },
                onMoreAlbums = viewModel::loadMoreAlbums,
                onMoreRelatedArtists = viewModel::loadMoreRelatedArtists,
                onMorePlaylists = viewModel::loadMoreFeaturedPlaylists,
            ),
        trackOptionsState = trackOptionsContext::stateFor,
    )
}

internal data class ArtistPageActions(
    val onPlay: () -> Unit = {},
    val onShuffle: () -> Unit = {},
    val onAddToQueue: () -> Unit = {},
    val onToggleSaved: () -> Unit = {},
    val onToggleBlacklist: () -> Unit = {},
    val onShare: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onAddToJam: () -> Unit = {},
    val onMoreAlbums: () -> Unit = {},
    val onMoreRelatedArtists: () -> Unit = {},
    val onMorePlaylists: () -> Unit = {},
)

/** The artist page without its view model. The cards are passed in so headless renders can draw plain ones. */
@Composable
internal fun ArtistPage(
    state: ArtistScreenState,
    playback: CollectionPlaybackState,
    isSaved: Boolean,
    isBlacklisted: Boolean,
    list: TrackListState,
    listActions: TrackListActions,
    actions: ArtistPageActions,
    trackOptionsState: (MetadataTrack) -> TrackOptionsState,
    isShuffleLoading: Boolean = false,
    isAddToQueueLoading: Boolean = false,
    listState: LazyListState = rememberLazyListState(),
    topBar: CollectionTopBar = DefaultCollectionTopBar,
    albumCard: @Composable (MetadataAlbum.Detailed, String) -> Unit = { album, subtitle ->
        AlbumCard(album = album, subtitle = subtitle)
    },
    artistCard: @Composable (MetadataArtist.Basic) -> Unit = { ArtistCard(artist = it) },
    playlistCard: @Composable (MetadataPlaylist) -> Unit = { PlaylistCard(playlist = it) },
) {
    val loaded = state as? ArtistScreenState.Loaded
    val artist = loaded?.artist
    val artwork = artist?.thumbnails.asArtworkModel()

    CollectionPageScaffold(
        title = artist?.name.orEmpty(),
        artworkModel = artwork,
        playback = playback,
        onPlay = actions.onPlay,
        showPlay = !list.isJamGuest && artist != null,
        listState = listState,
        topBar = topBar,
    ) { onHeaderSize ->
        if (state is ArtistScreenState.Error) {
            ErrorDisplay(errorMessage = state.message, onRetry = actions.onRetry, modifier = Modifier.fillMaxSize())
            return@CollectionPageScaffold
        }
        val page = AppComponents.slot(CollectionsSlots.PageHeader)[AppState.Default]
        val surface = AppComponents.slot(CollectionsSlots.TrackSurface)[AppState.Default]
        val look = AppComponents.slot(ContentSlots.CollectionHeader)[AppState.Default]
        val compact = currentWindowWidthBreakpoint() isBelow WindowBreakpoints.Medium
        val direction = LocalLayoutDirection.current
        // Section titles line up with the text in the header and the rows.
        val inset =
            if (compact) {
                surface.compactHorizontalPadding + page.compactPadding.calculateStartPadding(direction)
            } else {
                surface.horizontalPadding + page.padding.calculateStartPadding(direction)
            }

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().verticalScrollbar(listState),
            horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding = PaddingValues(bottom = LocalAppShellBottomInset.current + page.sectionSpacing),
            verticalArrangement = Arrangement.spacedBy(page.sectionSpacing),
        ) {
            item(key = "header") {
                Box(
                    Modifier
                        .widthIn(max = surface.maxWidth)
                        .padding(horizontal = if (compact) surface.compactHorizontalPadding else surface.horizontalPadding)
                        .onSizeChanged { onHeaderSize(it.height) },
                ) {
                    SkeletonTree(artist == null) {
                        ArtistHeader(
                            artist,
                            artwork,
                            playback,
                            isSaved,
                            isBlacklisted,
                            list.isJamGuest,
                            isShuffleLoading,
                            isAddToQueueLoading,
                            loaded?.isSaving == true,
                            actions,
                        )
                    }
                }
            }

            if (artist == null || !loaded.topTracks.isEmpty()) {
                item(key = "top_tracks") {
                    Column(Modifier.widthIn(max = surface.maxWidth)) {
                        SectionTitle(stringResource(Res.string.artist_top_tracks), inset)
                        TrackList(
                            list = list,
                            actions = listActions,
                            layout = TrackListLayout(simplified = true, scrollable = false, showEmptyMessage = false),
                            trackOptionsState = trackOptionsState,
                        )
                    }
                }
            }

            if (loaded == null) return@LazyColumn

            if (loaded.albums.isNotEmpty() || loaded.albumsNextPagination != null) {
                cardRow("albums", Res.string.artist_discography, inset, surface.maxWidth, actions.onMoreAlbums) {
                    itemsWithUniqueKeys(loaded.albums, id = { it.id }) { album ->
                        val type = albumTypeLabel(album.albumType)
                        albumCard(album, listOfNotNull(releaseYear(album.releaseDate), type).joinToString(" · "))
                    }
                }
            }
            if (loaded.relatedArtists.isNotEmpty() || loaded.relatedArtistsNextPagination != null) {
                cardRow(
                    "related",
                    Res.string.artist_related_artists,
                    inset,
                    surface.maxWidth,
                    actions.onMoreRelatedArtists,
                ) {
                    itemsWithUniqueKeys(loaded.relatedArtists, id = { it.id }) { artistCard(it) }
                }
            }
            if (loaded.featuredPlaylists.isNotEmpty() || loaded.featuredPlaylistsNextPagination != null) {
                cardRow(
                    "playlists",
                    Res.string.artist_featured_playlists,
                    inset,
                    surface.maxWidth,
                    actions.onMorePlaylists,
                ) {
                    itemsWithUniqueKeys(loaded.featuredPlaylists, id = { it.id }) { playlistCard(it) }
                }
            }
            loaded.artist.biography?.takeIf { it.isNotBlank() }?.let { biography ->
                item(key = "about") {
                    Column(Modifier.widthIn(max = surface.maxWidth).fillMaxWidth()) {
                        SectionTitle(stringResource(Res.string.artist_about), inset)
                        Text(
                            text = biography,
                            style = look.descriptionStyle,
                            modifier = Modifier.widthIn(max = page.aboutMaxWidth).padding(horizontal = inset),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ArtistHeader(
    artist: MetadataArtist.Detailed?,
    artwork: Any?,
    playback: CollectionPlaybackState,
    isSaved: Boolean,
    isBlacklisted: Boolean,
    isJamGuest: Boolean,
    isShuffleLoading: Boolean,
    isAddToQueueLoading: Boolean,
    isSaving: Boolean,
    actions: ArtistPageActions,
) {
    val page = AppComponents.slot(CollectionsSlots.PageHeader)[AppState.Default]
    val addToQueue = stringResource(Res.string.artist_add_top_tracks_to_queue)
    val share = stringResource(Res.string.track_options_share)
    val blacklist =
        stringResource(if (isBlacklisted) Res.string.blacklist_remove else Res.string.blacklist_add)
    val menu =
        buildList {
            if (!isJamGuest) {
                add(
                    AdaptiveMenuItem(Iconsax.IconsaxAddSquare, addToQueue, actions.onAddToQueue, enabled = !isAddToQueueLoading),
                )
            }
            if (!artist?.externalUri.isNullOrBlank()) add(AdaptiveMenuItem(FeatherIcons.Share2, share, actions.onShare))
            add(AdaptiveMenuItem(Iconsax.IconsaxUserRemove, blacklist, actions.onToggleBlacklist))
        }
    val followers = artist?.followersCount?.let { formatFollowers(it) }
    val genres = artist?.genres?.joinToString(", ")?.takeIf { it.isNotBlank() }
    val blocked = stringResource(Res.string.media_blacklisted).takeIf { isBlacklisted }

    CollectionDetails(
        title = artist?.name ?: stringResource(Res.string.common_loading),
        description = genres.orEmpty(),
        imageURL = "",
        imageModel = artwork,
        placeholderIcon = Iconsax.User,
        artworkShape = page.roundArtworkShape,
        typeLabel = stringResource(Res.string.collection_type_artist),
        meta = listOfNotNull(followers, blocked),
        ownerName = "",
        ownerImageURL = null,
        onOwnerClick = null,
        onPlay = actions.onPlay,
        onShufflePlay = actions.onShuffle,
        isPlaying = playback == CollectionPlaybackState.Playing,
        isCurrent = playback.isCurrent,
        isPlayLoading = playback == CollectionPlaybackState.Loading,
        isShuffleLoading = isShuffleLoading,
        isAddToQueueLoading = isAddToQueueLoading,
        isFollowing = isSaved,
        isFollowLoading = isSaving,
        onFollowClick = actions.onToggleSaved,
        followLabel = stringResource(Res.string.collection_details_follow),
        unfollowLabel = stringResource(Res.string.collection_details_unfollow),
        menuItems = menu,
        isJamGuest = isJamGuest,
        onAddToJam = actions.onAddToJam,
    )
}

@Composable
private fun SectionTitle(
    title: String,
    inset: Dp,
) {
    val page = AppComponents.slot(CollectionsSlots.PageHeader)[AppState.Default]
    Text(
        text = title,
        style = page.sectionTitleStyle,
        modifier =
            Modifier
                .padding(start = inset, end = inset, bottom = page.actionSpacing * 2)
                .semantics { heading() },
    )
}

/** A titled row of cards that asks for more as its end comes into view. */
private fun LazyListScope.cardRow(
    key: String,
    title: org.jetbrains.compose.resources.StringResource,
    inset: Dp,
    maxWidth: Dp,
    onLoadMore: () -> Unit,
    content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
) {
    item(key = key) {
        val rowState = rememberLazyListState()
        val loadMore by rememberUpdatedState(onLoadMore)
        val look = AppComponents.slot(ContentSlots.CollectionHeader)[AppState.Default]

        LaunchedEffect(rowState) {
            snapshotFlow { rowState.layoutInfo }
                .map { it.visibleItemsInfo.lastOrNull()?.index to it.totalItemsCount }
                .distinctUntilChanged()
                .collect { (lastVisible, total) ->
                    if (lastVisible != null && total > 0 && lastVisible >= total - 2) loadMore()
                }
        }

        Column(Modifier.widthIn(max = maxWidth).fillMaxWidth()) {
            SectionTitle(stringResource(title), inset)
            LazyRow(
                state = rowState,
                modifier = Modifier.dragScrollable(rowState),
                // A card's text is already inset from its edge.
                contentPadding = PaddingValues(horizontal = (inset - look.compactSpacing).coerceAtLeast(look.compactSpacing)),
                horizontalArrangement = Arrangement.spacedBy(look.compactSpacing),
                verticalAlignment = Alignment.Top,
                content = content,
            )
        }
    }
}

@Composable
private fun formatFollowers(count: Int?): String {
    if (count == null) return stringResource(Res.string.artist_followers_unavailable)
    return when {
        count >= 1_000_000_000 -> stringResource(Res.string.artist_followers_billions, formatAbbreviatedCount(count, 1_000_000_000))
        count >= 1_000_000 -> stringResource(Res.string.artist_followers_millions, formatAbbreviatedCount(count, 1_000_000))
        count >= 1_000 -> stringResource(Res.string.artist_followers_thousands, formatAbbreviatedCount(count, 1_000))
        else -> pluralStringResource(Res.plurals.artist_followers_count, count, count)
    }
}

private fun formatAbbreviatedCount(
    count: Int,
    divisor: Int,
): String {
    val scaled = count / divisor.toDouble()
    val rounded = (scaled * 10).roundToInt() / 10.0
    return if (rounded % 1.0 == 0.0) {
        rounded.toInt().toString()
    } else {
        rounded.toString()
    }
}
