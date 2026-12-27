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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.resources.iconsax.ArrowLeft3
import org.spotube.spotube.resources.iconsax.Iconsax
import spotube.composeapp.generated.resources.*

@Composable
fun ApplicationBackButton() {
    val navigationCommands: NavigationCommands = koinInject()

    MillenniumIconButton(
        onClick = {
            navigationCommands.pop()
        },
        style = MillenniumIconButtonStyle.Quiet,
    ) {
        AppIcon(
            imageVector = Iconsax.ArrowLeft3,
            contentDescription = stringResource(Res.string.common_back),
        )
    }
}

/** Who draws the window's own buttons (minimize, maximize, close), which sit at the end of the top bar. */
enum class WindowControlsPlacement {
    /** The page's bar does. */
    InBar,

    /** The shell does, over this bar's end: the bar leaves room for them. */
    OverBar,

    /** The shell does, and something else is between this bar and the window's edge. */
    Elsewhere,
}

val LocalWindowControlsPlacement = compositionLocalOf { WindowControlsPlacement.InBar }

/** Zero where windows have no buttons of their own. */
expect val WindowControlsHeight: Dp

/** The window's buttons, for the shell to put in the window's top corner; nothing on phones. */
@Composable
expect fun WindowControlButtons(modifier: Modifier = Modifier)

/** Lets the window be moved by this area on the desktop. */
@Composable
expect fun Modifier.movesWindow(): Modifier

@Composable
expect fun ApplicationMainBar(
    title: @Composable () -> Unit = {},
    subtitle: @Composable () -> Unit = {},
    actions: @Composable (RowScope.() -> Unit) = {},
    backButton: Boolean = true,
    transparent: Boolean = false,
)
