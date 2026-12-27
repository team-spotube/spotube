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

package org.spotube.spotube.core.ui.misc

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.composeunstyled.currentWindowWidthBreakpoint
import org.spotube.millennium.adaptive.WindowBreakpoints

/** How much room a page has, in the same steps as the window's breakpoints. */
enum class PageWidth {
    Compact,
    Medium,
    Expanded,
    ;

    companion object {
        fun of(width: Dp): PageWidth =
            when {
                width < 600.dp -> Compact
                width < 840.dp -> Medium
                else -> Expanded
            }
    }
}

private val LocalPageWidth = compositionLocalOf<PageWidth?> { null }

/** The width of the surrounding [MeasuredPage], or of the window outside of one. */
@Composable
fun currentPageWidth(): PageWidth =
    LocalPageWidth.current ?: run {
        val window = currentWindowWidthBreakpoint()
        when {
            window isAtLeast WindowBreakpoints.Expanded -> PageWidth.Expanded
            window isAtLeast WindowBreakpoints.Medium -> PageWidth.Medium
            else -> PageWidth.Compact
        }
    }

/** A page beside the sidebar and a docked panel is much narrower than its window; [content] asks [currentPageWidth]. */
@Composable
fun MeasuredPage(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalPageWidth provides PageWidth.of(maxWidth), content = content)
    }
}
