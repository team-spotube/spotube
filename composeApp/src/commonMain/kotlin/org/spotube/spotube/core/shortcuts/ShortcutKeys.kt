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

package org.spotube.spotube.core.shortcuts

import androidx.compose.runtime.Composable
import androidx.compose.ui.input.key.Key
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.composables.MillenniumTooltip
import org.spotube.spotube.PlatformType
import org.spotube.spotube.getPlatform
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.shortcut_hint
import spotube.composeapp.generated.resources.shortcut_key_ctrl
import spotube.composeapp.generated.resources.shortcut_key_shift
import spotube.composeapp.generated.resources.shortcut_key_space

/** The keys shown for an action. [resolveShortcut] decides what they do; a test keeps the two in step. */
internal data class ShortcutKeys(
    val key: Key,
    val label: String?,
    val ctrl: Boolean = false,
    val shift: Boolean = false,
)

internal val ShortcutAction.keys: ShortcutKeys?
    get() =
        when (this) {
            // Null label: a key whose name is translated.
            ShortcutAction.PlayPause -> ShortcutKeys(Key.Spacebar, label = null)

            ShortcutAction.Next -> ShortcutKeys(Key.DirectionRight, "→", ctrl = true)

            ShortcutAction.Previous -> ShortcutKeys(Key.DirectionLeft, "←", ctrl = true)

            ShortcutAction.ToggleShuffle -> ShortcutKeys(Key.S, "S", ctrl = true)

            ShortcutAction.ToggleLoop -> ShortcutKeys(Key.R, "R", ctrl = true)

            ShortcutAction.OpenLyrics -> ShortcutKeys(Key.L, "L", ctrl = true, shift = true)

            ShortcutAction.ToggleQueue -> ShortcutKeys(Key.J, "J", ctrl = true)

            ShortcutAction.ToggleNowPlaying -> ShortcutKeys(Key.N, "N", ctrl = true, shift = true)

            ShortcutAction.ToggleMiniPlayer -> ShortcutKeys(Key.M, "M", ctrl = true, shift = true)

            else -> null
        }

@Composable
fun shortcutLabel(action: ShortcutAction): String? {
    val keys = action.keys ?: return null
    val key = keys.label ?: stringResource(Res.string.shortcut_key_space)
    if (getPlatform().type == PlatformType.MacOS) {
        return (if (keys.shift) "⇧" else "") + (if (keys.ctrl) "⌘" else "") + key
    }
    return listOfNotNull(
        stringResource(Res.string.shortcut_key_ctrl).takeIf { keys.ctrl },
        stringResource(Res.string.shortcut_key_shift).takeIf { keys.shift },
        key,
    ).joinToString("+")
}

/** The tooltip of an icon-only control, naming the shortcut that does the same. */
@Composable
fun ShortcutTooltip(
    text: String,
    action: ShortcutAction? = null,
    anchor: @Composable () -> Unit,
) {
    val keys = action?.let { shortcutLabel(it) }
    MillenniumTooltip(if (keys == null) text else stringResource(Res.string.shortcut_hint, text, keys), anchor = anchor)
}
