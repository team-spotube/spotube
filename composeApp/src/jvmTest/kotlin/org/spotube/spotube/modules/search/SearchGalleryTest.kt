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

package org.spotube.spotube.modules.search

import androidx.compose.ui.geometry.Offset
import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseItem
import org.spotube.plugin_interfaces.plugin_apis.metadata.search.MetadataSupportedSearchType
import org.spotube.spotube.core.audioplayer.QueueCollectionEntry
import org.spotube.spotube.core.history.PlayedCollection
import org.spotube.spotube.core.history.RecentCollection
import org.spotube.spotube.core.playback.CollectionPlaybackState
import org.spotube.spotube.core.ui.component.TrackOptionsContext
import org.spotube.spotube.modules.home.DiscoverRenders
import org.spotube.spotube.modules.home.DiscoverRenders.Card
import org.spotube.spotube.modules.home.DiscoverRenders.Size
import org.spotube.spotube.modules.home.DiscoverRenders.album
import org.spotube.spotube.modules.home.DiscoverRenders.artist
import org.spotube.spotube.modules.home.DiscoverRenders.playlist
import org.spotube.spotube.modules.home.DiscoverRenders.render
import org.spotube.spotube.modules.home.DiscoverRenders.track
import org.spotube.spotube.modules.home.FeaturedItem
import org.spotube.spotube.modules.home.Paged
import kotlin.test.Test

/** Dev tool: renders Search to `build/redesign/discover/search-*.png`. */
class SearchGalleryTest {
    private val tabs = MetadataSupportedSearchType.entries.sortedBy { it != MetadataSupportedSearchType.ALL }
    private val songs =
        listOf(
            "The Less I Know the Better",
            "Let It Happen",
            "Borderline",
            "New Person, Same Old Mistakes",
            "Feels Like We Only Go Backwards",
            "Eventually",
            "Elephant",
            "Lost in Yesterday",
        ).mapIndexed { i, title -> track(110 + i, title, "Tame Impala") }
    private val albums =
        listOf("Currents", "The Slow Rush", "Lonerism", "Innerspeaker", "Deadbeat", "Live Versions", "B-Sides & Remixes")
            .mapIndexed { i, title -> MetadataBrowseItem.Album(album(130 + i, title, "Tame Impala")) }
    private val played =
        albums.map {
            RecentCollection(
                PlayedCollection(
                    QueueCollectionEntry.Album(it.data.id),
                    it.data.title,
                    "Tame Impala",
                    it.data.thumbnails
                        .first()
                        .url,
                ),
            )
        }
    private val context = TrackListContext(TrackOptionsContext(currentTrackId = songs[1].id), isPlaying = true)

    private val all =
        SearchContent.All(
            top = FeaturedItem(MetadataBrowseItem.Artist(artist(100, "Tame Impala")), CollectionPlaybackState.Idle),
            tracks = songs.take(5),
            rows =
                listOf(
                    SearchRow(
                        MetadataSupportedSearchType.ARTIST,
                        listOf("Pond", "Kevin Parker", "MGMT", "Unknown Mortal Orchestra", "Beach House", "Mac DeMarco")
                            .mapIndexed { i, name -> MetadataBrowseItem.Artist(artist(150 + i, name)) },
                    ),
                    SearchRow(MetadataSupportedSearchType.ALBUM, albums),
                    SearchRow(
                        MetadataSupportedSearchType.PLAYLIST,
                        listOf("This Is Tame Impala", "Tame Impala Radio", "Psychedelic Rock", "Indie Chill")
                            .mapIndexed { i, name -> MetadataBrowseItem.Playlist(playlist(170 + i, name)) },
                    ),
                ),
        )

    private fun search(
        name: String,
        state: SearchUiState,
        quick: Boolean = false,
        hoverAt: Offset? = null,
    ) {
        for (size in Size.entries) {
            render("discover", "search-$name", size, quick, hoverAt.takeIf { size == Size.Desktop }) {
                SearchPageContent(state, SearchEvents(), card = { item, m -> Card(item, m) })
            }
        }
    }

    private fun results(
        content: SearchContent,
        tab: MetadataSupportedSearchType,
        isSearching: Boolean = false,
    ) = SearchUiState("tame impala", isSearching = isSearching, tabs = tabs, selectedTab = tab, content = content, tracks = context)

    @Test
    fun landing() =
        search(
            "landing",
            SearchUiState(
                content =
                    SearchContent.Landing(
                        recentSearches = listOf("tame impala", "daft punk discovery", "lo-fi beats", "dua lipa", "the midnight"),
                        categories = DiscoverRenders.genres.drop(1),
                    ),
            ),
            hoverAt = Offset(300f, 130f),
        )

    @Test
    fun landingWithoutCategories() =
        search(
            "landing-played",
            SearchUiState(
                content =
                    SearchContent.Landing(recentSearches = listOf("tame impala", "daft punk discovery"), recentlyPlayed = played),
            ),
            quick = true,
        )

    @Test
    fun firstLanding() = search("landing-first", SearchUiState(), quick = true)

    @Test
    fun everything() = search("all", results(all, MetadataSupportedSearchType.ALL))

    @Test
    fun aSongOnTop() =
        search(
            "all-track",
            results(
                all.copy(top = FeaturedItem(MetadataBrowseItem.Track(songs[2]), CollectionPlaybackState.Playing)),
                MetadataSupportedSearchType.ALL,
                isSearching = true,
            ),
            quick = true,
        )

    @Test
    fun besideAPanel() =
        DiscoverRenders.renderBesidePanel("discover", "search") {
            SearchPageContent(results(all, MetadataSupportedSearchType.ALL), SearchEvents(), card = { item, m -> Card(item, m) })
        }

    @Test
    fun tracks() =
        search(
            "tracks",
            results(SearchContent.Tracks(Paged(songs, isLoading = false, loadMoreFailed = true)), MetadataSupportedSearchType.TRACK),
            quick = true,
        )

    @Test
    fun albums() =
        search(
            "albums",
            results(SearchContent.Cards(MetadataSupportedSearchType.ALBUM, Paged(albums, isLoading = false)), MetadataSupportedSearchType.ALBUM),
            quick = true,
        )

    @Test
    fun noAlbums() =
        search(
            "none",
            results(SearchContent.NoResults("tame impala", MetadataSupportedSearchType.ALBUM, canSearchAll = true), MetadataSupportedSearchType.ALBUM),
            quick = true,
        )

    @Test
    fun loading() =
        search(
            "loading",
            results(SearchContent.Loading(MetadataSupportedSearchType.ALL), MetadataSupportedSearchType.ALL, isSearching = true),
            quick = true,
        )
}
