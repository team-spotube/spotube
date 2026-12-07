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

import androidx.compose.ui.geometry.Rect
import org.spotube.spotube.modules.plugin.GitHubRepo
import org.spotube.spotube.modules.plugin.isOfficialPlugin
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

private const val FEATURED_PLUGIN_TOKEN_B64 = "c3BvdGlmeQ=="

@OptIn(ExperimentalEncodingApi::class)
private val featuredPluginToken: String by lazy {
    Base64.decode(FEATURED_PLUGIN_TOKEN_B64).decodeToString()
}

/**
 * Returns the index of the featured metadata plugin in [repos], preferring official plugins,
 * or `-1` if not present.
 */
internal fun findFeaturedPluginIndex(repos: List<GitHubRepo>): Int {
    val token = featuredPluginToken
    val official = repos.indexOfFirst { it.isOfficialPlugin && it.fullName.contains(token, ignoreCase = true) }
    if (official >= 0) return official
    return repos.indexOfFirst { it.fullName.contains(token, ignoreCase = true) }
}

/** Named UI regions that the guided plugin tutorial can spotlight. */
enum class PluginTutorialTarget {
    OPEN_PLUGINS_BUTTON,
    INSTALL_PLUGIN_BUTTON,
    DISCOVER_PLUGINS_SECTION,
    DEFAULT_PLUGINS_SECTION,
}

/** Ordered steps of the first-run guided plugin walkthrough. */
enum class PluginTutorialStep(val stepNumber: Int) {
    OPEN_PLUGINS(1),
    DISCOVER_AND_INSTALL(2),
    SELECT_DEFAULTS(3),
}

data class PluginTutorialUiState(
    val step: PluginTutorialStep? = null,
    val stepNumber: Int = 0,
    val totalSteps: Int = PluginTutorialStep.entries.size,
    val targetBounds: Rect? = null,
    val hasInstalledMetadataPlugin: Boolean = false,
) {
    val isVisible: Boolean get() = step != null
}
