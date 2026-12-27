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

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.spotube.core.playback.CollectionPlaybackState
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxPause
import org.spotube.spotube.resources.iconsax.IconsaxPlay
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.home_pause_item
import spotube.composeapp.generated.resources.home_play_item

/** The one blue button of a tile or card: plays, pauses or resumes what it belongs to. */
@Composable
internal fun PlayToggle(
    playback: CollectionPlaybackState,
    title: String,
    onClick: () -> Unit,
    size: Dp,
    iconSize: Dp,
    modifier: Modifier = Modifier,
) {
    val isPlaying = playback == CollectionPlaybackState.Playing
    MillenniumIconButton(
        onClick = onClick,
        loading = playback == CollectionPlaybackState.Loading,
        size = DpSize(size, size),
        modifier = modifier,
    ) {
        AppIcon(
            imageVector = if (isPlaying) Iconsax.IconsaxPause else Iconsax.IconsaxPlay,
            contentDescription = stringResource(if (isPlaying) Res.string.home_pause_item else Res.string.home_play_item, title),
            modifier = Modifier.size(iconSize),
        )
    }
}
