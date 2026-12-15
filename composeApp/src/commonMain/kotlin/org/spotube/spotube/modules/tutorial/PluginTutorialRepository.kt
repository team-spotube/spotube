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

package org.spotube.spotube.modules.tutorial

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.spotube.spotube.core.DebugConfig
import org.spotube.spotube.core.db.Database

interface PluginTutorialStore {
    val isCompleted: StateFlow<Boolean>
    suspend fun markCompleted()
}

/**
 * Persists whether the first-run guided plugin tutorial has already been completed or dismissed.
 * Existing installs (upgrades) default to completed so returning users are never interrupted.
 */
class PluginTutorialRepository(private val database: Database) : PluginTutorialStore {
    companion object {
        private val TUTORIAL_COMPLETED_KEY = booleanPreferencesKey("plugin_tutorial_completed")
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val sessionDismissed = MutableStateFlow(false)

    private val persistedCompleted: StateFlow<Boolean?> = database.settingsDataStore.data
        .map { prefs -> prefs[TUTORIAL_COMPLETED_KEY] ?: database.isExistingInstall }
        .stateIn(scope, SharingStarted.Eagerly, null)

    override val isCompleted: StateFlow<Boolean> = combine(
        persistedCompleted,
        sessionDismissed,
    ) { persisted, dismissed ->
        when {
            dismissed -> true
            DebugConfig.FORCE_PLUGIN_TUTORIAL -> false
            else -> persisted ?: database.isExistingInstall
        }
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = if (DebugConfig.FORCE_PLUGIN_TUTORIAL) false else database.isExistingInstall,
    )

    init {
        scope.launch {
            database.settingsDataStore.edit { prefs ->
                if (TUTORIAL_COMPLETED_KEY !in prefs) {
                    prefs[TUTORIAL_COMPLETED_KEY] = database.isExistingInstall
                }
            }
        }
    }

    override suspend fun markCompleted() {
        sessionDismissed.value = true
        database.settingsDataStore.edit { prefs ->
            prefs[TUTORIAL_COMPLETED_KEY] = true
        }
    }
}
