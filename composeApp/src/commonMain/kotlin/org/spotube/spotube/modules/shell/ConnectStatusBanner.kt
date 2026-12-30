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

import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppSlots
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.ScreensSlots
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composeunstyled.Text
import compose.icons.FeatherIcons
import compose.icons.feathericons.ChevronRight
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.millennium.theme.MillenniumTheme
import org.spotube.spotube.core.ui.theming.AppTheme
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.connect_jam_hosting
import spotube.composeapp.generated.resources.connect_jam_joined
import spotube.composeapp.generated.resources.devices_remote_playing_on
import spotube.composeapp.generated.resources.devices_status_connected

/**
 * Slim "something is live" strip under the Home header: one row while remote-controlling a device,
 * one while in a Group Jam. Renders nothing when neither is active.
 */
@Composable
fun ConnectStatusBanner(
    onOpenRemote: () -> Unit,
    onOpenJam: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ConnectStatusViewModel = koinViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val remote = state.remote
    val jam = state.jam
    if (remote == null && jam == null) return

    val root = AppComponents.slot(ScreensSlots.ConnectBannerRoot)[AppState.Default]
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(root.padding),
        verticalArrangement = Arrangement.spacedBy(root.spacing)
    ) {
        if (remote != null) StatusRow(remoteStatusLabel(remote), onOpenRemote)
        if (jam != null) StatusRow(jamStatusLabel(jam), onOpenJam)
    }
}

@Composable
private fun StatusRow(label: String, onClick: () -> Unit) {
    val row = AppComponents.slot(ScreensSlots.ConnectBannerRow)[AppState.Default]
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(row.shape)
            .background(row.background)
            .border(1.dp, MillenniumTheme.colors.accent.copy(alpha = 0.22f), row.shape)
            .clickable(onClick = onClick)
            .padding(row.padding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(row.spacing)
    ) {
        LiveDot()
        Text(
            text = label,
            style = row.textStyle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        AppIcon(
            imageVector = FeatherIcons.ChevronRight,
            contentDescription = null,
            tint = row.chevronTint,
            modifier = Modifier.size(row.chevronSize)
        )
    }
}

@Composable
internal fun remoteStatusLabel(status: RemoteConnectStatus): String =
    status.deviceName?.let { stringResource(Res.string.devices_remote_playing_on, it) }
        ?: stringResource(Res.string.devices_status_connected)

@Composable
internal fun jamStatusLabel(status: JamConnectStatus): String = pluralStringResource(
    if (status.isHost) Res.plurals.connect_jam_hosting else Res.plurals.connect_jam_joined,
    status.listenerCount,
    status.listenerCount)

/** Small "something is live" marker with a calm pulsing halo, ringed so it reads on any background. */
@Composable
internal fun LiveDot(modifier: Modifier = Modifier) {
    val dot = AppComponents.slot(ScreensSlots.LiveDot)[AppState.Default]
    val pulse = rememberInfiniteTransition(label = "live-dot")
    val haloScale by pulse.animateFloat(
        initialValue = 1f,
        targetValue = 1.9f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "live-dot-scale"
    )
    val haloAlpha by pulse.animateFloat(
        initialValue = 0.45f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "live-dot-alpha"
    )
    Box(modifier = modifier.size(dot.size), contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .size(dot.size)
                .graphicsLayer {
                    scaleX = haloScale
                    scaleY = haloScale
                    alpha = haloAlpha
                }
                .background(dot.color, CircleShape)
        )
        Box(
            modifier = Modifier
                .size(dot.size)
                .background(dot.color, CircleShape)
                .border(dot.ringWidth, dot.ringColor, CircleShape)
        )
    }
}
