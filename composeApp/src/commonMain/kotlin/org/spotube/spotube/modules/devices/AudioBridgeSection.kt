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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.composeunstyled.Text
import compose.icons.FeatherIcons
import compose.icons.feathericons.ChevronRight
import compose.icons.feathericons.Headphones
import compose.icons.feathericons.Radio
import compose.icons.feathericons.RefreshCw
import compose.icons.feathericons.Shield
import compose.icons.feathericons.Speaker
import compose.icons.feathericons.Wifi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.composables.MillenniumButton
import org.spotube.millennium.composables.MillenniumButtonStyle
import org.spotube.millennium.composables.MillenniumCard
import org.spotube.millennium.composables.MillenniumCheckbox
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.millennium.composables.MillenniumSegmentedButton
import org.spotube.millennium.composables.MillenniumSegmentedButtonDefaults
import org.spotube.millennium.composables.MillenniumSegmentedButtonRow
import org.spotube.millennium.composables.MillenniumSpokeSpinner
import org.spotube.millennium.composables.MillenniumTextField
import org.spotube.millennium.theme.MillenniumTheme
import org.spotube.spotube.core.audiobridge.AudioBridgeHostState
import org.spotube.spotube.core.audiobridge.AudioBridgeReceiverState
import org.spotube.spotube.core.audiobridge.ReceiverPlaybackStatus
import org.spotube.spotube.core.ui.component.AdaptiveDialogBottomSheet
import org.spotube.spotube.core.ui.component.AdaptiveDropdownBottomSheet
import org.spotube.spotube.core.ui.component.AdaptiveMenuItem
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.core.ui.theming.appBevelBrush
import org.spotube.spotube.core.ui.theming.appPanelBrush
import org.spotube.spotube.modules.settings.AudioBridgeBufferPreset
import org.spotube.spotube.modules.settings.TrustedAudioBridgeDevice
import org.spotube.spotube.modules.settings.components.SettingCardItem
import org.spotube.spotube.modules.settings.components.SwitchSettingCard
import org.spotube.spotube.modules.settings.sections.SettingsItemIcon
import org.spotube.spotube.modules.settings.sections.settingsSectionCard
import org.spotube.spotube.modules.settings.sections.settingsSectionHeader
import org.spotube.spotube.modules.shell.LiveDot
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxArrowDown4
import org.spotube.spotube.resources.iconsax.IconsaxCloseSquare
import org.spotube.spotube.resources.iconsax.IconsaxInformation
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.audio_bridge_host_enable_subtitle
import spotube.composeapp.generated.resources.audio_bridge_host_enable_title
import spotube.composeapp.generated.resources.audio_bridge_host_qr_copied
import spotube.composeapp.generated.resources.audio_bridge_host_qr_copy_address
import spotube.composeapp.generated.resources.audio_bridge_host_qr_hint
import spotube.composeapp.generated.resources.audio_bridge_host_qr_title
import spotube.composeapp.generated.resources.audio_bridge_host_regenerate_qr
import spotube.composeapp.generated.resources.audio_bridge_host_show_qr
import spotube.composeapp.generated.resources.audio_bridge_host_stats_line
import spotube.composeapp.generated.resources.audio_bridge_host_status_idle
import spotube.composeapp.generated.resources.audio_bridge_host_status_ready
import spotube.composeapp.generated.resources.audio_bridge_host_status_streaming
import spotube.composeapp.generated.resources.audio_bridge_host_stop_session
import spotube.composeapp.generated.resources.audio_bridge_host_udp_port
import spotube.composeapp.generated.resources.audio_bridge_linux_flatpak_error
import spotube.composeapp.generated.resources.audio_bridge_linux_virtual_sink_subtitle
import spotube.composeapp.generated.resources.audio_bridge_linux_virtual_sink_title
import spotube.composeapp.generated.resources.audio_bridge_output_device_default
import spotube.composeapp.generated.resources.audio_bridge_output_device_refresh
import spotube.composeapp.generated.resources.audio_bridge_output_device_title
import spotube.composeapp.generated.resources.audio_bridge_output_device_virtual_badge
import spotube.composeapp.generated.resources.audio_bridge_receiver_battery_tip
import spotube.composeapp.generated.resources.audio_bridge_receiver_bt_warning
import spotube.composeapp.generated.resources.audio_bridge_receiver_buffer_balanced
import spotube.composeapp.generated.resources.audio_bridge_receiver_buffer_low
import spotube.composeapp.generated.resources.audio_bridge_receiver_buffer_stable
import spotube.composeapp.generated.resources.audio_bridge_receiver_buffer_title
import spotube.composeapp.generated.resources.audio_bridge_receiver_disconnect
import spotube.composeapp.generated.resources.audio_bridge_receiver_fast_track
import spotube.composeapp.generated.resources.audio_bridge_receiver_hosts_title
import spotube.composeapp.generated.resources.audio_bridge_receiver_keep_awake_subtitle
import spotube.composeapp.generated.resources.audio_bridge_receiver_keep_awake_title
import spotube.composeapp.generated.resources.audio_bridge_receiver_manual_connect
import spotube.composeapp.generated.resources.audio_bridge_receiver_manual_host_label
import spotube.composeapp.generated.resources.audio_bridge_receiver_manual_host_placeholder
import spotube.composeapp.generated.resources.audio_bridge_receiver_manual_ip
import spotube.composeapp.generated.resources.audio_bridge_receiver_manual_port_label
import spotube.composeapp.generated.resources.audio_bridge_receiver_manual_title
import spotube.composeapp.generated.resources.audio_bridge_receiver_no_hosts
import spotube.composeapp.generated.resources.audio_bridge_receiver_normal_track
import spotube.composeapp.generated.resources.audio_bridge_receiver_remember_device
import spotube.composeapp.generated.resources.audio_bridge_receiver_scan_qr
import spotube.composeapp.generated.resources.audio_bridge_receiver_stats_line
import spotube.composeapp.generated.resources.audio_bridge_receiver_status_approval
import spotube.composeapp.generated.resources.audio_bridge_receiver_status_buffering
import spotube.composeapp.generated.resources.audio_bridge_receiver_status_connected
import spotube.composeapp.generated.resources.audio_bridge_receiver_status_connecting
import spotube.composeapp.generated.resources.audio_bridge_receiver_status_paused_focus
import spotube.composeapp.generated.resources.audio_bridge_receiver_status_paused_noisy
import spotube.composeapp.generated.resources.audio_bridge_receiver_status_reconnecting
import spotube.composeapp.generated.resources.audio_bridge_section_title
import spotube.composeapp.generated.resources.audio_bridge_trusted_devices_empty
import spotube.composeapp.generated.resources.audio_bridge_trusted_devices_title
import spotube.composeapp.generated.resources.audio_bridge_trusted_revoke
import spotube.composeapp.generated.resources.audio_bridge_windows_firewall_tip
import spotube.composeapp.generated.resources.audio_bridge_windows_vbcable_hint
import spotube.composeapp.generated.resources.jam_error_dismiss

private val AudioBridgeCardMaxWidth = 720.dp

/**
 * Capability-gated Wireless Audio (LAN Audio Bridge) section rendered inside `DevicesScreen`.
 * Hidden completely on unsupported platforms (e.g. iOS).
 */
internal fun LazyListScope.audioBridgeSection(
    state: AudioBridgeUiState,
    viewModel: AudioBridgeViewModel,
    requestLocalNetworkPermission: () -> Unit,
    onOpenQrScanner: (() -> Unit)? = null,
) {
    if (!state.isVisible) return

    settingsSectionHeader(Res.string.audio_bridge_section_title)

    if (state.canHostDesktopAudio) {
        audioBridgeHostSection(state, viewModel, requestLocalNetworkPermission)
    }

    if (state.canReceiveAudio) {
        audioBridgeReceiverSection(state, viewModel, onOpenQrScanner)
    }
}

private fun LazyListScope.audioBridgeHostSection(
    state: AudioBridgeUiState,
    viewModel: AudioBridgeViewModel,
    requestLocalNetworkPermission: () -> Unit,
) {
    state.hostError?.let { errorMsg ->
        item {
            AudioBridgeInfoBanner(
                message = errorMsg,
                isError = true,
                onDismiss = viewModel::clearHostError,
            )
        }
    }

    val streaming = state.hostState as? AudioBridgeHostState.Streaming
    if (streaming != null) {
        item {
            ActiveHostSessionCard(
                streaming = streaming,
                formattedLoss = state.hostStatsFormattedLoss,
                formattedJitter = state.hostStatsFormattedJitter,
                onShowQr = viewModel::openQrModal,
                onStop = viewModel::stopHostSession,
            )
        }
    }

    val hostCards = buildList<@Composable () -> Unit> {
        add {
            SwitchSettingCard(
                title = stringResource(Res.string.audio_bridge_host_enable_title),
                subtitle = when {
                    streaming != null -> stringResource(
                        Res.string.audio_bridge_host_status_streaming,
                        streaming.clientDeviceName,
                    )
                    state.hostingEnabled -> stringResource(Res.string.audio_bridge_host_status_ready)
                    else -> stringResource(Res.string.audio_bridge_host_enable_subtitle)
                },
                icon = {
                    SettingsItemIcon(
                        FeatherIcons.Radio,
                        stringResource(Res.string.audio_bridge_host_enable_title),
                    )
                },
                checked = state.hostingEnabled,
                onCheckedChange = { enabled ->
                    viewModel.setHostingEnabled(enabled)
                    if (enabled) requestLocalNetworkPermission()
                },
            )
        }

        if (state.hostingEnabled) {
            add {
                OutputDevicePickerCard(
                    state = state,
                    onSelectDevice = viewModel::selectOutputDevice,
                    onRefresh = viewModel::refreshOutputDevices,
                )
            }

            if (state.supportsLinuxVirtualSink) {
                add {
                    SwitchSettingCard(
                        title = stringResource(Res.string.audio_bridge_linux_virtual_sink_title),
                        subtitle = if (state.showVirtualSinkFallbackError) {
                            stringResource(Res.string.audio_bridge_linux_flatpak_error)
                        } else {
                            stringResource(Res.string.audio_bridge_linux_virtual_sink_subtitle)
                        },
                        icon = {
                            SettingsItemIcon(
                                FeatherIcons.Speaker,
                                stringResource(Res.string.audio_bridge_linux_virtual_sink_title),
                            )
                        },
                        checked = state.virtualSinkEnabled,
                        onCheckedChange = viewModel::setVirtualSinkEnabled,
                    )
                }
            }

            add {
                SettingCardItem(
                    title = stringResource(Res.string.audio_bridge_host_show_qr),
                    subtitle = if (state.detectedLanIp != null && state.serverPort != null) {
                        "${state.detectedLanIp}:${state.serverPort}"
                    } else {
                        stringResource(Res.string.audio_bridge_host_status_idle)
                    },
                    icon = {
                        SettingsItemIcon(
                            FeatherIcons.Wifi,
                            stringResource(Res.string.audio_bridge_host_show_qr),
                        )
                    },
                    trailingContent = {
                        AppIcon(
                            imageVector = FeatherIcons.ChevronRight,
                            contentDescription = null,
                            tint = AppTheme.colors.onSurfaceVariant,
                        )
                    },
                    onClick = viewModel::openQrModal,
                )
            }
        }
    }

    settingsSectionCard(items = hostCards)

    if (state.isWindows && state.hostingEnabled) {
        item {
            AudioBridgeInfoBanner(
                message = stringResource(Res.string.audio_bridge_windows_vbcable_hint),
                isError = false,
            )
        }
        item {
            AudioBridgeInfoBanner(
                message = stringResource(Res.string.audio_bridge_windows_firewall_tip),
                isError = false,
            )
        }
    }

    settingsSectionHeader(Res.string.audio_bridge_trusted_devices_title)
    if (state.trustedDevices.isEmpty()) {
        item {
            Text(
                text = stringResource(Res.string.audio_bridge_trusted_devices_empty),
                style = AppTheme.typography.bodySmall,
                color = MillenniumTheme.colors.muted,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    } else {
        settingsSectionCard(
            items = state.trustedDevices.map { device ->
                {
                    TrustedDeviceRow(
                        device = device,
                        onRevoke = { viewModel.revokeTrustedDevice(device.deviceId) },
                    )
                }
            }
        )
    }
}

private fun LazyListScope.audioBridgeReceiverSection(
    state: AudioBridgeUiState,
    viewModel: AudioBridgeViewModel,
    onOpenQrScanner: (() -> Unit)?,
) {
    state.receiverError?.let { errorMsg ->
        item {
            AudioBridgeInfoBanner(
                message = errorMsg,
                isError = true,
                onDismiss = viewModel::clearReceiverError,
            )
        }
    }

    if (state.isReceiverActive) {
        item {
            ActiveReceiverSessionCard(
                state = state,
                onDisconnect = viewModel::disconnectReceiver,
            )
        }
    }

    if (state.showBluetoothWarning) {
        item {
            AudioBridgeInfoBanner(
                message = stringResource(Res.string.audio_bridge_receiver_bt_warning),
                isError = false,
            )
        }
    }

    // Buffer preset segmented control mirroring JamScreen.kt
    item {
        Column(
            modifier = Modifier
                .fillParentMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp)
                .clip(AppTheme.shapes.medium)
                .background(appPanelBrush())
                .border(1.dp, MillenniumTheme.colors.border, AppTheme.shapes.medium)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(Res.string.audio_bridge_receiver_buffer_title),
                style = AppTheme.typography.titleSmall,
                color = AppTheme.colors.onSurface,
            )
            val presets = AudioBridgeBufferPreset.entries
            MillenniumSegmentedButtonRow(Modifier.fillMaxWidth()) {
                presets.forEachIndexed { index, preset ->
                    val label = when (preset) {
                        AudioBridgeBufferPreset.LOW_LATENCY ->
                            stringResource(Res.string.audio_bridge_receiver_buffer_low)
                        AudioBridgeBufferPreset.BALANCED ->
                            stringResource(Res.string.audio_bridge_receiver_buffer_balanced)
                        AudioBridgeBufferPreset.STABLE ->
                            stringResource(Res.string.audio_bridge_receiver_buffer_stable)
                    }
                    MillenniumSegmentedButton(
                        selected = state.bufferPreset == preset,
                        onClick = { viewModel.setBufferPreset(preset) },
                        shape = MillenniumSegmentedButtonDefaults.itemShape(index, presets.size),
                    ) {
                        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }

    val receiverActions = buildList<@Composable () -> Unit> {
        add {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (state.supportsQrScanner && onOpenQrScanner != null) {
                    MillenniumButton(
                        onClick = onOpenQrScanner,
                        style = MillenniumButtonStyle.Primary,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(Res.string.audio_bridge_receiver_scan_qr))
                    }
                }
                MillenniumButton(
                    onClick = viewModel::openManualIpModal,
                    style = if (state.supportsQrScanner && onOpenQrScanner != null) {
                        MillenniumButtonStyle.Secondary
                    } else {
                        MillenniumButtonStyle.Primary
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(Res.string.audio_bridge_receiver_manual_ip))
                }
            }
        }

        add {
            SettingCardItem(
                title = stringResource(Res.string.audio_bridge_receiver_remember_device),
                icon = {
                    SettingsItemIcon(
                        FeatherIcons.Shield,
                        stringResource(Res.string.audio_bridge_receiver_remember_device),
                    )
                },
                trailingContent = {
                    MillenniumCheckbox(
                        checked = state.rememberScannedDevice,
                        onCheckedChange = viewModel::setRememberScannedDevice,
                    )
                },
                onClick = { viewModel.setRememberScannedDevice(!state.rememberScannedDevice) },
            )
        }

        add {
            SwitchSettingCard(
                title = stringResource(Res.string.audio_bridge_receiver_keep_awake_title),
                subtitle = stringResource(Res.string.audio_bridge_receiver_keep_awake_subtitle),
                icon = {
                    SettingsItemIcon(
                        FeatherIcons.Wifi,
                        stringResource(Res.string.audio_bridge_receiver_keep_awake_title),
                    )
                },
                checked = state.uplinkKeepAwakeEnabled,
                onCheckedChange = viewModel::setUplinkKeepAwakeEnabled,
            )
        }
    }

    settingsSectionCard(items = receiverActions)

    settingsSectionHeader(Res.string.audio_bridge_receiver_hosts_title)
    if (state.discoveredHosts.isEmpty()) {
        item {
            Text(
                text = stringResource(Res.string.audio_bridge_receiver_no_hosts),
                style = AppTheme.typography.bodySmall,
                color = MillenniumTheme.colors.muted,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    } else {
        settingsSectionCard(
            items = state.discoveredHosts.map { host ->
                {
                    SettingCardItem(
                        title = host.name,
                        subtitle = "${host.host}:${host.port}",
                        icon = { SettingsItemIcon(FeatherIcons.Headphones, host.name) },
                        trailingContent = {
                            when {
                                host.isConnecting -> MillenniumSpokeSpinner(size = 20.dp)
                                host.isConnected -> LiveDot()
                                else -> AppIcon(
                                    imageVector = FeatherIcons.ChevronRight,
                                    contentDescription = null,
                                    tint = AppTheme.colors.onSurfaceVariant,
                                )
                            }
                        },
                        onClick = { viewModel.connectToDiscoveredHost(host.key) },
                    )
                }
            }
        )
    }

    item {
        AudioBridgeInfoBanner(
            message = stringResource(Res.string.audio_bridge_receiver_battery_tip),
            isError = false,
        )
    }
}

@Composable
internal fun AudioBridgeModalsHost(
    state: AudioBridgeUiState,
    viewModel: AudioBridgeViewModel,
) {
    if (state.showQrModal) {
        QrPairingModal(state = state, viewModel = viewModel)
    }
    if (state.showManualIpModal) {
        ManualIpConnectModal(state = state, viewModel = viewModel)
    }
}

@Composable
private fun LazyItemScope.ActiveHostSessionCard(
    streaming: AudioBridgeHostState.Streaming,
    formattedLoss: String,
    formattedJitter: String,
    onShowQr: () -> Unit,
    onStop: () -> Unit,
) {
    MillenniumCard(
        modifier = Modifier
            .fillParentMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp),
        maxWidth = AudioBridgeCardMaxWidth,
        contentPadding = PaddingValues(16.dp),
        contentSpacing = 12.dp,
        shadowElevation = 6.dp,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SettingsItemIcon(FeatherIcons.Radio, streaming.clientDeviceName)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    LiveDot()
                    Text(
                        text = stringResource(
                            Res.string.audio_bridge_host_status_streaming,
                            streaming.clientDeviceName,
                        ),
                        style = AppTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = "${streaming.clientIp} • ${stringResource(Res.string.audio_bridge_host_udp_port, streaming.serverUdpPort)}",
                    style = AppTheme.typography.bodySmall,
                    color = AppTheme.colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                streaming.latestStats?.let { stats ->
                    Text(
                        text = stringResource(
                            Res.string.audio_bridge_host_stats_line,
                            formattedLoss,
                            formattedJitter,
                            stats.bufferDepthMs,
                        ),
                        style = AppTheme.typography.labelSmall,
                        color = MillenniumTheme.colors.muted,
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        ) {
            MillenniumButton(
                onClick = onShowQr,
                style = MillenniumButtonStyle.Secondary,
            ) {
                Text(stringResource(Res.string.audio_bridge_host_show_qr))
            }
            MillenniumButton(
                onClick = onStop,
                style = MillenniumButtonStyle.Primary,
            ) {
                Text(stringResource(Res.string.audio_bridge_host_stop_session))
            }
        }
    }
}

@Composable
private fun LazyItemScope.ActiveReceiverSessionCard(
    state: AudioBridgeUiState,
    onDisconnect: () -> Unit,
) {
    val statusText = when (val r = state.receiverState) {
        is AudioBridgeReceiverState.Connecting ->
            stringResource(Res.string.audio_bridge_receiver_status_connecting, r.hostName)
        is AudioBridgeReceiverState.WaitingForApproval ->
            stringResource(
                Res.string.audio_bridge_receiver_status_approval,
                r.sasCode.chunked(3).joinToString(" "),
                r.hostName,
            )
        is AudioBridgeReceiverState.Connected -> when (state.receiverStats.status) {
            ReceiverPlaybackStatus.STREAMING ->
                stringResource(Res.string.audio_bridge_receiver_status_connected, r.hostName)
            ReceiverPlaybackStatus.BUFFERING ->
                stringResource(Res.string.audio_bridge_receiver_status_buffering)
            ReceiverPlaybackStatus.PAUSED_NOISY ->
                stringResource(Res.string.audio_bridge_receiver_status_paused_noisy)
            ReceiverPlaybackStatus.PAUSED_AUDIO_FOCUS ->
                stringResource(Res.string.audio_bridge_receiver_status_paused_focus)
            else -> stringResource(Res.string.audio_bridge_receiver_status_connecting, r.hostName)
        }
        is AudioBridgeReceiverState.Reconnecting ->
            stringResource(Res.string.audio_bridge_receiver_status_reconnecting, r.hostName)
        else -> return
    }

    MillenniumCard(
        modifier = Modifier
            .fillParentMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp),
        maxWidth = AudioBridgeCardMaxWidth,
        contentPadding = PaddingValues(16.dp),
        contentSpacing = 12.dp,
        shadowElevation = 6.dp,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SettingsItemIcon(FeatherIcons.Headphones, statusText)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    LiveDot()
                    Text(
                        text = statusText,
                        style = AppTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (state.receiverState is AudioBridgeReceiverState.Connected) {
                    val s = state.receiverStats
                    Text(
                        text = stringResource(
                            Res.string.audio_bridge_receiver_stats_line,
                            s.estimatedLatencyMs,
                            s.bufferDepthMs,
                            state.receiverStatsFormattedLoss,
                            state.receiverStatsFormattedJitter,
                        ),
                        style = AppTheme.typography.bodySmall,
                        color = AppTheme.colors.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(
                            if (s.isFastTrack) Res.string.audio_bridge_receiver_fast_track
                            else Res.string.audio_bridge_receiver_normal_track
                        ),
                        style = AppTheme.typography.labelSmall,
                        color = MillenniumTheme.colors.muted,
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            MillenniumButton(
                onClick = onDisconnect,
                style = MillenniumButtonStyle.Secondary,
            ) {
                Text(stringResource(Res.string.audio_bridge_receiver_disconnect))
            }
        }
    }
}

@Composable
private fun OutputDevicePickerCard(
    state: AudioBridgeUiState,
    onSelectDevice: (String?) -> Unit,
    onRefresh: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val defaultLabel = stringResource(Res.string.audio_bridge_output_device_default)
    val selectedDevice = state.outputDevices.firstOrNull { it.id == state.selectedOutputDeviceId }
    val selectedLabel = when {
        selectedDevice == null -> defaultLabel
        selectedDevice.isVirtualCable ->
            stringResource(Res.string.audio_bridge_output_device_virtual_badge, selectedDevice.name)
        else -> selectedDevice.name
    }

    val menuItems = buildList {
        add(
            AdaptiveMenuItem(
                label = defaultLabel,
                selected = state.selectedOutputDeviceId == null,
                onClick = { onSelectDevice(null) },
            )
        )
        state.outputDevices.forEachIndexed { idx, device ->
            val label = if (device.isVirtualCable) {
                stringResource(Res.string.audio_bridge_output_device_virtual_badge, device.name)
            } else {
                device.name
            }
            add(
                AdaptiveMenuItem(
                    label = label,
                    selected = device.id == state.selectedOutputDeviceId,
                    dividerBefore = idx == 0,
                    onClick = { onSelectDevice(device.id) },
                )
            )
        }
    }

    SettingCardItem(
        title = stringResource(Res.string.audio_bridge_output_device_title),
        subtitle = selectedLabel,
        icon = {
            SettingsItemIcon(
                FeatherIcons.Speaker,
                stringResource(Res.string.audio_bridge_output_device_title),
            )
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MillenniumIconButton(
                    onClick = onRefresh,
                    style = MillenniumIconButtonStyle.Quiet,
                ) {
                    AppIcon(
                        imageVector = FeatherIcons.RefreshCw,
                        contentDescription = stringResource(Res.string.audio_bridge_output_device_refresh),
                        modifier = Modifier.size(18.dp),
                    )
                }
                AdaptiveDropdownBottomSheet(
                    expanded = expanded,
                    onExpandedChange = { expanded = it },
                    items = menuItems,
                    header = {
                        Text(
                            text = stringResource(Res.string.audio_bridge_output_device_title),
                            style = AppTheme.typography.titleSmall,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    },
                    trigger = { onClick ->
                        MillenniumIconButton(
                            onClick = onClick,
                            style = MillenniumIconButtonStyle.Quiet,
                        ) {
                            AppIcon(
                                imageVector = Iconsax.IconsaxArrowDown4,
                                contentDescription = stringResource(Res.string.audio_bridge_output_device_title),
                            )
                        }
                    },
                )
            }
        },
        onClick = { expanded = true },
    )
}

@Composable
private fun TrustedDeviceRow(
    device: TrustedAudioBridgeDevice,
    onRevoke: () -> Unit,
) {
    SettingCardItem(
        title = device.deviceName,
        subtitle = device.deviceId.take(12),
        icon = { SettingsItemIcon(FeatherIcons.Shield, device.deviceName) },
        trailingContent = {
            MillenniumButton(
                onClick = onRevoke,
                style = MillenniumButtonStyle.Secondary,
            ) {
                Text(stringResource(Res.string.audio_bridge_trusted_revoke))
            }
        },
    )
}

@Composable
private fun QrPairingModal(
    state: AudioBridgeUiState,
    viewModel: AudioBridgeViewModel,
) {
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var copied by remember { mutableStateOf(false) }

    AdaptiveDialogBottomSheet(
        onDismiss = viewModel::dismissQrModal,
        dialogTitle = stringResource(Res.string.audio_bridge_host_qr_title),
        title = { Text(stringResource(Res.string.audio_bridge_host_qr_title)) },
        actions = {
            MillenniumButton(
                onClick = viewModel::regenerateQr,
                style = MillenniumButtonStyle.Secondary,
            ) {
                Text(stringResource(Res.string.audio_bridge_host_regenerate_qr))
            }
            if (state.qrPayload != null) {
                MillenniumButton(
                    onClick = {
                        val addr = "${state.qrPayload.uri.authorityHost}:${state.qrPayload.uri.port}"
                        clipboard.setText(AnnotatedString(addr))
                        copied = true
                        scope.launch {
                            delay(2_000L)
                            copied = false
                        }
                    },
                    style = MillenniumButtonStyle.Primary,
                ) {
                    Text(
                        stringResource(
                            if (copied) Res.string.audio_bridge_host_qr_copied
                            else Res.string.audio_bridge_host_qr_copy_address
                        )
                    )
                }
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            state.qrError?.let { errorMsg ->
                AudioBridgeInfoBanner(message = errorMsg, isError = true)
            }
            state.qrPayload?.let { payload ->
                QrCodeMatrixCanvas(data = payload.uriString, size = 216.dp)
                Text(
                    text = "${payload.uri.authorityHost}:${payload.uri.port}",
                    style = AppTheme.typography.titleMedium.copy(fontFamily = FontFamily.Monospace),
                    color = AppTheme.colors.onSurface,
                )
            }
            Text(
                text = stringResource(Res.string.audio_bridge_host_qr_hint),
                style = AppTheme.typography.bodySmall,
                color = AppTheme.colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ManualIpConnectModal(
    state: AudioBridgeUiState,
    viewModel: AudioBridgeViewModel,
) {
    val hostField = rememberTextFieldState(initialText = state.manualIpInput)
    val portField = rememberTextFieldState(initialText = state.manualPortInput)

    LaunchedEffect(hostField) {
        snapshotFlow { hostField.text.toString() }.collect { viewModel.updateManualIpInput(it) }
    }
    LaunchedEffect(portField) {
        snapshotFlow { portField.text.toString() }.collect { viewModel.updateManualPortInput(it) }
    }

    AdaptiveDialogBottomSheet(
        onDismiss = viewModel::dismissManualIpModal,
        dialogTitle = stringResource(Res.string.audio_bridge_receiver_manual_title),
        title = { Text(stringResource(Res.string.audio_bridge_receiver_manual_title)) },
        actions = {
            MillenniumButton(
                onClick = viewModel::dismissManualIpModal,
                style = MillenniumButtonStyle.Secondary,
            ) {
                Text(stringResource(Res.string.jam_error_dismiss))
            }
            MillenniumButton(
                onClick = viewModel::submitManualConnect,
                style = MillenniumButtonStyle.Primary,
            ) {
                Text(stringResource(Res.string.audio_bridge_receiver_manual_connect))
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            state.manualIpError?.let { errorMsg ->
                AudioBridgeInfoBanner(message = errorMsg, isError = true)
            }
            Text(
                text = stringResource(Res.string.audio_bridge_receiver_manual_host_label),
                style = AppTheme.typography.labelMedium,
            )
            MillenniumTextField(
                state = hostField,
                placeholder = stringResource(Res.string.audio_bridge_receiver_manual_host_placeholder),
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = stringResource(Res.string.audio_bridge_receiver_manual_port_label),
                style = AppTheme.typography.labelMedium,
            )
            MillenniumTextField(
                state = portField,
                placeholder = "8080",
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun AudioBridgeInfoBanner(
    message: String,
    isError: Boolean,
    onDismiss: (() -> Unit)? = null,
) {
    val bgBrush = if (isError) null else appBevelBrush()
    val containerColor = if (isError) AppTheme.colors.errorContainer else AppTheme.colors.surface
    val contentColor = if (isError) AppTheme.colors.onErrorContainer else AppTheme.colors.onSurfaceVariant

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .clip(AppTheme.shapes.medium)
            .then(
                if (bgBrush != null) {
                    Modifier
                        .background(bgBrush)
                        .border(1.dp, MillenniumTheme.colors.border, AppTheme.shapes.medium)
                } else {
                    Modifier.background(containerColor)
                }
            )
            .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = if (onDismiss != null) 4.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AppIcon(
            imageVector = Iconsax.IconsaxInformation,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = message,
            style = AppTheme.typography.bodySmall,
            color = contentColor,
            modifier = Modifier.weight(1f),
        )
        if (onDismiss != null) {
            MillenniumIconButton(
                onClick = onDismiss,
                style = MillenniumIconButtonStyle.Quiet,
            ) {
                AppIcon(
                    imageVector = Iconsax.IconsaxCloseSquare,
                    contentDescription = stringResource(Res.string.jam_error_dismiss),
                    tint = contentColor,
                )
            }
        }
    }
}
