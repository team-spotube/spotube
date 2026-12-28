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

package org.spotube.spotube.modules.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.DpSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.audioplayer.crossfade.NowPlayingDisplay
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.NowPlayingSlots
import org.spotube.spotube.modules.saved_tracks.SavedTracksRepository
import org.spotube.spotube.modules.saved_tracks.rememberIsSavedTracks
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxHeart
import org.spotube.spotube.resources.iconsax.IconsaxHeart2
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.player_like_content_description
import spotube.composeapp.generated.resources.player_unlike_content_description

/** Likes the shown track. Draws nothing for on-device tracks, which can't be liked. */
@Composable
fun PlayerHeartButton(
    repository: SavedTracksRepository = koinInject(),
    nowPlaying: NowPlayingDisplay = koinInject(),
) {
    // The track the player shows, which a crossfade's first half keeps on the outgoing one.
    val currentQueueEntry by nowPlaying.entry.collectAsStateWithLifecycle()
    val trackId = (currentQueueEntry as? QueueEntry.StreamingTrack)?.track?.id ?: return
    // Asks for the state; the answer arrives in savedTracksIdsFlow, which later likes and unlikes also change.
    rememberIsSavedTracks(trackIds = listOf(trackId))
    val savedTrackIds by repository.savedTracksIdsFlow.collectAsStateWithLifecycle()
    val pendingSavedTrackIds by repository.pendingSavedTrackIds.collectAsStateWithLifecycle()
    val isLiked = trackId in savedTrackIds

    PlayerHeartButtonContent(
        isLiked = isLiked,
        isSaving = trackId in pendingSavedTrackIds,
        onToggle = { repository.toggleSavedTrack(trackId, isLiked) },
    )
}

@Composable
internal fun PlayerHeartButtonContent(
    isLiked: Boolean,
    isSaving: Boolean,
    onToggle: () -> Unit,
) {
    val look = AppComponents.slot(NowPlayingSlots.Heart)[if (isLiked) AppState.Selected else AppState.Default]
    val haptics = LocalHapticFeedback.current
    MillenniumIconButton(
        onClick = {
            haptics.performHapticFeedback(if (isLiked) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn)
            onToggle()
        },
        loading = isSaving,
        style = MillenniumIconButtonStyle.Quiet,
        size = DpSize(look.size, look.size),
    ) {
        AppIcon(
            imageVector = if (isLiked) Iconsax.IconsaxHeart2 else Iconsax.IconsaxHeart,
            contentDescription =
                stringResource(if (isLiked) Res.string.player_unlike_content_description else Res.string.player_like_content_description),
            size = look.iconSize,
            tint = look.tint,
        )
    }
}
