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

package org.spotube.spotube.modules.lyrics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.composeunstyled.Text
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.composables.MillenniumButton
import org.spotube.millennium.composables.MillenniumButtonStyle
import org.spotube.millennium.theme.MillenniumTheme
import org.spotube.spotube.core.ui.component.AdaptiveDialogBottomSheet
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.modules.settings.LYRICS_OFFSET_RANGE
import org.spotube.spotube.modules.settings.LYRICS_SIZE_RANGE
import org.spotube.spotube.modules.settings.LyricsCanvasMode
import org.spotube.spotube.modules.settings.LyricsSettings
import org.spotube.spotube.modules.settings.components.SwitchSettingCard
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.lyrics_option_background
import spotube.composeapp.generated.resources.lyrics_option_background_desc
import spotube.composeapp.generated.resources.lyrics_option_bg_vocals
import spotube.composeapp.generated.resources.lyrics_option_bg_vocals_desc
import spotube.composeapp.generated.resources.lyrics_option_blur
import spotube.composeapp.generated.resources.lyrics_option_blur_desc
import spotube.composeapp.generated.resources.lyrics_option_canvas
import spotube.composeapp.generated.resources.lyrics_option_canvas_background
import spotube.composeapp.generated.resources.lyrics_option_canvas_cover
import spotube.composeapp.generated.resources.lyrics_option_canvas_desc
import spotube.composeapp.generated.resources.lyrics_option_canvas_hide_from_player
import spotube.composeapp.generated.resources.lyrics_option_canvas_off
import spotube.composeapp.generated.resources.lyrics_option_canvas_show_in_player
import spotube.composeapp.generated.resources.lyrics_option_center
import spotube.composeapp.generated.resources.lyrics_option_center_desc
import spotube.composeapp.generated.resources.lyrics_option_dots
import spotube.composeapp.generated.resources.lyrics_option_dots_desc
import spotube.composeapp.generated.resources.lyrics_option_glow
import spotube.composeapp.generated.resources.lyrics_option_glow_desc
import spotube.composeapp.generated.resources.lyrics_option_letters
import spotube.composeapp.generated.resources.lyrics_option_letters_desc
import spotube.composeapp.generated.resources.lyrics_option_offset
import spotube.composeapp.generated.resources.lyrics_option_offset_value
import spotube.composeapp.generated.resources.lyrics_option_reset
import spotube.composeapp.generated.resources.lyrics_option_romanization
import spotube.composeapp.generated.resources.lyrics_option_romanization_desc
import spotube.composeapp.generated.resources.lyrics_option_size
import spotube.composeapp.generated.resources.lyrics_option_size_value
import spotube.composeapp.generated.resources.lyrics_option_springs
import spotube.composeapp.generated.resources.lyrics_option_springs_desc
import spotube.composeapp.generated.resources.lyrics_options_title
import spotube.composeapp.generated.resources.lyrics_plugin_failed
import spotube.composeapp.generated.resources.lyrics_plugin_install
import spotube.composeapp.generated.resources.lyrics_plugin_installing
import spotube.composeapp.generated.resources.lyrics_plugin_promo_desc
import spotube.composeapp.generated.resources.lyrics_plugin_promo_title
import spotube.composeapp.generated.resources.lyrics_plugin_use
import spotube.composeapp.generated.resources.lyrics_plugin_use_desc

private const val SIZE_STEP = 10
private const val OFFSET_STEP = 100

/** Display options of the lyrics view. Every change goes to the ViewModel. */
@Composable
fun LyricsOptionsSheet(
    settings: LyricsSettings,
    spicyPlugin: SpicyPluginState = SpicyPluginState.ACTIVE,
    pluginInstalling: Boolean = false,
    pluginInstallFailed: Boolean = false,
    onInstallPlugin: () -> Unit = {},
    onUsePlugin: () -> Unit = {},
    onDismiss: () -> Unit,
    onSizeChange: (Int) -> Unit,
    onBlurChange: (Boolean) -> Unit,
    onRomanizationChange: (Boolean) -> Unit,
    onOffsetChange: (Int) -> Unit,
    onOptionsChange: (LyricsSettings.() -> LyricsSettings) -> Unit,
) {
    val title = stringResource(Res.string.lyrics_options_title)
    AdaptiveDialogBottomSheet(
        onDismiss = onDismiss,
        title = { Text(title, style = AppTheme.typography.titleMedium) },
        dialogTitle = title,
        modifier = Modifier.widthIn(max = 560.dp),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 620.dp)
                    .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (spicyPlugin != SpicyPluginState.ACTIVE) {
                PluginPromo(spicyPlugin, pluginInstalling, pluginInstallFailed, onInstallPlugin, onUsePlugin)
            }
            Stepper(
                label = stringResource(Res.string.lyrics_option_size),
                value = stringResource(Res.string.lyrics_option_size_value, settings.sizePercent),
                onMinus = { onSizeChange((settings.sizePercent - SIZE_STEP).coerceIn(LYRICS_SIZE_RANGE)) },
                onPlus = { onSizeChange((settings.sizePercent + SIZE_STEP).coerceIn(LYRICS_SIZE_RANGE)) },
                onReset = { onSizeChange(100) },
            )
            Stepper(
                label = stringResource(Res.string.lyrics_option_offset),
                value = stringResource(Res.string.lyrics_option_offset_value, settings.offsetMs),
                onMinus = { onOffsetChange((settings.offsetMs - OFFSET_STEP).coerceIn(LYRICS_OFFSET_RANGE)) },
                onPlus = { onOffsetChange((settings.offsetMs + OFFSET_STEP).coerceIn(LYRICS_OFFSET_RANGE)) },
                onReset = { onOffsetChange(0) },
            )
            Toggle(Res.string.lyrics_option_background, Res.string.lyrics_option_background_desc, settings.dynamicBackground) {
                onOptionsChange { copy(dynamicBackground = it) }
            }
            CanvasModePicker(settings.canvasMode) { mode -> onOptionsChange { copy(canvasMode = mode) } }
            if (settings.canvasMode == LyricsCanvasMode.BACKGROUND) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    MillenniumButton(
                        onClick = {
                            onOptionsChange { copy(showCanvasInNowPlaying = !showCanvasInNowPlaying) }
                        },
                        style =
                            if (settings.showCanvasInNowPlaying) {
                                MillenniumButtonStyle.Primary
                            } else {
                                MillenniumButtonStyle.Secondary
                            },
                    ) {
                        Text(
                            stringResource(
                                if (settings.showCanvasInNowPlaying) {
                                    Res.string.lyrics_option_canvas_hide_from_player
                                } else {
                                    Res.string.lyrics_option_canvas_show_in_player
                                },
                            ),
                        )
                    }
                }
            }
            Toggle(Res.string.lyrics_option_glow, Res.string.lyrics_option_glow_desc, settings.glow) {
                onOptionsChange { copy(glow = it) }
            }
            Toggle(Res.string.lyrics_option_letters, Res.string.lyrics_option_letters_desc, settings.letterEmphasis) {
                onOptionsChange { copy(letterEmphasis = it) }
            }
            Toggle(Res.string.lyrics_option_springs, Res.string.lyrics_option_springs_desc, settings.springAnimations) {
                onOptionsChange { copy(springAnimations = it) }
            }
            Toggle(Res.string.lyrics_option_blur, Res.string.lyrics_option_blur_desc, settings.blurInactiveLines, onBlurChange)
            Toggle(Res.string.lyrics_option_bg_vocals, Res.string.lyrics_option_bg_vocals_desc, settings.showBackgroundVocals) {
                onOptionsChange { copy(showBackgroundVocals = it) }
            }
            Toggle(Res.string.lyrics_option_dots, Res.string.lyrics_option_dots_desc, settings.interludeDots) {
                onOptionsChange { copy(interludeDots = it) }
            }
            Toggle(Res.string.lyrics_option_center, Res.string.lyrics_option_center_desc, settings.centerAligned) {
                onOptionsChange { copy(centerAligned = it) }
            }
            Toggle(
                Res.string.lyrics_option_romanization,
                Res.string.lyrics_option_romanization_desc,
                settings.showRomanization,
                onRomanizationChange,
            )
        }
    }
}

/** Off / Background / Cover, as three buttons in a row; the chosen one is highlighted. */
@Composable
private fun CanvasModePicker(
    selected: LyricsCanvasMode,
    onSelect: (LyricsCanvasMode) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(stringResource(Res.string.lyrics_option_canvas), style = AppTheme.typography.bodyLarge)
        Text(
            stringResource(Res.string.lyrics_option_canvas_desc),
            style = AppTheme.typography.bodySmall,
            color = MillenniumTheme.colors.muted,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((mode, label) in listOf(
                LyricsCanvasMode.OFF to Res.string.lyrics_option_canvas_off,
                LyricsCanvasMode.BACKGROUND to Res.string.lyrics_option_canvas_background,
                LyricsCanvasMode.COVER to Res.string.lyrics_option_canvas_cover,
            )) {
                MillenniumButton(
                    onClick = { onSelect(mode) },
                    modifier = Modifier.weight(1f),
                    style = if (mode == selected) MillenniumButtonStyle.Primary else MillenniumButtonStyle.Secondary,
                ) { Text(stringResource(label), maxLines = 1, textAlign = TextAlign.Center) }
            }
        }
    }
}

@Composable
private fun Toggle(
    title: StringResource,
    subtitle: StringResource,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    SwitchSettingCard(
        title = stringResource(title),
        subtitle = stringResource(subtitle),
        checked = checked,
        onCheckedChange = onChange,
    )
}

/** Suggests the Spicy Lyrics plugin; every option below stays usable without it. */
@Composable
private fun PluginPromo(
    state: SpicyPluginState,
    installing: Boolean,
    failed: Boolean,
    onInstall: () -> Unit,
    onUse: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(stringResource(Res.string.lyrics_plugin_promo_title), style = AppTheme.typography.bodyLarge)
        Text(
            stringResource(
                if (state == SpicyPluginState.MISSING) {
                    Res.string.lyrics_plugin_promo_desc
                } else {
                    Res.string.lyrics_plugin_use_desc
                },
            ),
            style = AppTheme.typography.bodySmall,
            color = MillenniumTheme.colors.muted,
        )
        if (failed) {
            Text(
                stringResource(Res.string.lyrics_plugin_failed),
                style = AppTheme.typography.bodySmall,
                color = MillenniumTheme.colors.muted,
            )
        }
        MillenniumButton(
            onClick = if (state == SpicyPluginState.MISSING) onInstall else onUse,
            modifier = Modifier.fillMaxWidth(),
            style = MillenniumButtonStyle.Primary,
            enabled = !installing,
        ) {
            Text(
                stringResource(
                    when {
                        installing -> Res.string.lyrics_plugin_installing
                        state == SpicyPluginState.MISSING -> Res.string.lyrics_plugin_install
                        else -> Res.string.lyrics_plugin_use
                    },
                ),
                maxLines = 1,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** Label on its own line, controls below it, so narrow screens never squeeze the label. */
@Composable
private fun Stepper(
    label: String,
    value: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    onReset: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(label, style = AppTheme.typography.bodyLarge)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MillenniumButton(onClick = onMinus, style = MillenniumButtonStyle.Secondary) { Text("−") }
            Text(
                value,
                style = AppTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                maxLines = 1,
                modifier = Modifier.widthIn(min = 72.dp),
            )
            MillenniumButton(onClick = onPlus, style = MillenniumButtonStyle.Secondary) { Text("+") }
            Spacer(Modifier.weight(1f))
            MillenniumButton(onClick = onReset, style = MillenniumButtonStyle.Secondary) {
                Text(stringResource(Res.string.lyrics_option_reset), maxLines = 1)
            }
        }
    }
}
