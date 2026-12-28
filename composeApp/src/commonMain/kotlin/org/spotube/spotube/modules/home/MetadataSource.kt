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

package org.spotube.spotube.modules.home

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import org.spotube.spotube.modules.plugin.PluginAbility
import org.spotube.spotube.modules.plugin.PluginManager
import org.spotube.spotube.modules.plugin.PluginManagerStates

/** Where online music comes from right now. */
sealed interface MetadataSource {
    /** The plugin in charge, known before it has started. */
    val pluginId: String? get() = null

    /** The plugins are being read, or the selected one is starting. */
    data class Starting(
        override val pluginId: String? = null,
    ) : MetadataSource

    data class Missing(
        val hasInstalledPlugins: Boolean,
    ) : MetadataSource

    /** One is selected but it didn't start. */
    data class Failed(
        override val pluginId: String,
    ) : MetadataSource

    data class Ready(
        override val pluginId: String,
        val isLoggedIn: Boolean,
    ) : MetadataSource
}

private const val PLUGIN_START_TIMEOUT_MS = 15_000L

@OptIn(ExperimentalCoroutinesApi::class)
fun PluginManager.metadataSource(): Flow<MetadataSource> =
    combine(state, selectedMetadataPlugin) { state, service -> state to service }
        .transformLatest { (state, service) ->
            when (state) {
                is PluginManagerStates.Loading -> {
                    emit(MetadataSource.Starting())
                }

                is PluginManagerStates.Data -> {
                    val selected = state.selectedPlugins[PluginAbility.METADATA]
                    if (selected == null) {
                        emit(MetadataSource.Missing(state.plugins.any { PluginAbility.METADATA in it.abilities }))
                    } else if (service == null) {
                        emit(MetadataSource.Starting(selected.id))
                        delay(PLUGIN_START_TIMEOUT_MS)
                        emit(MetadataSource.Failed(selected.id))
                    } else {
                        emitAll(service.loggedInFlow.map { MetadataSource.Ready(service.pluginId, it) })
                    }
                }
            }
        }.distinctUntilChanged()
