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

package org.spotube.spotube.modules.settings.sections

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composeunstyled.Text
import compose.icons.FeatherIcons
import compose.icons.feathericons.Activity
import compose.icons.feathericons.Cast
import compose.icons.feathericons.ChevronRight
import compose.icons.feathericons.Clock
import compose.icons.feathericons.Radio
import compose.icons.feathericons.Repeat
import compose.icons.feathericons.Server
import compose.icons.feathericons.Sliders
import compose.icons.feathericons.Trash2
import compose.icons.feathericons.Zap
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.composables.MillenniumAlertDialog
import org.spotube.millennium.composables.MillenniumButton
import org.spotube.millennium.composables.MillenniumButtonStyle
import org.spotube.spotube.core.audioplayer.analysis.LoudnessNormalization
import org.spotube.spotube.core.audioplayer.crossfade.CROSSFADE_MAX_SECONDS
import org.spotube.spotube.core.audioplayer.crossfade.CROSSFADE_SECONDS_OPTIONS
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.modules.equalizer.EqualizerSheet
import org.spotube.spotube.modules.equalizer.equalizerSelectionLabel
import org.spotube.spotube.modules.settings.SettingsViewModel
import org.spotube.spotube.modules.settings.UserSettings
import org.spotube.spotube.modules.settings.components.SelectionSettingCard
import org.spotube.spotube.modules.settings.components.SettingCardItem
import org.spotube.spotube.modules.settings.components.StepSliderSettingCard
import org.spotube.spotube.modules.settings.components.SwitchSettingCard
import org.spotube.spotube.modules.settings.components.TextInputSettingCard
import org.spotube.spotube.resources.iconsax.CustomServer
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxForbidden
import org.spotube.spotube.resources.iconsax.IconsaxMusicPlay
import org.spotube.spotube.resources.iconsax.IconsaxRepeatArrow
import org.spotube.spotube.resources.iconsax.IconsaxSound
import org.spotube.spotube.resources.iconsax.IconsaxVerticalSetting
import spotube.composeapp.generated.resources.*
import spotube.composeapp.generated.resources.settings_crossfade_off
import spotube.composeapp.generated.resources.settings_crossfade_seconds
import spotube.composeapp.generated.resources.settings_crossfade_subtitle
import spotube.composeapp.generated.resources.settings_crossfade_title

internal fun LazyListScope.playbackSection(
    settings: UserSettings,
    settingsViewModel: SettingsViewModel,
    navigatorCommands: NavigationCommands,
    requestLocalNetworkPermission: () -> Unit,
    includeBlacklist: Boolean = true,
    includeHeader: Boolean = true,
) {
    val streamingFormats = availableAudioFormats(settings.streamingMusicFormat, streamingFormatPresets)
    val streamingQualities =
        availableAudioQualities(
            format = settings.streamingMusicFormat,
            current = settings.streamingMusicQuality,
        )

    val cards: List<@Composable () -> Unit> =
        buildList {
            add {
                SelectionSettingCard(
                    title = stringResource(Res.string.settings_streaming_format_title),
                    subtitle =
                        stringResource(
                            Res.string.settings_streaming_format_subtitle_current,
                            settings.streamingMusicFormat.displayLabel(),
                        ),
                    icon = {
                        SettingsItemIcon(Iconsax.IconsaxMusicPlay, stringResource(Res.string.settings_streaming_format_title))
                    },
                    selectedOption = settings.streamingMusicFormat,
                    options = streamingFormats,
                    optionLabel = { it.displayLabel() },
                    onOptionSelected = { format ->
                        settingsViewModel.updateSettings {
                            copy(
                                streamingMusicFormat = format,
                                streamingMusicQuality = format.resolveQuality(streamingMusicQuality),
                            )
                        }
                    },
                )
            }
            add {
                SelectionSettingCard(
                    title = stringResource(Res.string.settings_streaming_quality_title),
                    subtitle =
                        stringResource(
                            Res.string.settings_subtitle_current,
                            settings.streamingMusicQuality.displayLabel(),
                        ),
                    icon = {
                        SettingsItemIcon(Iconsax.IconsaxVerticalSetting, stringResource(Res.string.settings_streaming_quality_title))
                    },
                    selectedOption = settings.streamingMusicQuality,
                    options = streamingQualities,
                    optionLabel = { it.displayLabel() },
                    onOptionSelected = { quality ->
                        settingsViewModel.updateSettings {
                            copy(streamingMusicQuality = quality)
                        }
                    },
                )
            }
            add {
                val isEqualizerOpen by settingsViewModel.isEqualizerOpen.collectAsStateWithLifecycle()
                val equalizerTitle = stringResource(Res.string.player_equalizer)
                SettingCardItem(
                    title = equalizerTitle,
                    subtitle =
                        if (settings.equalizer.enabled) {
                            stringResource(
                                Res.string.settings_equalizer_subtitle_on,
                                equalizerSelectionLabel(settings.equalizer),
                            )
                        } else {
                            stringResource(Res.string.settings_equalizer_subtitle_off)
                        },
                    icon = { SettingsItemIcon(FeatherIcons.Sliders, equalizerTitle) },
                    trailingContent = {
                        AppIcon(
                            imageVector = FeatherIcons.ChevronRight,
                            contentDescription = null,
                            tint = AppTheme.colors.onSurfaceVariant,
                        )
                    },
                    onClick = settingsViewModel::showEqualizer,
                )
                if (isEqualizerOpen) {
                    EqualizerSheet(onDismiss = settingsViewModel::dismissEqualizer)
                }
            }
            add {
                val crossfadeTitle = stringResource(Res.string.settings_crossfade_title)
                val crossfadeSeconds = settings.crossfadeSeconds.coerceIn(0, CROSSFADE_MAX_SECONDS)
                StepSliderSettingCard(
                    title = crossfadeTitle,
                    subtitle = stringResource(Res.string.settings_crossfade_subtitle),
                    icon = { SettingsItemIcon(Iconsax.IconsaxSound, crossfadeTitle) },
                    selectedOption = crossfadeSeconds,
                    options = CROSSFADE_SECONDS_OPTIONS,
                    optionLabel = { seconds ->
                        if (seconds == 0) {
                            stringResource(Res.string.settings_crossfade_off)
                        } else {
                            stringResource(Res.string.settings_crossfade_seconds, seconds)
                        }
                    },
                    onOptionSelected = { seconds ->
                        settingsViewModel.updateSettings { copy(crossfadeSeconds = seconds) }
                    },
                )
            }
            add {
                val title = stringResource(Res.string.settings_smart_transitions_title)
                SwitchSettingCard(
                    title = title,
                    subtitle = stringResource(Res.string.settings_smart_transitions_subtitle),
                    icon = { SettingsItemIcon(FeatherIcons.Zap, title) },
                    checked = settings.smartTransitions,
                    onCheckedChange = { enabled ->
                        settingsViewModel.updateSettings { copy(smartTransitions = enabled) }
                    },
                )
            }
            add {
                val title = stringResource(Res.string.settings_loudness_normalization_title)
                SelectionSettingCard(
                    title = title,
                    subtitle =
                        stringResource(
                            Res.string.settings_loudness_normalization_subtitle,
                            settings.loudnessNormalization.label(),
                        ),
                    icon = { SettingsItemIcon(FeatherIcons.Activity, title) },
                    selectedOption = settings.loudnessNormalization,
                    options = LoudnessNormalization.entries,
                    optionLabel = { it.label() },
                    onOptionSelected = { mode ->
                        settingsViewModel.updateSettings { copy(loudnessNormalization = mode) }
                    },
                )
            }
            add {
                SwitchSettingCard(
                    title = stringResource(Res.string.settings_enable_endless_playback_title),
                    subtitle = stringResource(Res.string.settings_enable_endless_playback_subtitle),
                    icon = {
                        SettingsItemIcon(
                            Iconsax.IconsaxRepeatArrow,
                            stringResource(Res.string.settings_enable_endless_playback_title),
                        )
                    },
                    checked = settings.enableEndlessPlayback,
                    onCheckedChange = { enabled ->
                        settingsViewModel.updateSettings {
                            copy(enableEndlessPlayback = enabled)
                        }
                    },
                )
            }
            add {
                val title = stringResource(Res.string.settings_listening_history_title)
                SwitchSettingCard(
                    title = title,
                    subtitle = stringResource(Res.string.settings_listening_history_subtitle),
                    icon = { SettingsItemIcon(FeatherIcons.Clock, title) },
                    checked = settings.listeningHistoryEnabled,
                    onCheckedChange = { enabled ->
                        settingsViewModel.updateSettings { copy(listeningHistoryEnabled = enabled) }
                    },
                )
            }
            add { ClearHistoryCard(settingsViewModel) }
            addAll(remoteControlSettingCards(settings, settingsViewModel, requestLocalNetworkPermission))
            add {
                val wholeNumberError = stringResource(Res.string.settings_error_whole_number)
                val portRangeError = stringResource(Res.string.settings_error_port_range)

                TextInputSettingCard(
                    title = stringResource(Res.string.settings_playback_port_title),
                    subtitle =
                        stringResource(
                            Res.string.settings_playback_port_subtitle_current,
                            settings.playbackProxyServerPort,
                        ),
                    icon = {
                        SettingsItemIcon(Iconsax.CustomServer, stringResource(Res.string.settings_playback_port_title))
                    },
                    value = settings.playbackProxyServerPort.toString(),
                    dialogDescription = stringResource(Res.string.settings_playback_port_description),
                    placeholder = stringResource(Res.string.settings_playback_port_placeholder),
                    normalize = { it.trim() },
                    validate = { value ->
                        val port = value.toIntOrNull()
                        when {
                            port == null -> wholeNumberError
                            port !in 1..65535 -> portRangeError
                            else -> null
                        }
                    },
                    onValueSaved = { value ->
                        settingsViewModel.updateSettings {
                            copy(playbackProxyServerPort = value.toInt())
                        }
                    },
                )
            }
            if (includeBlacklist) {
                add {
                    SettingCardItem(
                        title = stringResource(Res.string.settings_blacklist_title),
                        subtitle = stringResource(Res.string.settings_blacklist_subtitle),
                        icon = {
                            SettingsItemIcon(
                                Iconsax.IconsaxForbidden,
                                stringResource(Res.string.settings_blacklist_title),
                            )
                        },
                        trailingContent = {
                            AppIcon(
                                imageVector = FeatherIcons.ChevronRight,
                                contentDescription = stringResource(Res.string.settings_blacklist_title),
                                tint = AppTheme.colors.onSurfaceVariant,
                            )
                        },
                        onClick = {
                            navigatorCommands.navigateTo(Routes.Blacklist)
                        },
                    )
                }
            }
        }

    if (includeHeader) {
        settingsSectionHeader(Res.string.settings_section_playback)
    }
    settingsSectionCard(items = cards)
}

@Composable
private fun ClearHistoryCard(settingsViewModel: SettingsViewModel) {
    val title = stringResource(Res.string.settings_clear_history_title)
    val isConfirming by settingsViewModel.isConfirmingHistoryClear.collectAsStateWithLifecycle()
    SettingCardItem(
        title = title,
        subtitle = stringResource(Res.string.settings_clear_history_subtitle),
        icon = { SettingsItemIcon(FeatherIcons.Trash2, title) },
        onClick = settingsViewModel::askToClearHistory,
    )
    if (isConfirming) {
        MillenniumAlertDialog(
            visible = true,
            onDismissRequest = settingsViewModel::cancelHistoryClear,
            title = { Text(stringResource(Res.string.settings_clear_history_confirm_title)) },
            description = { Text(stringResource(Res.string.settings_clear_history_confirm_message)) },
        ) {
            MillenniumButton(onClick = settingsViewModel::cancelHistoryClear, style = MillenniumButtonStyle.Secondary) {
                Text(stringResource(Res.string.common_cancel))
            }
            MillenniumButton(onClick = settingsViewModel::clearHistory, style = MillenniumButtonStyle.Danger) {
                Text(stringResource(Res.string.settings_clear_history_confirm))
            }
        }
    }
}

@Composable
private fun LoudnessNormalization.label(): String =
    stringResource(
        when (this) {
            LoudnessNormalization.OFF -> Res.string.settings_loudness_normalization_off
            LoudnessNormalization.QUIET -> Res.string.settings_loudness_normalization_quiet
            LoudnessNormalization.NORMAL -> Res.string.settings_loudness_normalization_normal
            LoudnessNormalization.LOUD -> Res.string.settings_loudness_normalization_loud
        },
    )
