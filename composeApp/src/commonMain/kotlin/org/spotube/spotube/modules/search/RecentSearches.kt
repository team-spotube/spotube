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

package org.spotube.spotube.modules.search

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json

/** What was searched for lately, newest first. */
class RecentSearches(
    private val store: DataStore<Preferences>,
) {
    val searches: Flow<List<String>> = store.data.map { it.read() }.distinctUntilChanged()

    suspend fun add(query: String) {
        val search = query.trim()
        if (search.isEmpty()) return
        change { current -> listOf(search) + current.filterNot { it.equals(search, ignoreCase = true) } }
    }

    suspend fun remove(query: String) = change { current -> current.filterNot { it.equals(query, ignoreCase = true) } }

    suspend fun clear() = change { emptyList() }

    private suspend fun change(update: (List<String>) -> List<String>) {
        store.edit { prefs -> prefs[KEY] = Json.encodeToString(update(prefs.read()).take(LIMIT)) }
    }

    private fun Preferences.read(): List<String> =
        this[KEY]
            ?.let { raw -> runCatching { Json.decodeFromString<List<String>>(raw) }.getOrNull() }
            .orEmpty()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }

    private companion object {
        val KEY = stringPreferencesKey("recent_searches")
        const val LIMIT = 12
    }
}
