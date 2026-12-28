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

package org.spotube.spotube.modules.lyrics

import org.spotube.spotube.modules.plugin.PluginAbility
import org.spotube.spotube.modules.plugin.PluginEntry
import org.spotube.spotube.modules.plugin.PluginManagerStates

/** GitHub repository of the Spicy Lyrics plugin, which the lyrics options suggest. */
const val SPICY_PLUGIN_REPOSITORY = "nilscrafthd/spotube-plugin-spicy-lyrics"

/** The plugin's latest release asset; the install goes through the usual permission prompt. */
const val SPICY_PLUGIN_URL =
    "https://github.com/$SPICY_PLUGIN_REPOSITORY/releases/latest/download/plugin-production.smplug"

/** What the lyrics options can suggest about the Spicy Lyrics plugin. It never limits other plugins. */
enum class SpicyPluginState {
    /** Installed and the selected lyrics source. */
    ACTIVE,

    /** Installed, but another lyrics source is selected. */
    INSTALLED,

    /** Not installed. */
    MISSING,
}

/** A lyrics plugin that declares the Spicy Lyrics repository. */
fun isSpicyLyricsPlugin(entry: PluginEntry): Boolean =
    PluginAbility.LYRICS in entry.abilities &&
        entry.repository.contains(SPICY_PLUGIN_REPOSITORY, ignoreCase = true)

/** The Spicy Lyrics plugin if installed. */
fun installedSpicyPlugin(state: PluginManagerStates): PluginEntry? = (state as? PluginManagerStates.Data)?.plugins?.firstOrNull(::isSpicyLyricsPlugin)

/** While the plugin list loads nothing is suggested. */
fun spicyPluginState(state: PluginManagerStates): SpicyPluginState {
    val data = state as? PluginManagerStates.Data ?: return SpicyPluginState.ACTIVE
    val spicy = data.plugins.firstOrNull(::isSpicyLyricsPlugin) ?: return SpicyPluginState.MISSING
    val selected = data.selectedPlugins[PluginAbility.LYRICS]
    return if (selected?.id == spicy.id) SpicyPluginState.ACTIVE else SpicyPluginState.INSTALLED
}
