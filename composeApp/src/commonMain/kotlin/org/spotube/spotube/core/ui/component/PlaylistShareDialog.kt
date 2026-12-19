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

package org.spotube.spotube.core.ui.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.composeunstyled.Text
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.composables.MillenniumButton
import org.spotube.millennium.composables.MillenniumButtonStyle
import org.spotube.millennium.composables.MillenniumCircularProgress
import org.spotube.spotube.core.share.playlist.PlaylistShareUiState
import org.spotube.spotube.core.ui.theming.AppTheme
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.common_close
import spotube.composeapp.generated.resources.playlist_share_dropped
import spotube.composeapp.generated.resources.playlist_share_generating
import spotube.composeapp.generated.resources.playlist_share_privacy_note
import spotube.composeapp.generated.resources.playlist_share_share_button
import spotube.composeapp.generated.resources.playlist_share_title
import spotube.composeapp.generated.resources.playlist_share_track_count

/**
 * Explains what the generated link is and hands it to [onShare] (the platform share sheet, or the
 * clipboard on desktop). The link itself is not rendered: playlists can produce a multi-kilobyte
 * string that no dialog should lay out.
 */
@Composable
fun PlaylistShareDialog(
    state: PlaylistShareUiState,
    onDismiss: () -> Unit,
    onShare: (String) -> Unit,
    modifier: Modifier = Modifier) {
    if (state is PlaylistShareUiState.Hidden) return

    AdaptiveDialogBottomSheet(
        onDismiss = onDismiss,
        modifier = modifier,
        dialogTitle = stringResource(Res.string.playlist_share_title),
        title = { Text(stringResource(Res.string.playlist_share_title), style = AppTheme.typography.headlineSmall) },
        actions = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                MillenniumButton(onClick = onDismiss, style = MillenniumButtonStyle.Secondary) {
                    Text(stringResource(Res.string.common_close))
                }
                if (state is PlaylistShareUiState.Ready) {
                    MillenniumButton(onClick = { onShare(state.link) }) {
                        Text(stringResource(Res.string.playlist_share_share_button))
                    }
                }
            }
        }) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when (state) {
                is PlaylistShareUiState.Loading -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    MillenniumCircularProgress(size = 20.dp)
                    Text(
                        stringResource(Res.string.playlist_share_generating),
                        style = AppTheme.typography.bodyMedium)
                }

                is PlaylistShareUiState.Ready -> {
                    Text(
                        pluralStringResource(
                            Res.plurals.playlist_share_track_count,
                            state.includedTracks,
                            state.includedTracks),
                        style = AppTheme.typography.bodyMedium)
                    if (state.droppedTracks > 0) {
                        Text(
                            stringResource(
                                Res.string.playlist_share_dropped,
                                state.includedTracks,
                                state.droppedTracks),
                            style = AppTheme.typography.bodySmall,
                            color = AppTheme.colors.onSurfaceVariant)
                    }
                    Text(
                        stringResource(Res.string.playlist_share_privacy_note),
                        style = AppTheme.typography.bodySmall,
                        color = AppTheme.colors.onSurfaceVariant)
                }

                is PlaylistShareUiState.Error -> Text(
                    state.message,
                    style = AppTheme.typography.bodyMedium,
                    color = AppTheme.colors.error)

                PlaylistShareUiState.Hidden -> Unit
            }
        }
    }
}
