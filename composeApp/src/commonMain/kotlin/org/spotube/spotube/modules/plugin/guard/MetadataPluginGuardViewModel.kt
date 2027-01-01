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

package org.spotube.spotube.modules.plugin.guard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import okio.Path
import org.koin.core.component.KoinComponent
import org.spotube.spotube.core.di.injectLogger
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.modules.library.LibraryState
import org.spotube.spotube.modules.library.LibraryTab
import org.spotube.spotube.modules.plugin.GitHubPluginRepository
import org.spotube.spotube.modules.plugin.GitHubRepo
import org.spotube.spotube.modules.plugin.PluginAbility
import org.spotube.spotube.modules.plugin.PluginEntry
import org.spotube.spotube.modules.plugin.PluginManager
import org.spotube.spotube.modules.plugin.PluginManagerStates
import org.spotube.spotube.modules.plugin.bundledPlugin

sealed interface MetadataPluginGuardState {
    data object Loading : MetadataPluginGuardState
    data object Available : MetadataPluginGuardState

    /** No metadata plugin is selected. [hasInstalledPlugins] tells whether the user only needs
     * to pick one (true) or has to install one first (false). */
    data class Missing(val hasInstalledPlugins: Boolean) : MetadataPluginGuardState
}

/** Music accounts the first-run screen can set up in one tap, matched to a plugin repository by name. */
enum class QuickLoginService(val repoNames: List<String>) {
    Spotify(listOf("spotify")),
    YouTubeMusic(listOf("youtube-music", "youtube_music", "ytmusic"))
}

/** A [service] that can be set up in one tap; [repo] is null for the plugin bundled with the app. */
data class QuickLoginOption(val service: QuickLoginService, val repo: GitHubRepo?)

data class QuickLoginState(
    /** Empty when discovery has none of the services (or can't be reached): the screen stays as it was. */
    val options: List<QuickLoginOption> = emptyList(),
    val isBusy: Boolean = false,
    val hasError: Boolean = false,
    /** The permission review for the plugin the user just asked for; null when nothing is waiting. */
    val pending: PluginManager.PendingPlugin? = null,
    val pendingLogoPath: Path? = null,
    val isConfirming: Boolean = false)

private data class QuickProgress(
    val isBusy: Boolean = false,
    val hasError: Boolean = false,
    /** True from the tap until the review is answered; only then does the review show on this screen. */
    val reviewing: Boolean = false,
    val isConfirming: Boolean = false)

/**
 * First-run help: offers one-tap "Log in with Spotify / YouTube Music". A tap downloads that plugin,
 * asks the user to review its permissions (never skipped), then installs it, selects it as the
 * metadata source and starts its login.
 */
class MetadataPluginGuardViewModel(
    private val pluginManager: PluginManager,
    private val navigationCommands: NavigationCommands,
    private val libraryState: LibraryState,
    private val gitHub: GitHubPluginRepository
) : ViewModel(), KoinComponent {
    private val logger by injectLogger<MetadataPluginGuardViewModel>()

    private fun mapState(state: PluginManagerStates): MetadataPluginGuardState = when (state) {
        is PluginManagerStates.Loading -> MetadataPluginGuardState.Loading
        is PluginManagerStates.Data ->
            if (PluginAbility.METADATA in state.selectedPlugins) {
                MetadataPluginGuardState.Available
            } else {
                MetadataPluginGuardState.Missing(
                    hasInstalledPlugins = state.plugins.any { PluginAbility.METADATA in it.abilities })
            }
    }

    val uiState: StateFlow<MetadataPluginGuardState> = pluginManager.state
        .map(::mapState)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = mapState(pluginManager.state.value))

    private val options = MutableStateFlow<List<QuickLoginOption>>(emptyList())
    private val progress = MutableStateFlow(QuickProgress())

    val quickLogin: StateFlow<QuickLoginState> = combine(options, progress, pluginManager.pendingPlugin, pluginManager.state) { found, p, pending, manager ->
        val review = pending?.takeIf { p.reviewing }
        QuickLoginState(
            options = withBundledOption(found, hasBundled = manager.bundledPlugin != null),
            isBusy = p.isBusy,
            hasError = p.hasError,
            pending = review,
            pendingLogoPath = review?.let { it.previewLogoPath ?: pluginManager.logoPathFor(it.entry.id) },
            isConfirming = p.isConfirming)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), QuickLoginState())

    init {
        viewModelScope.launch {
            options.value = try {
                val repos = gitHub.searchSpotubePlugins(perPage = 50).items
                QuickLoginService.entries.mapNotNull { service ->
                    repos.firstOrNull { repo ->
                        val name = repo.fullName.substringAfterLast('/').lowercase()
                        service.repoNames.any { it in name }
                    }?.let { QuickLoginOption(service, it) }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                logger.w { "Plugin discovery for first-run login failed: ${e.message}" }
                emptyList()
            }
        }
    }

    private fun installedFor(repo: GitHubRepo): PluginEntry? =
        (pluginManager.state.value as? PluginManagerStates.Data)?.plugins?.firstOrNull { it.repository == repo.htmlUrl }

    fun quickLogin(option: QuickLoginOption) {
        if (progress.value.isBusy || progress.value.isConfirming) return
        val repo = option.repo
        if (repo == null) {
            pluginManager.state.value.bundledPlugin?.let(::selectAndLogin)
            return
        }
        installedFor(repo)?.let { return selectAndLogin(it) }
        progress.value = QuickProgress(isBusy = true)
        viewModelScope.launch {
            try {
                val (owner, name) = repo.fullName.split("/")
                val url = gitHub.getReleases(owner, name)
                    .filter { !it.draft && !it.prerelease }
                    .firstNotNullOfOrNull { release -> release.assets.firstOrNull { it.name.endsWith(".smplug") } }
                    ?.browserDownloadUrl
                    ?: error("${repo.fullName} has no .smplug release")
                pluginManager.addPluginFromURL(url)
                progress.value = QuickProgress(reviewing = true)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                logger.e(e) { "First-run plugin download failed" }
                progress.value = QuickProgress(hasError = true)
            }
        }
    }

    fun confirmInstall() {
        val pending = pluginManager.pendingPlugin.value ?: return
        if (progress.value.isConfirming) return
        val job = pluginManager.confirmInstall() ?: return
        progress.update { it.copy(isConfirming = true) }
        viewModelScope.launch {
            try {
                job.join()
            } finally {
                progress.value = QuickProgress()
            }
            (pluginManager.state.value as? PluginManagerStates.Data)?.plugins
                ?.firstOrNull { it.id == pending.entry.id }
                ?.let(::selectAndLogin)
        }
    }

    fun dismissInstall() {
        progress.value = QuickProgress()
        pluginManager.dismissInstall()
    }

    /** Makes [entry] the metadata source and starts its login (in the manager's scope, so it outlives this screen). */
    private fun selectAndLogin(entry: PluginEntry) {
        if (PluginAbility.METADATA in entry.abilities) pluginManager.setSelectedPlugin(PluginAbility.METADATA, entry)
        pluginManager.launchTask {
            runCatching {
                // Log in on the running selected service, the one the app watches. A temporary copy
                // would log in but leave the app's own copy "signed out" and the page open.
                val service = withTimeout(SERVICE_WAIT_MS) {
                    pluginManager.selectedMetadataPlugin.first { it?.pluginId == entry.id }
                } ?: error("Selected plugin did not start")
                service.use { coreAPI.login() }
            }.onFailure { if (it is CancellationException) throw it; logger.e(it) { "First-run login failed" } }
        }
    }

    fun openPlugins() {
        navigationCommands.navigateTo(Routes.Plugins)
    }

    /** Local tracks are a plugin-free player, so offer them as the way forward. */
    fun openLocalTracks() {
        libraryState.onTabSelected(LibraryTab.LocalTracks)
        navigationCommands.navigateTo(Routes.Library)
    }
}

private const val SERVICE_WAIT_MS = 20_000L

/** The bundled plugin replaces whatever discovery found for YouTube Music, and needs no network. */
internal fun withBundledOption(found: List<QuickLoginOption>, hasBundled: Boolean): List<QuickLoginOption> {
    if (!hasBundled) return found
    return QuickLoginService.entries.mapNotNull { service ->
        if (service == QuickLoginService.YouTubeMusic) {
            QuickLoginOption(service, repo = null)
        } else {
            found.firstOrNull { it.service == service }
        }
    }
}
