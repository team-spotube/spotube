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

package org.spotube.spotube.modules.equalizer

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.snapshotFlow
import org.spotube.millennium.composables.MillenniumTextField
import org.spotube.spotube.core.audioplayer.equalizer.EqualizerSettings
import org.spotube.spotube.resources.iconsax.IconsaxTrash
import spotube.composeapp.generated.resources.common_cancel
import spotube.composeapp.generated.resources.player_equalizer_delete_preset
import spotube.composeapp.generated.resources.player_equalizer_preset_name
import spotube.composeapp.generated.resources.player_equalizer_preset_name_placeholder
import spotube.composeapp.generated.resources.player_equalizer_save
import spotube.composeapp.generated.resources.player_equalizer_save_preset
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composeunstyled.Text
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel
import org.spotube.millennium.composables.MillenniumButton
import org.spotube.millennium.composables.MillenniumButtonStyle
import org.spotube.spotube.core.ui.component.ModernSlider
import org.spotube.millennium.composables.MillenniumSwitch
import org.spotube.spotube.modules.shell.output.label
import org.spotube.spotube.core.audioplayer.equalizer.EqualizerPreset
import org.spotube.spotube.core.ui.component.AdaptiveDialogBottomSheet
import org.spotube.spotube.core.ui.component.AdaptiveDropdownBottomSheet
import org.spotube.spotube.core.ui.component.AdaptiveMenuItem
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxArrowDown4
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.player_equalizer_per_output
import spotube.composeapp.generated.resources.player_equalizer_per_output_description
import spotube.composeapp.generated.resources.player_equalizer_per_output_editing
import spotube.composeapp.generated.resources.common_close
import spotube.composeapp.generated.resources.player_equalizer
import spotube.composeapp.generated.resources.player_equalizer_band_label
import spotube.composeapp.generated.resources.player_equalizer_description
import spotube.composeapp.generated.resources.player_equalizer_enable
import spotube.composeapp.generated.resources.player_equalizer_frequency_hz
import spotube.composeapp.generated.resources.player_equalizer_frequency_khz
import spotube.composeapp.generated.resources.player_equalizer_gain_db
import spotube.composeapp.generated.resources.player_equalizer_preamp
import spotube.composeapp.generated.resources.player_equalizer_frequency_khz_short
import spotube.composeapp.generated.resources.player_equalizer_preamp_short
import spotube.composeapp.generated.resources.player_equalizer_preset_value
import spotube.composeapp.generated.resources.player_equalizer_preset_acoustic
import spotube.composeapp.generated.resources.player_equalizer_preset_bass_boost
import spotube.composeapp.generated.resources.player_equalizer_preset_bass_reducer
import spotube.composeapp.generated.resources.player_equalizer_preset_classical
import spotube.composeapp.generated.resources.player_equalizer_preset_custom
import spotube.composeapp.generated.resources.player_equalizer_preset_electronic
import spotube.composeapp.generated.resources.player_equalizer_preset_flat
import spotube.composeapp.generated.resources.player_equalizer_preset_hip_hop
import spotube.composeapp.generated.resources.player_equalizer_preset_jazz
import spotube.composeapp.generated.resources.player_equalizer_preset_pop
import spotube.composeapp.generated.resources.player_equalizer_preset_rock
import spotube.composeapp.generated.resources.player_equalizer_preset_treble_boost
import spotube.composeapp.generated.resources.player_equalizer_preset_vocal
import spotube.composeapp.generated.resources.player_equalizer_reset

/** The equalizer editor: a dialog on wide windows, a bottom sheet on compact ones. */
@Composable
fun EqualizerSheet(
    onDismiss: () -> Unit,
    viewModel: EqualizerViewModel = koinViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val title = stringResource(Res.string.player_equalizer)
    val dismiss = {
        viewModel.flush()
        onDismiss()
    }
    AdaptiveDialogBottomSheet(
        onDismiss = dismiss,
        title = { Text(title, style = AppTheme.typography.titleMedium) },
        dialogTitle = title,
        actions = {
            // One row on both the dialog and the bottom sheet (which would otherwise stack them).
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                modifier = Modifier.fillMaxWidth()) {
                state.selectedSavedPreset?.let { selected ->
                    MillenniumButton(
                        onClick = { viewModel.deleteSavedPreset(selected.id) },
                        style = MillenniumButtonStyle.Quiet) {
                        AppIcon(
                            imageVector = Iconsax.IconsaxTrash,
                            contentDescription = stringResource(Res.string.player_equalizer_delete_preset, selected.name),
                            modifier = Modifier.size(16.dp))
                    }
                }
                if (state.showSavePresetButton) {
                    MillenniumButton(
                        onClick = viewModel::startNamingPreset,
                        enabled = state.canSaveMorePresets,
                        style = MillenniumButtonStyle.Secondary) {
                        Text(stringResource(Res.string.player_equalizer_save_preset), maxLines = 1)
                    }
                }
                MillenniumButton(
                    onClick = viewModel::reset,
                    enabled = state.canReset,
                    style = MillenniumButtonStyle.Quiet) { Text(stringResource(Res.string.player_equalizer_reset)) }
                MillenniumButton(
                    onClick = dismiss,
                    style = MillenniumButtonStyle.Secondary) { Text(stringResource(Res.string.common_close)) }
            }
        }) {
        EqualizerContent(state = state, viewModel = viewModel)
    }
    if (state.isNamingPreset) {
        NewPresetDialog(state = state, viewModel = viewModel)
    }
}

@Composable
private fun EqualizerContent(state: EqualizerUiState, viewModel: EqualizerViewModel) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(
            stringResource(Res.string.player_equalizer_description),
            style = AppTheme.typography.bodySmall,
            color = AppTheme.colors.onSurfaceVariant)

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MillenniumSwitch(
                checked = state.enabled,
                onCheckedChange = viewModel::setEnabled,
                label = stringResource(Res.string.player_equalizer_enable))
            Spacer(Modifier.weight(1f))
            PresetPicker(state = state, viewModel = viewModel)
        }

        if (state.perOutputAvailable) {
            val outputLabel = state.outputName.ifBlank { state.outputKind?.let { stringResource(it.label) }.orEmpty() }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                MillenniumSwitch(
                    checked = state.perOutput,
                    onCheckedChange = viewModel::setPerOutput,
                    label = stringResource(Res.string.player_equalizer_per_output))
                Text(
                    if (state.perOutput) {
                        stringResource(Res.string.player_equalizer_per_output_editing, outputLabel)
                    } else {
                        stringResource(Res.string.player_equalizer_per_output_description)
                    },
                    style = AppTheme.typography.bodySmall,
                    color = AppTheme.colors.onSurfaceVariant)
            }
        }

        GraphicEqualizer(state = state, viewModel = viewModel)
    }
}

@Composable
private fun PresetPicker(state: EqualizerUiState, viewModel: EqualizerViewModel) {
    val selectedLabel = state.selectedSavedPreset?.name ?: equalizerPresetLabel(state.selectedPreset)
    // The user's own presets come first, so they never hide below the built-ins.
    val saved = state.savedPresets.map { preset ->
        AdaptiveMenuItem(
            label = preset.name,
            onClick = { viewModel.selectSavedPreset(preset.id) },
            selected = preset == state.selectedSavedPreset)
    }
    val builtIn = state.presets.mapIndexed { index, preset ->
        AdaptiveMenuItem(
            label = stringResource(preset.labelRes),
            onClick = { viewModel.selectPreset(preset) },
            selected = preset == state.selectedPreset,
            dividerBefore = index == 0 && saved.isNotEmpty())
    }
    AdaptiveDropdownBottomSheet(
        items = saved + builtIn,
        trigger = { onClick ->
            MillenniumButton(onClick = onClick, style = MillenniumButtonStyle.Secondary) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(Res.string.player_equalizer_preset_value, selectedLabel), maxLines = 1)
                    AppIcon(
                        imageVector = Iconsax.IconsaxArrowDown4,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp))
                }
            }
        })
}

/** Asks for a name, then saves the current bands (not the preamp) as a new preset. */
@Composable
private fun NewPresetDialog(state: EqualizerUiState, viewModel: EqualizerViewModel) {
    val title = stringResource(Res.string.player_equalizer_save_preset)
    val nameState = rememberTextFieldState(state.newPresetName)
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(nameState) {
        snapshotFlow { nameState.text.toString() }.collect(viewModel::updateNewPresetName)
    }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    AdaptiveDialogBottomSheet(
        onDismiss = viewModel::cancelNamingPreset,
        title = { Text(title, style = AppTheme.typography.titleMedium) },
        dialogTitle = title,
        actions = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                modifier = Modifier.fillMaxWidth()) {
                MillenniumButton(
                    onClick = viewModel::cancelNamingPreset,
                    style = MillenniumButtonStyle.Quiet) { Text(stringResource(Res.string.common_cancel)) }
                MillenniumButton(
                    onClick = viewModel::confirmNewPreset,
                    enabled = state.canConfirmNewPreset,
                    style = MillenniumButtonStyle.Primary) { Text(stringResource(Res.string.player_equalizer_save)) }
            }
        }) {
        MillenniumTextField(
            state = nameState,
            label = stringResource(Res.string.player_equalizer_preset_name),
            placeholder = stringResource(Res.string.player_equalizer_preset_name_placeholder),
            modifier = Modifier.fillMaxWidth().focusRequester(focusRequester))
    }
}

/**
 * The classic graphic-equalizer layout: a dB scale on the left, the preamp, a divider, then one
 * vertical slider per band from bass (left) to treble (right), each with its gain above and its
 * frequency below.
 */
@Composable
private fun GraphicEqualizer(state: EqualizerUiState, viewModel: EqualizerViewModel) {
    val min = formatScaleDb(state.gainRange.start)
    val max = formatScaleDb(state.gainRange.endInclusive)
    Row(
        modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        // dB scale, aligned with the slider tracks.
        Column(
            modifier = Modifier.padding(top = LABEL_HEIGHT, bottom = LABEL_HEIGHT),
            horizontalAlignment = Alignment.End) {
            Column(
                modifier = Modifier.height(SLIDER_LENGTH),
                verticalArrangement = Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.End) {
                ScaleLabel(stringResource(Res.string.player_equalizer_gain_db, max))
                ScaleLabel(stringResource(Res.string.player_equalizer_gain_db, "0"))
                ScaleLabel(stringResource(Res.string.player_equalizer_gain_db, min))
            }
        }

        BandColumn(
            value = state.preampDb,
            valueLabel = state.preampLabel,
            caption = stringResource(Res.string.player_equalizer_preamp_short),
            accessibilityLabel = stringResource(Res.string.player_equalizer_preamp),
            state = state,
            onChange = viewModel::setPreamp,
            modifier = Modifier.weight(1f))

        Box(
            Modifier
                .padding(vertical = LABEL_HEIGHT)
                .width(1.dp)
                .fillMaxHeight()
                .background(AppTheme.colors.outlineVariant))

        state.bands.forEach { band ->
            val fullFrequency = stringResource(
                if (band.kilohertz) Res.string.player_equalizer_frequency_khz else Res.string.player_equalizer_frequency_hz,
                band.frequency)
            BandColumn(
                value = band.gainDb,
                valueLabel = band.gainLabel,
                caption = if (band.kilohertz) {
                    stringResource(Res.string.player_equalizer_frequency_khz_short, band.frequency)
                } else {
                    band.frequency
                },
                accessibilityLabel = stringResource(Res.string.player_equalizer_band_label, fullFrequency),
                state = state,
                onChange = { viewModel.setBandGain(band.index, it) },
                modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun BandColumn(
    value: Float,
    valueLabel: String,
    caption: String,
    accessibilityLabel: String,
    state: EqualizerUiState,
    onChange: (Float) -> Unit,
    modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            valueLabel,
            modifier = Modifier.height(LABEL_HEIGHT),
            style = AppTheme.typography.labelSmall,
            color = if (state.enabled) AppTheme.colors.onSurface else AppTheme.colors.onSurfaceVariant,
            maxLines = 1)
        VerticalSlider(
            value = value,
            onValueChange = onChange,
            label = accessibilityLabel,
            enabled = state.enabled,
            valueRange = state.gainRange,
            steps = state.gainSteps,
            modifier = Modifier.height(SLIDER_LENGTH).fillMaxWidth())
        Text(
            caption,
            modifier = Modifier.height(LABEL_HEIGHT),
            style = AppTheme.typography.labelSmall,
            color = AppTheme.colors.onSurfaceVariant,
            maxLines = 1)
    }
}

/**
 * A [MillenniumSlider] turned 90° counter-clockwise: minimum at the bottom, maximum at the top.
 * Layout swaps width and height around the rotation; pointer input follows the graphics layer.
 */
@Composable
private fun VerticalSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    label: String,
    enabled: Boolean,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    modifier: Modifier = Modifier) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        ModernSlider(
            value = value,
            onValueChange = onValueChange,
            label = label,
            enabled = enabled,
            valueRange = valueRange,
            steps = steps,
            alwaysShowThumb = true,
            accentRest = true,
            modifier = Modifier
                .graphicsLayer {
                    rotationZ = 270f
                    transformOrigin = TransformOrigin(0f, 0f)
                }
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(
                        Constraints(
                            minWidth = constraints.minHeight,
                            maxWidth = constraints.maxHeight,
                            minHeight = 0,
                            maxHeight = constraints.maxWidth))
                    layout(placeable.height, placeable.width) {
                        placeable.place(-placeable.width, 0)
                    }
                })
    }
}

@Composable
private fun ScaleLabel(text: String) {
    Text(
        text,
        style = AppTheme.typography.labelSmall,
        color = AppTheme.colors.onSurfaceVariant,
        maxLines = 1)
}

/** "+12", "-12": whole dB for the scale. */
private fun formatScaleDb(db: Float): String {
    val whole = db.toInt()
    return if (whole > 0) "+$whole" else whole.toString()
}

private val SLIDER_LENGTH = 200.dp
private val LABEL_HEIGHT = 20.dp

private val EqualizerPreset.labelRes: StringResource
    get() = when (this) {
        EqualizerPreset.Flat -> Res.string.player_equalizer_preset_flat
        EqualizerPreset.BassBoost -> Res.string.player_equalizer_preset_bass_boost
        EqualizerPreset.BassReducer -> Res.string.player_equalizer_preset_bass_reducer
        EqualizerPreset.TrebleBoost -> Res.string.player_equalizer_preset_treble_boost
        EqualizerPreset.Vocal -> Res.string.player_equalizer_preset_vocal
        EqualizerPreset.Rock -> Res.string.player_equalizer_preset_rock
        EqualizerPreset.Pop -> Res.string.player_equalizer_preset_pop
        EqualizerPreset.Jazz -> Res.string.player_equalizer_preset_jazz
        EqualizerPreset.Classical -> Res.string.player_equalizer_preset_classical
        EqualizerPreset.Electronic -> Res.string.player_equalizer_preset_electronic
        EqualizerPreset.HipHop -> Res.string.player_equalizer_preset_hip_hop
        EqualizerPreset.Acoustic -> Res.string.player_equalizer_preset_acoustic
    }

@Composable
private fun equalizerPresetLabel(preset: EqualizerPreset?): String =
    preset?.let { stringResource(it.labelRes) } ?: stringResource(Res.string.player_equalizer_preset_custom)

/** Name of the selected preset (built-in or saved), or "Custom", for summaries such as the settings row. */
@Composable
fun equalizerSelectionLabel(settings: EqualizerSettings): String =
    settings.savedPresets.firstOrNull { it.id == settings.presetId }?.name
        ?: equalizerPresetLabel(EqualizerPreset.fromId(settings.presetId))
