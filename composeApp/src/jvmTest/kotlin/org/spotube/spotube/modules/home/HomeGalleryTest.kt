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

package org.spotube.spotube.modules.home

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.geometry.Offset
import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseItem
import org.spotube.spotube.core.audioplayer.QueueCollectionEntry
import org.spotube.spotube.core.history.PlayedCollection
import org.spotube.spotube.core.history.RecentCollection
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.core.playback.CollectionPlaybackState
import org.spotube.spotube.modules.home.DiscoverRenders.Card
import org.spotube.spotube.modules.home.DiscoverRenders.Size
import org.spotube.spotube.modules.home.DiscoverRenders.album
import org.spotube.spotube.modules.home.DiscoverRenders.art
import org.spotube.spotube.modules.home.DiscoverRenders.playlist
import org.spotube.spotube.modules.home.DiscoverRenders.render
import org.spotube.spotube.modules.home.DiscoverRenders.track
import kotlin.test.Test

/** Dev tool: renders Home to `build/redesign/discover/home-*.png`. */
class HomeGalleryTest {
    internal val recent =
        listOf(
            "Late Night Drive",
            "Discovery",
            "",
            "Focus Flow",
            "Random Access Memories (10th Anniversary Edition)",
            "Morning Coffee",
            "Currents",
            "Road Trip 2026",
        ).mapIndexed { i, title ->
            val entry =
                when {
                    title.isEmpty() -> QueueCollectionEntry.SavedTracks
                    i % 2 == 0 -> QueueCollectionEntry.Playlist("p$i")
                    else -> QueueCollectionEntry.Album("a$i")
                }
            RecentCollection(
                PlayedCollection(entry, title, artworkUrl = if (title.isEmpty()) null else art(i)),
                playback = if (i == 1) CollectionPlaybackState.Playing else CollectionPlaybackState.Idle,
            )
        }

    private val featured =
        listOf(
            album(20, "Midnight Signals", "Aurora Lane"),
            playlist(21, "New Music Friday"),
            album(22, "Glass Houses", "The Paper Kites"),
            playlist(23, "Deep Focus"),
            album(24, "Saltwater", "Coastal Kin"),
        ).map {
            FeaturedItem(
                if (it is org.spotube.plugin_interfaces.plugin_apis.metadata.album.MetadataAlbum.Basic) {
                    MetadataBrowseItem.Album(it)
                } else {
                    MetadataBrowseItem.Playlist(it as org.spotube.plugin_interfaces.plugin_apis.metadata.playlist.MetadataPlaylist)
                },
                CollectionPlaybackState.Idle,
            )
        }

    private fun section(
        index: Int,
        title: String,
        about: String?,
        items: List<MetadataBrowseItem>,
        more: Boolean = false,
    ) = HomeSection("s$index", title, about, items, if (more) Routes.BrowseSection("g", "s$index", title) else null)

    private val sections =
        listOf(
            section(
                1,
                "Made for you",
                "Mixes built from what you play",
                listOf(
                    "Daily Mix 1",
                    "Daily Mix 2",
                    "Discover Weekly",
                    "Release Radar",
                    "On Repeat",
                    "Chill Mix",
                    "Indie Mix",
                    "Throwback Mix",
                    "Dance Mix",
                ).mapIndexed { i, t ->
                    MetadataBrowseItem.Playlist(playlist(40 + i, t, "Tame Impala, Beach House, M83 and more"))
                },
                more = true,
            ),
            section(
                2,
                "New releases",
                null,
                listOf("Neon Tides", "Paper Moons", "Halcyon", "Low Orbit", "Soft Machines", "Evergreen", "Static Bloom", "Northbound", "Tangerine")
                    .mapIndexed { i, t -> MetadataBrowseItem.Album(album(60 + i, t, listOf("Ivy Park", "Low Roar", "Sable Hart")[i % 3])) },
                more = true,
            ),
            section(
                3,
                "Trending songs",
                null,
                listOf("Borderline", "Afterglow", "Kerosene", "Honeycomb", "Gravity", "Paris, 3 AM", "Slow Burn", "Undertow")
                    .mapIndexed { i, t -> MetadataBrowseItem.Track(track(80 + i, t, "Tame Impala")) },
            ),
        )

    private fun data(hasHistory: Boolean) =
        HomeBrowse.Data(
            featured = featured,
            genres = DiscoverRenders.genres,
            selectedGenreId = "For you",
            sections = sections,
            carouselAfter = if (hasHistory) 2 else 0,
        )

    private fun home(
        name: String,
        state: HomeUiState,
        quick: Boolean = false,
        hoverAt: Offset? = null,
        scrollTo: Int = 0,
    ) {
        for (size in Size.entries) {
            render("discover", "home-$name", size, quick, hoverAt.takeIf { size == Size.Desktop }) {
                HomeContent(state, HomeEvents(), rememberLazyListState(scrollTo), firstRun = {}, card = { item, m -> Card(item, m) })
            }
        }
    }

    @Test
    fun withHistory() = home("history", HomeUiState(recent, data(true)), hoverAt = Offset(1000f, 90f))

    @Test
    fun scrolledToTheCarousel() = home("history-carousel", HomeUiState(recent, data(true)), quick = true, scrollTo = 3)

    @Test
    fun withoutHistory() = home("new", HomeUiState(emptyList(), data(false)), quick = true)

    @Test
    fun withoutPlugin() = home("noplugin", HomeUiState(recent.take(5), HomeBrowse.NoPlugin(hasInstalledPlugins = false)), quick = true)

    @Test
    fun loading() = home("loading", HomeUiState(recent, HomeBrowse.Loading), quick = true)

    @Test
    fun besideAPanel() =
        DiscoverRenders.renderBesidePanel("discover", "home") {
            HomeContent(HomeUiState(recent, data(true)), HomeEvents(), rememberLazyListState(), firstRun = {}, card = { item, m -> Card(item, m) })
        }

    @Test
    fun seeAll() {
        for (size in Size.entries) {
            render("discover", "home-seeall", size, quick = true) {
                BrowseSectionContent(
                    Paged(sections[1].items + sections[0].items, isLoading = false, loadMoreFailed = true),
                    {},
                    {},
                    { _, _ -> },
                    card = { item, m -> Card(item, m) },
                )
            }
        }
    }
}
