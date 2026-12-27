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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.composeunstyled.Text
import org.jetbrains.compose.resources.stringResource
import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseItem
import org.spotube.spotube.core.ui.component.AlbumCard
import org.spotube.spotube.core.ui.component.ArtistCard
import org.spotube.spotube.core.ui.component.PlaylistCard
import org.spotube.spotube.core.ui.component.TrackCard
import org.spotube.spotube.core.ui.component.UserCard
import org.spotube.spotube.core.ui.component.dragScrollable
import org.spotube.spotube.core.ui.misc.itemsWithUniqueKeys
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.DiscoverSlots
import org.spotube.spotube.core.ui.theming.engine.ScreensSlots
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.home_section_see_all
import spotube.composeapp.generated.resources.search_see_all

/** A section's title, the line under it, and "See all" when there is more behind it. */
@Composable
internal fun SectionTitle(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onSeeAll: (() -> Unit)? = null
) {
    val header = AppComponents.slot(ScreensSlots.SectionHeader)[AppState.Default]
    val look = AppComponents.slot(DiscoverSlots.SectionAction)[AppState.Default]
    Row(
        modifier.fillMaxWidth().padding(horizontal = header.horizontalPadding),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            Modifier.weight(1f).offset(y = header.titleOffset),
            verticalArrangement = Arrangement.spacedBy(look.textSpacing)
        ) {
            Text(
                title, style = header.titleStyle, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() })
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = header.subtitleStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (onSeeAll != null) {
            val description = stringResource(Res.string.home_section_see_all, title)
            Box(
                Modifier
                    .height(look.actionHeight)
                    .clip(look.actionShape)
                    .clickable(role = Role.Button, onClick = onSeeAll)
                    .semantics { contentDescription = description }
                    .padding(look.actionPadding),
                contentAlignment = Alignment.Center
            ) {
                Text(stringResource(Res.string.search_see_all), style = look.actionStyle, maxLines = 1)
            }
        }
    }
}

/** A titled row of cards that scrolls sideways. */
@Composable
internal fun CardRow(
    title: String,
    items: List<MetadataBrowseItem>,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onSeeAll: (() -> Unit)? = null,
    card: @Composable (MetadataBrowseItem, Modifier) -> Unit = { item, cardModifier -> BrowseItemCard(item, cardModifier) }
) {
    val rowState = rememberLazyListState()
    val header = AppComponents.slot(ScreensSlots.SectionHeader)[AppState.Default]
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(header.spacing)) {
        SectionTitle(title, subtitle = subtitle, onSeeAll = onSeeAll)
        LazyRow(
            state = rowState,
            modifier = Modifier.dragScrollable(rowState),
            contentPadding = PaddingValues(horizontal = header.horizontalPadding),
            horizontalArrangement = Arrangement.spacedBy(header.itemSpacing),
            verticalAlignment = Alignment.Top
        ) {
            itemsWithUniqueKeys(items, id = { it.key }) { card(it, Modifier) }
        }
    }
}

@Composable
internal fun BrowseItemCard(item: MetadataBrowseItem, modifier: Modifier = Modifier) {
    when (item) {
        is MetadataBrowseItem.Album -> AlbumCard(item.data, modifier)
        is MetadataBrowseItem.Artist -> ArtistCard(item.data, modifier)
        is MetadataBrowseItem.Playlist -> PlaylistCard(item.data, modifier)
        is MetadataBrowseItem.Track -> TrackCard(item.data, modifier)
        is MetadataBrowseItem.User -> UserCard(item.data, modifier)
    }
}
