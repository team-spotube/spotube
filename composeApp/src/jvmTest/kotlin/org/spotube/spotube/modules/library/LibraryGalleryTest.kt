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

package org.spotube.spotube.modules.library

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import org.spotube.millennium.composables.MillenniumTopAppBar
import org.spotube.spotube.core.library.CollectionKind
import org.spotube.spotube.core.ui.component.cards.AvatarCard
import org.spotube.spotube.core.ui.component.cards.PlayableCard
import org.spotube.spotube.core.ui.misc.MeasuredPage
import org.spotube.spotube.core.ui.misc.PageWidth
import org.spotube.spotube.core.ui.misc.currentPageWidth
import org.spotube.spotube.core.ui.theming.SpotubeTheme
import org.spotube.spotube.modules.home.DiscoverRenders
import org.spotube.spotube.modules.home.DiscoverRenders.Size
import org.spotube.spotube.modules.settings.UserSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LibraryGalleryTest {
    private data class Item(
        val seed: Int,
        override val title: String,
        val subtitle: String,
        override val isLocal: Boolean = false,
        override val kind: CollectionKind? = CollectionKind.Playlist,
    ) : LibraryEntry {
        override val id get() = "$seed"

        override fun matches(query: String) = true
    }

    private val playlists =
        listOf(
            Item(310, "Late Night Drive", "Synthwave and neon"),
            Item(311, "Morning Coffee", "Soft and slow"),
            Item(312, "Focus Flow", "No words, no distractions"),
            Item(313, "Road Trip 2026", "Windows down"),
            Item(314, "Sunday Vinyl", "Records worth flipping"),
            Item(315, "Gym", "Heavy lifting"),
            Item(316, "From my old iPod", "Songs on this device", isLocal = true),
            Item(317, "Rainy Days", "For grey mornings"),
            Item(318, "Discover Again", "Things I skipped"),
            Item(319, "Kitchen Disco", "Cooking requires a groove"),
        )
    private val albums =
        listOf(
            "Currents" to "Tame Impala",
            "Discovery" to "Daft Punk",
            "In Rainbows" to "Radiohead",
            "Blonde" to "Frank Ocean",
            "Random Access Memories" to "Daft Punk",
            "Rumours" to "Fleetwood Mac",
            "Kid A" to "Radiohead",
            "Igor" to "Tyler, The Creator",
        ).mapIndexed { i, (title, artist) -> Item(330 + i, title, artist, kind = CollectionKind.Album) }
    private val artists =
        listOf("Radiohead", "Tame Impala", "Daft Punk", "Frank Ocean", "Aurora", "Fleetwood Mac", "MGMT", "Beach House")
            .mapIndexed { i, name -> Item(350 + i, name, "Artist", kind = null) }
    private val signedIn = LibraryTabState<Item>(isLoading = false, isOnline = true)

    /** The page as LibraryScreen puts it together, without the services behind it. */
    @Composable
    private fun Page(
        tab: LibraryTab,
        state: LibraryTabState<Item>,
        isDesktop: Boolean,
        filter: String = "",
    ) = MeasuredPage {
        val isWide = isDesktop && currentPageWidth() == PageWidth.Expanded
        val viewMode = defaultLibraryViewMode(!isDesktop)
        val toolbar =
            LibraryToolbarUiState(
                currentTab = tab,
                searchMode = filter.isNotEmpty(),
                searchState = TextFieldState(filter),
                canCreatePlaylist = tab == LibraryTab.Playlists,
                canFilterSource = tab.sorts.isNotEmpty(),
                canChangeView = tab.sorts.isNotEmpty(),
                sourceFilter = state.sourceFilter,
                sorts = tab.sorts,
                sort = state.sort,
            )
        Column(Modifier.fillMaxSize()) {
            MillenniumTopAppBar(
                title = { LibraryToolbarTitle(toolbar, isWide, compactDesktop = isDesktop && !isWide) },
                actions = {
                    LibraryToolbarActions(toolbar, isWide, {}, {}, {}, {}, viewMode = viewMode, compactDesktop = isDesktop && !isWide)
                },
            )
            LibraryTabs(tab, {})
            LibraryTabView(
                tab,
                state,
                viewMode,
                LibraryTabEvents(onCreate = if (tab == LibraryTab.Playlists) ({}) else null),
                card = { item, isRow -> Card(tab, item, isRow) },
                skeleton = { isRow -> PlayableCard("Title of it", "Somebody", modifier = Modifier.fillMaxWidth(), listMode = isRow) },
                modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                likedTracks = { isRow ->
                    PlayableCard("Liked Tracks", "Your favourites", modifier = Modifier.fillMaxWidth(), listMode = isRow, onPlay = {}, onClick = {})
                },
            )
        }
    }

    @Composable
    private fun Card(
        tab: LibraryTab,
        item: Item,
        isRow: Boolean,
    ) {
        val art = DiscoverRenders.art(item.seed)
        if (tab == LibraryTab.Artists) {
            AvatarCard(item.title, item.subtitle, modifier = Modifier.fillMaxWidth(), imageModel = art, listMode = isRow)
        } else {
            PlayableCard(
                item.title,
                item.subtitle,
                modifier = Modifier.fillMaxWidth(),
                imageModel = art,
                onClick = {},
                onPlay = {},
                onAddToQueue = {},
                listMode = isRow,
            )
        }
    }

    private fun library(
        name: String,
        tab: LibraryTab,
        state: LibraryTabState<Item>,
        quick: Boolean = true,
        filter: String = "",
    ) {
        for (size in Size.entries) {
            DiscoverRenders.render("discover", "library-$name", size, quick) {
                Page(tab, state, isDesktop = size == Size.Desktop, filter)
            }
        }
    }

    @Test
    fun playlists() =
        library(
            "playlists",
            LibraryTab.Playlists,
            signedIn.copy(
                items = playlists,
                showLikedTracks = true,
                pinned = setOf(CollectionKind.Playlist to "310", CollectionKind.Playlist to "311"),
            ),
            quick = false,
        )

    @Test
    fun sortedWhileLoading() =
        library(
            "sorting",
            LibraryTab.Albums,
            signedIn.copy(
                items = albums.sortedBy { it.title },
                sort = LibrarySort.Title,
                notice = LibraryNotice.Partial(150, LibraryNotice.Partial.Progress.Loading),
            ),
        )

    @Test
    fun sortedInPart() =
        library(
            "partial",
            LibraryTab.Albums,
            signedIn.copy(
                items = albums.sortedBy { it.subtitle },
                sort = LibrarySort.Artist,
                sourceFilter = LibrarySourceFilter.Online,
                notice = LibraryNotice.Partial(1000, LibraryNotice.Partial.Progress.Paused),
            ),
        )

    @Test
    fun artists() = library("artists", LibraryTab.Artists, signedIn.copy(items = artists))

    @Test
    fun withoutPlugin() =
        library(
            "noplugin",
            LibraryTab.Playlists,
            LibraryTabState(isLoading = false, items = playlists.filter { it.isLocal }, notice = LibraryNotice.ChoosePlugin),
        )

    @Test
    fun nothingSaved() = library("empty", LibraryTab.Playlists, signedIn.copy(showLikedTracks = true))

    @Test
    fun noMatch() = library("nomatch", LibraryTab.Albums, signedIn.copy(query = "zzz"), filter = "zzz")

    @Test
    fun loading() = library("loading", LibraryTab.Albums, LibraryTabState())

    /** The sidebar has one Library entry, so a tab missing here is a page nobody can open. */
    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun everyTabIsReachableAtEveryDesktopSize() {
        // Whole windows, and what is left of them beside the sidebar and a docked panel.
        for ((width, height) in listOf(1440 to 900, 1100 to 720, 860 to 720, 500 to 720)) {
            for (current in LibraryTab.entries) {
                val selected = mutableListOf<LibraryTab>()
                ImageComposeScene(width, height) {
                    SpotubeTheme(UserSettings()) { MeasuredPage { LibraryTabs(current, selected::add) } }
                }.use { scene ->
                    repeat(4) { scene.render(it * 16_000_000L).close() }

                    fun all(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::all)
                    val tabs =
                        scene.semanticsOwners
                            .flatMap { all(it.rootSemanticsNode) }
                            .filter { it.config.getOrNull(SemanticsProperties.Selected) != null }
                    assertEquals(LibraryTab.entries.size, tabs.size, "tabs in ${width}x$height")
                    assertEquals(current.ordinal, tabs.indexOfFirst { it.config[SemanticsProperties.Selected] })
                    tabs.forEach { tab ->
                        // boundsInRoot is cut off at the window's edge, so compare it with the tab's own size.
                        val visible = tab.boundsInRoot.width
                        // The strip scrolls on the narrowest page; what shows of the last tab must still be a full target.
                        if (width > 500) {
                            assertEquals(tab.size.width.toFloat(), visible, 0.5f, "tab cut off in ${width}x$height")
                        } else {
                            assertTrue(visible >= 44, "only $visible of a tab to hit in ${width}x$height")
                        }
                        assertTrue(tab.boundsInRoot.height >= 40, "tab too small to hit")
                        tab.config[SemanticsActions.OnClick].action?.invoke()
                    }
                    assertEquals(LibraryTab.entries.toList(), selected)
                }
            }
        }
    }

    @Test
    fun smallWindowAndNarrowPage() {
        val state = signedIn.copy(items = playlists, showLikedTracks = true)
        DiscoverRenders.render("discover", "library-1100x720", 1100, 720, quick = true) { Page(LibraryTab.Playlists, state, isDesktop = true) }
        DiscoverRenders.renderBesidePanel("discover", "library") { Page(LibraryTab.Playlists, state, isDesktop = true) }
    }
}
