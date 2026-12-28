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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import com.composeunstyled.Text
import org.jetbrains.compose.resources.stringResource
import org.spotube.spotube.core.history.RecentCollection
import org.spotube.spotube.core.playback.CollectionPlaybackState
import org.spotube.spotube.core.ui.component.LikedTracksCard
import org.spotube.spotube.core.ui.component.cards.PlayableCard
import org.spotube.spotube.core.ui.component.dragScrollable
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.ScreensSlots
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.home_recent_title
import spotube.composeapp.generated.resources.media_playlist
import spotube.composeapp.generated.resources.search_kind_album

/** What was played lately, as one more row of the same cards as every other section. */
@Composable
internal fun RecentRow(
    items: List<RecentCollection>,
    onOpen: (RecentCollection) -> Unit,
    onTogglePlay: (RecentCollection) -> Unit,
    modifier: Modifier = Modifier,
    /** Null follows the other sections. */
    horizontalPadding: Dp? = null,
) {
    val rowState = rememberLazyListState()
    val header = AppComponents.slot(ScreensSlots.SectionHeader)[AppState.Default]
    val padding = horizontalPadding ?: header.horizontalPadding
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(header.spacing)) {
        Text(
            stringResource(Res.string.home_recent_title),
            style = header.titleStyle,
            modifier = Modifier.padding(horizontal = padding).offset(y = header.titleOffset),
        )
        LazyRow(
            state = rowState,
            modifier = Modifier.dragScrollable(rowState),
            contentPadding = PaddingValues(horizontal = padding),
            horizontalArrangement = Arrangement.spacedBy(header.itemSpacing),
            verticalAlignment = Alignment.Top,
        ) {
            items(items, key = { it.key }) { item ->
                if (item.isSavedTracks) {
                    LikedTracksCard()
                } else {
                    RecentCard(item, { onOpen(item) }, { onTogglePlay(item) })
                }
            }
        }
    }
}

@Composable
private fun RecentCard(
    item: RecentCollection,
    onOpen: () -> Unit,
    onTogglePlay: () -> Unit,
) {
    val kind = if (item.isAlbum) Res.string.search_kind_album else Res.string.media_playlist
    PlayableCard(
        title = item.title,
        subtitle = item.played.subtitle ?: stringResource(kind),
        imageModel = item.artwork,
        isPlaying = item.playback == CollectionPlaybackState.Playing,
        playLoading = item.playback == CollectionPlaybackState.Loading,
        onClick = onOpen,
        onPlay = onTogglePlay,
    )
}
