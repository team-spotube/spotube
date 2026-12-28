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

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseItem
import org.spotube.spotube.core.ui.theming.SpotubeTheme
import org.spotube.spotube.modules.home.DiscoverRenders.playlist
import org.spotube.spotube.modules.settings.UserSettings
import kotlin.test.Test
import kotlin.test.assertTrue

class BrowseGridPagingTest {
    @Test
    fun asManyItemsAsSkeletonsStillAskForMore() {
        fun items(count: Int) = List(count) { MetadataBrowseItem.Playlist(playlist(it, "Playlist $it")) }
        var page by mutableStateOf(Paged<MetadataBrowseItem>())
        // Asked for the next page by a visible end of the list, as Pager.onItemsVisible decides.
        var asked = false
        ImageComposeScene(1400, 3000) {
            SpotubeTheme(UserSettings()) {
                BrowseGrid(page, {}, { last, total -> if (last != null && last >= total - Pager.PRELOAD_ITEMS) asked = true }) { _, modifier ->
                    Box(modifier.size(100.dp))
                }
            }
        }.use { scene ->
            var time = 0L

            fun frames() = repeat(5) { scene.render(time++ * 16_000_000L).close() }

            fun show(next: Paged<MetadataBrowseItem>) {
                asked = false
                page = next
                frames()
            }
            frames()
            show(Paged(items(12), isLoading = false, hasMore = true))
            assertTrue(asked, "after the first page")
            show(Paged(items(12), isLoading = false, hasMore = true, isLoadingMore = true))
            show(Paged(items(18), isLoading = false, hasMore = true))
            assertTrue(asked, "after the second page")
        }
    }
}
