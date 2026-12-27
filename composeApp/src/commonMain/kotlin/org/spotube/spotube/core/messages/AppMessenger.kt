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

package org.spotube.spotube.core.messages

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * A short message for the shell's snackbar.
 *
 * @property isError something failed that isn't the user's doing; the snackbar offers to report it.
 * @property onAction runs when the user taps [actionLabel], e.g. to undo what the message announces.
 */
class AppMessage(
    val text: String,
    val isError: Boolean = false,
    val actionLabel: String? = null,
    val onAction: (() -> Unit)? = null,
)

/**
 * App-wide snackbar messages (Koin single), for services and view models that have no snackbar host of
 * their own. `AppShell` is the only collector.
 */
class AppMessenger {
    private val channel = Channel<AppMessage>(Channel.BUFFERED)
    val messages: Flow<AppMessage> = channel.receiveAsFlow()

    fun show(message: AppMessage) {
        channel.trySend(message)
    }

    fun show(text: String) = show(AppMessage(text))
}
