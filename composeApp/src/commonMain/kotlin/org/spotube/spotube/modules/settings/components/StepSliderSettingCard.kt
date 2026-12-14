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

package org.spotube.spotube.modules.settings.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.dp
import com.composeunstyled.Text
import org.spotube.millennium.composables.MillenniumListTile
import org.spotube.millennium.composables.MillenniumSlider
import org.spotube.millennium.theme.MillenniumTheme
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.ScreensSlots
import kotlin.math.roundToInt

/**
 * A setting picked from a few ordered [options] with a stepped slider, each stop labelled under the
 * track. The current value is shown on the right of the title.
 */
@Composable
internal fun <T> StepSliderSettingCard(
    title: String,
    subtitle: String? = null,
    options: List<T>,
    selectedOption: T,
    optionLabel: @Composable (T) -> String,
    onOptionSelected: (T) -> Unit,
    icon: (@Composable () -> Unit)? = null) {
    val row = AppComponents.slot(ScreensSlots.SettingsRow)[AppState.Default]
    val savedIndex = options.indexOf(selectedOption)
    val savedValueNotListed = savedIndex < 0
    // The thumb follows the finger until the saved setting catches up, so it doesn't snap back
    // mid-drag. A saved value that isn't one of the options left (a preset a newer build
    // removed) parks the thumb at the first stop but keeps showing that value's label, so the
    // row never claims a different setting than the stored one.
    var selectedIndex by remember(savedIndex) { mutableIntStateOf(savedIndex.coerceAtLeast(0)) }
    val shownOption = if (savedValueNotListed && selectedIndex == 0) {
        selectedOption
    } else {
        options.getOrNull(selectedIndex) ?: selectedOption
    }
    val lastIndex = options.lastIndex.coerceAtLeast(1)
    MillenniumListTile(
        selected = false,
        onClick = {},
        leading = icon,
        title = { Text(title, style = row.titleStyle) },
        subtitle = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                subtitle?.let { Text(it, style = row.subtitleStyle) }
                MillenniumSlider(
                    value = selectedIndex.toFloat(),
                    onValueChange = { value ->
                        // Stepped: only a new stop is a change, so a drag saves a handful of times at most.
                        val index = value.roundToInt().coerceIn(0, options.lastIndex)
                        if (index != selectedIndex) {
                            selectedIndex = index
                            onOptionSelected(options[index])
                        }
                    },
                    label = title,
                    valueRange = 0f..lastIndex.toFloat(),
                    steps = (lastIndex - 1).coerceAtLeast(0),
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                StopLabels(
                    labels = options.map { optionLabel(it) },
                    selectedIndex = selectedIndex,
                    modifier = Modifier.fillMaxWidth())
            }
        },
        trailing = {
            Text(
                optionLabel(shownOption),
                style = AppTheme.typography.labelLarge,
                color = AppTheme.colors.primary)
        })
}

/** One label under each slider stop, centred on where the thumb sits and kept inside the row. */
@Composable
private fun StopLabels(labels: List<String>, selectedIndex: Int, modifier: Modifier = Modifier) {
    // The thumb travels between half-thumb insets (see MillenniumSlider).
    val inset = MillenniumTheme.sliderTheme.states.default.thumbSize / 2
    Layout(
        modifier = modifier,
        content = {
            labels.forEachIndexed { index, label ->
                Text(
                    label,
                    style = AppTheme.typography.labelSmall,
                    color = if (index == selectedIndex) AppTheme.colors.onSurface else AppTheme.colors.onSurfaceVariant,
                    maxLines = 1)
            }
        }) { measurables, constraints ->
        val placeables = measurables.map { it.measure(constraints.copy(minWidth = 0)) }
        val width = constraints.maxWidth
        val height = placeables.maxOfOrNull { it.height } ?: 0
        val insetPx = inset.roundToPx()
        val track = (width - 2 * insetPx).coerceAtLeast(0)
        val last = (placeables.size - 1).coerceAtLeast(1)
        layout(width, height) {
            placeables.forEachIndexed { index, placeable ->
                val center = insetPx + track * index / last
                val x = (center - placeable.width / 2).coerceIn(0, (width - placeable.width).coerceAtLeast(0))
                placeable.place(x, 0)
            }
        }
    }
}
