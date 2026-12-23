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

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composeunstyled.Text
import compose.icons.FeatherIcons
import compose.icons.feathericons.AlertCircle
import compose.icons.feathericons.RefreshCw
import compose.icons.feathericons.WifiOff
import compose.icons.feathericons.X
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel
import org.spotube.millennium.composables.MillenniumButton
import org.spotube.millennium.composables.MillenniumButtonStyle
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.AppTheme
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.network_status_dismiss
import spotube.composeapp.generated.resources.network_status_offline
import spotube.composeapp.generated.resources.network_status_playback_interrupted
import spotube.composeapp.generated.resources.network_status_reconnecting
import spotube.composeapp.generated.resources.network_status_retry
import spotube.composeapp.generated.resources.network_status_waiting_to_resume

/**
 * Slim connectivity / playback-recovery strip drawn just above the bottom player.
 * Renders nothing (0 dp) when there is nothing to report.
 */
@Composable
fun NetworkStatusBanner(
    modifier: Modifier = Modifier,
    viewModel: NetworkStatusViewModel = koinViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val banner = state.banner
    if (banner == NetworkStatusBannerKind.Hidden) return

    val colors = AppTheme.colors
    val isError = banner == NetworkStatusBannerKind.Failed
    val icon = when (banner) {
        NetworkStatusBannerKind.Offline,
        NetworkStatusBannerKind.WaitingForNetwork -> FeatherIcons.WifiOff
        is NetworkStatusBannerKind.Retrying -> FeatherIcons.RefreshCw
        NetworkStatusBannerKind.Failed -> FeatherIcons.AlertCircle
        NetworkStatusBannerKind.Hidden -> return
    }
    val message = when (banner) {
        NetworkStatusBannerKind.Offline -> stringResource(Res.string.network_status_offline)
        NetworkStatusBannerKind.WaitingForNetwork ->
            stringResource(Res.string.network_status_waiting_to_resume)
        is NetworkStatusBannerKind.Retrying -> stringResource(
            Res.string.network_status_reconnecting,
            banner.attempt,
            banner.maxAttempts
        )
        NetworkStatusBannerKind.Failed ->
            stringResource(Res.string.network_status_playback_interrupted)
        NetworkStatusBannerKind.Hidden -> return
    }
    val accentColor = if (isError) colors.error else colors.onSurfaceVariant
    val backgroundColor = if (isError) colors.errorContainer else colors.surfaceContainerHigh
    val contentColor = if (isError) colors.onErrorContainer else colors.onSurface

    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(backgroundColor)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        AppIcon(
            imageVector = icon,
            contentDescription = null,
            tint = accentColor,
            modifier = Modifier.size(16.dp)
        )
        Text(
            text = message,
            style = AppTheme.typography.bodySmall.copy(color = contentColor),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (banner == NetworkStatusBannerKind.Failed || banner == NetworkStatusBannerKind.WaitingForNetwork) {
            MillenniumButton(
                onClick = viewModel::retry,
                style = MillenniumButtonStyle.Quiet
            ) {
                Text(
                    text = stringResource(Res.string.network_status_retry),
                    style = AppTheme.typography.labelMedium.copy(color = contentColor)
                )
            }
        }
        if (banner == NetworkStatusBannerKind.Failed || banner == NetworkStatusBannerKind.Offline) {
            MillenniumIconButton(
                onClick = viewModel::dismiss,
                modifier = Modifier.size(28.dp),
                style = MillenniumIconButtonStyle.Quiet
            ) {
                AppIcon(
                    imageVector = FeatherIcons.X,
                    contentDescription = stringResource(Res.string.network_status_dismiss),
                    tint = contentColor,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}
