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

import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.spotube.millennium.composables.MillenniumTopAppBar

@Composable
actual fun ApplicationMainBar(
    title: @Composable (() -> Unit),
    subtitle: @Composable () -> Unit,
    actions: @Composable (RowScope.() -> Unit),
    backButton: Boolean,
    transparent: Boolean,
) {
    return MillenniumTopAppBar(
        title = title,
        subtitle = subtitle,
        actions = actions,
        windowInsets = WindowInsets.statusBars,
        background = if (transparent) SolidColor(Color.Transparent) else null,
        separatorColor = if (transparent) Color.Transparent else null,
        navigationIcon = {
            if (backButton) {
                ApplicationBackButton()
            }
        },
    )
}

actual val WindowControlsHeight: Dp = 0.dp

@Composable
actual fun WindowControlButtons(modifier: Modifier) = Unit

@Composable
actual fun Modifier.movesWindow(): Modifier = this
