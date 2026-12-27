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

package org.spotube.spotube.modules.shell.desktop

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtMost
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.min
import org.spotube.spotube.core.ui.theming.engine.SidePanelRootProps

internal data class SidePanelMetrics(
    val docked: Boolean,
    val width: Dp,
    val maxWidth: Dp,
)

/** Fits the panel into [available], the width it shares with the page: docked if the page stays usable, else floating. */
internal fun sidePanelMetrics(
    available: Dp,
    wanted: Dp?,
    theme: SidePanelRootProps,
): SidePanelMetrics {
    val room = available - theme.minPageWidth
    val docked = room >= theme.minWidth
    val maxWidth = min(theme.maxWidth, if (docked) room else available)
    return SidePanelMetrics(docked, (wanted ?: theme.width).coerceIn(theme.minWidth.coerceAtMost(maxWidth), maxWidth), maxWidth)
}
