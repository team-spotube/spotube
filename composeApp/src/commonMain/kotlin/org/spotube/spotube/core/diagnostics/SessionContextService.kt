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

package org.spotube.spotube.core.diagnostics

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import org.spotube.spotube.modules.plugin.PluginManager
import org.spotube.spotube.modules.plugin.PluginManagerStates
import org.spotube.spotube.modules.settings.UserSettings
import org.spotube.spotube.modules.settings.UserSettingsSource

/** Keeps the installed plugins and the settings that matter for bug reports in the session header. */
class SessionContextService(
    pluginManager: PluginManager,
    settings: UserSettingsSource,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    init {
        pluginManager.state.map(::describePlugins).distinctUntilChanged()
            .onEach { if (it != null) Diagnostics.updateInfo(mapOf(SessionInfoKeys.PLUGINS to it)) }
            .launchIn(scope)
        settings.userSettings.map(::describeSettings).distinctUntilChanged()
            .onEach { Diagnostics.updateInfo(mapOf(SessionInfoKeys.SETTINGS to it)) }
            .launchIn(scope)
    }
}

internal fun describePlugins(state: PluginManagerStates): String? {
    if (state !is PluginManagerStates.Data) return null
    if (state.plugins.isEmpty()) return "none"
    return state.plugins.joinToString(", ") { plugin ->
        val roles = state.selectedPlugins.filterValues { it.id == plugin.id }.keys.joinToString("+") { it.name.lowercase() }
        "${plugin.name} ${plugin.version}" + if (roles.isEmpty()) "" else " ($roles)"
    }
}

/** An explicit list, so that a new setting never ends up in reports by accident: no names, folders, ids or keys. */
internal fun describeSettings(settings: UserSettings): String = listOf(
    "language" to settings.language.name,
    "theme" to "${settings.theme.name}/${settings.selectedThemeId ?: "default"}",
    "streaming" to "${settings.streamingMusicFormat.codec}/${settings.streamingMusicFormat.container}",
    "caching" to settings.enableMusicCaching,
    "endless" to settings.enableEndlessPlayback,
    "crossfade" to "${settings.crossfadeSeconds}s",
    "smartTransitions" to settings.smartTransitions,
    "normalization" to settings.loudnessNormalization.name,
    "equalizer" to settings.equalizer.enabled,
    "remoteControl" to settings.allowRemoteControl,
    "discord" to settings.discordRichPresence,
    "tray" to settings.minimizeToTray,
).joinToString(", ") { (key, value) -> "$key=$value" }
