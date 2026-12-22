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

package org.spotube.spotube.modules.devices

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composeunstyled.Text
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.spotube.millennium.composables.MillenniumAlertDialog
import org.spotube.millennium.composables.MillenniumButton
import org.spotube.millennium.composables.MillenniumButtonStyle
import org.spotube.millennium.theme.MillenniumTheme
import org.spotube.spotube.core.audiobridge.AudioBridgePermissionDecision
import org.spotube.spotube.core.audiobridge.AudioBridgeSessionManager
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.core.ui.theming.appBevelBrush
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.audio_bridge_permission_allow
import spotube.composeapp.generated.resources.audio_bridge_permission_allow_always
import spotube.composeapp.generated.resources.audio_bridge_permission_deny
import spotube.composeapp.generated.resources.audio_bridge_permission_message
import spotube.composeapp.generated.resources.audio_bridge_permission_sas_label
import spotube.composeapp.generated.resources.audio_bridge_permission_title

/**
 * Dedicated permission dialog host for incoming LAN Audio Bridge pairing requests.
 * Kept separate from `ConnectionRequestDialogHost` so remote-control approval never
 * escalates into OS system audio capture.
 */
@Composable
fun AudioBridgePermissionDialogHost() {
    val sessionManager: AudioBridgeSessionManager = koinInject()
    val pendingRequests by sessionManager.pendingPermissionRequests.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val request = pendingRequests.firstOrNull() ?: return

    fun respond(decision: AudioBridgePermissionDecision) {
        scope.launch {
            sessionManager.resolvePermissionRequest(request.requestId, decision)
        }
    }

    MillenniumAlertDialog(
        visible = true,
        onDismissRequest = { respond(AudioBridgePermissionDecision.DENY) },
        title = { Text(stringResource(Res.string.audio_bridge_permission_title)) },
        description = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(
                        Res.string.audio_bridge_permission_message,
                        request.clientDeviceName,
                        request.clientIp,
                    ),
                    style = AppTheme.typography.bodyMedium,
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AppTheme.shapes.small)
                        .background(appBevelBrush())
                        .border(1.dp, MillenniumTheme.colors.border, AppTheme.shapes.small)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(Res.string.audio_bridge_permission_sas_label),
                        style = AppTheme.typography.labelSmall,
                        color = AppTheme.colors.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = request.sasCode.chunked(3).joinToString(" "),
                        style = AppTheme.typography.headlineMedium.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = AppTheme.colors.onSurface,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        },
    ) {
        if (request.identityPublicKey != null) {
            MillenniumButton(
                onClick = { respond(AudioBridgePermissionDecision.ALLOW_ALWAYS) },
                style = MillenniumButtonStyle.Quiet,
            ) {
                Text(stringResource(Res.string.audio_bridge_permission_allow_always))
            }
        }
        MillenniumButton(
            onClick = { respond(AudioBridgePermissionDecision.DENY) },
            style = MillenniumButtonStyle.Secondary,
        ) {
            Text(stringResource(Res.string.audio_bridge_permission_deny))
        }
        MillenniumButton(
            onClick = { respond(AudioBridgePermissionDecision.ALLOW) },
            style = MillenniumButtonStyle.Primary,
        ) {
            Text(stringResource(Res.string.audio_bridge_permission_allow))
        }
    }
}
