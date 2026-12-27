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

package org.spotube.spotube.modules.shell.nowplaying

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import org.spotube.spotube.core.playback.PlayerEvent

/** What each control feels like; null for the ones that stay silent. */
private val PlayerEvent.haptic: HapticFeedbackType?
    get() =
        when (this) {
            PlayerEvent.TogglePlay -> HapticFeedbackType.ContextClick
            PlayerEvent.Next, PlayerEvent.Previous -> HapticFeedbackType.Confirm
            else -> null
        }

/** [onEvent] with a touch of haptic feedback on play, pause and skips. */
@Composable
internal fun rememberHapticPlayerEvents(onEvent: (PlayerEvent) -> Unit): (PlayerEvent) -> Unit {
    val haptics = LocalHapticFeedback.current
    return remember(haptics, onEvent) {
        { event ->
            event.haptic?.let(haptics::performHapticFeedback)
            onEvent(event)
        }
    }
}
