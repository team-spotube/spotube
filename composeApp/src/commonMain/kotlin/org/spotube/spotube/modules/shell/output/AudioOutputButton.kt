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

package org.spotube.spotube.modules.shell.output

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composeunstyled.AnchorAlignment
import com.composeunstyled.AnchorSide
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel
import org.spotube.millennium.composables.MillenniumDropdownMenuLabel
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.spotube.core.audioplayer.output.AudioOutputKind
import org.spotube.spotube.core.ui.component.AdaptiveDropdownBottomSheet
import org.spotube.spotube.core.ui.component.AdaptiveMenuItem
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxAirdrop
import org.spotube.spotube.resources.iconsax.IconsaxBluetooth
import org.spotube.spotube.resources.iconsax.IconsaxExternalDrive
import org.spotube.spotube.resources.iconsax.IconsaxHeadphone
import org.spotube.spotube.resources.iconsax.IconsaxMonitor
import org.spotube.spotube.resources.iconsax.IconsaxSound
import org.spotube.spotube.resources.iconsax.IconsaxSpeaker
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.audio_output_kind_airplay
import spotube.composeapp.generated.resources.audio_output_kind_bluetooth
import spotube.composeapp.generated.resources.audio_output_kind_hdmi
import spotube.composeapp.generated.resources.audio_output_kind_other
import spotube.composeapp.generated.resources.audio_output_kind_speaker
import spotube.composeapp.generated.resources.audio_output_kind_usb
import spotube.composeapp.generated.resources.audio_output_kind_wired
import spotube.composeapp.generated.resources.audio_output_system_default
import spotube.composeapp.generated.resources.player_audio_output_content_description

/**
 * The player's output button: a list of outputs (desktop, Android), or Apple's route picker on iOS.
 * Shows nothing when there is only one place to play.
 */
@Composable
fun AudioOutputButton(
    modifier: Modifier = Modifier,
    style: MillenniumIconButtonStyle = MillenniumIconButtonStyle.Quiet,
    side: AnchorSide = AnchorSide.Bottom,
    alignment: AnchorAlignment = AnchorAlignment.Start,
    viewModel: AudioOutputViewModel = koinViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    if (!state.available) return
    val description = stringResource(Res.string.player_audio_output_content_description)
    if (state.usesSystemPicker) {
        SystemAudioRoutePicker(contentDescription = description, modifier = modifier)
        return
    }
    val systemDefault = stringResource(Res.string.audio_output_system_default)
    val kindLabels = AudioOutputKind.entries.associateWith { stringResource(it.label) }
    val hasSystemDefaultFirst = state.items.firstOrNull()?.isSystemDefault == true
    AdaptiveDropdownBottomSheet(
        expanded = state.isMenuOpen,
        onExpandedChange = viewModel::setMenuOpen,
        modifier = modifier,
        menuMinWidth = AUDIO_OUTPUT_MENU_WIDTH,
        side = side,
        alignment = alignment,
        header = { MillenniumDropdownMenuLabel(description) },
        items =
            state.items.mapIndexed { index, item ->
                AdaptiveMenuItem(
                    icon = if (item.isSystemDefault) Iconsax.IconsaxSound else item.kind.icon,
                    label =
                        when {
                            item.isSystemDefault -> systemDefault
                            item.name.isBlank() -> kindLabels.getValue(item.kind)
                            else -> item.name
                        },
                    subtitle =
                        when {
                            item.isSystemDefault -> state.currentName?.takeIf { item.selected && it.isNotBlank() }
                            item.name.isBlank() -> null
                            else -> kindLabels.getValue(item.kind)
                        },
                    selected = item.selected,
                    dividerBefore = hasSystemDefaultFirst && index == 1,
                    onClick = { viewModel.select(item.id) },
                )
            },
        trigger = { open ->
            MillenniumIconButton(style = style, onClick = open) {
                AppIcon(
                    imageVector = (state.currentKind ?: AudioOutputKind.OTHER).icon,
                    contentDescription = state.currentName?.takeIf { it.isNotBlank() }?.let { "$description: $it" } ?: description,
                )
            }
        },
    )
}

/** iOS: Apple's AirPlay/Bluetooth route picker. Never shown elsewhere (apps there pick outputs themselves). */
@Composable
internal expect fun SystemAudioRoutePicker(
    contentDescription: String,
    modifier: Modifier,
)

private val AUDIO_OUTPUT_MENU_WIDTH = 300.dp

internal val AudioOutputKind.icon: ImageVector
    get() =
        when (this) {
            AudioOutputKind.SPEAKER, AudioOutputKind.OTHER -> Iconsax.IconsaxSpeaker
            AudioOutputKind.WIRED -> Iconsax.IconsaxHeadphone
            AudioOutputKind.BLUETOOTH -> Iconsax.IconsaxBluetooth
            AudioOutputKind.USB -> Iconsax.IconsaxExternalDrive
            AudioOutputKind.HDMI -> Iconsax.IconsaxMonitor
            AudioOutputKind.AIRPLAY -> Iconsax.IconsaxAirdrop
        }

internal val AudioOutputKind.label: StringResource
    get() =
        when (this) {
            AudioOutputKind.SPEAKER -> Res.string.audio_output_kind_speaker
            AudioOutputKind.WIRED -> Res.string.audio_output_kind_wired
            AudioOutputKind.BLUETOOTH -> Res.string.audio_output_kind_bluetooth
            AudioOutputKind.USB -> Res.string.audio_output_kind_usb
            AudioOutputKind.HDMI -> Res.string.audio_output_kind_hdmi
            AudioOutputKind.AIRPLAY -> Res.string.audio_output_kind_airplay
            AudioOutputKind.OTHER -> Res.string.audio_output_kind_other
        }
