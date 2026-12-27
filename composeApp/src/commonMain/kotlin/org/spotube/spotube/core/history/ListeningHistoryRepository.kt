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

package org.spotube.spotube.core.history

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.json.Json
import org.spotube.spotube.core.db.DatabaseKeys

/**
 * What was played lately, on this device only: nothing here is ever sent anywhere. Written by
 * [ListeningHistoryRecorder], read by Home, Search and the Library's "recently played" order.
 */
class ListeningHistoryRepository(
    private val store: DataStore<Preferences>,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private val json = Json { ignoreUnknownKeys = true }

    /** Null until the store has been read, so Home can tell "no history" from "not known yet". */
    val history: StateFlow<ListeningHistory?> =
        store.data
            .map { it.readHistory() }
            .catch { emit(ListeningHistory()) }
            .stateIn(scope, SharingStarted.Eagerly, null)

    suspend fun record(
        track: PlayedTrack,
        collection: PlayedCollection?,
    ) {
        store.edit { prefs ->
            prefs[DatabaseKeys.LISTENING_HISTORY_KEY] =
                json.encodeToString(prefs.readHistory().withPlay(track, collection))
        }
    }

    suspend fun clear() {
        store.edit { it.remove(DatabaseKeys.LISTENING_HISTORY_KEY) }
    }

    private fun Preferences.readHistory(): ListeningHistory =
        this[DatabaseKeys.LISTENING_HISTORY_KEY]
            ?.let { raw -> runCatching { json.decodeFromString<ListeningHistory>(raw) }.getOrNull() }
            ?: ListeningHistory()
}
