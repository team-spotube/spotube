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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Pin
import com.composables.icons.lucide.PinOff
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.spotube.spotube.core.library.PinnedCollection
import org.spotube.spotube.core.library.PinnedCollectionsRepository
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.sidebar_pin
import spotube.composeapp.generated.resources.sidebar_unpin

/** Pins or unpins a card's collection: first in Library, and in the desktop sidebar. */
@Composable
internal fun pinMenuItem(
    pin: PinnedCollection,
    repository: PinnedCollectionsRepository = koinInject(),
): AdaptiveMenuItem {
    val pins by repository.pins.collectAsStateWithLifecycle()
    val isPinned = pins.any { it.isSame(pin.id, pin.kind) }
    return AdaptiveMenuItem(
        icon = if (isPinned) Lucide.PinOff else Lucide.Pin,
        label = stringResource(if (isPinned) Res.string.sidebar_unpin else Res.string.sidebar_pin),
        onClick = { repository.toggle(pin) },
    )
}
