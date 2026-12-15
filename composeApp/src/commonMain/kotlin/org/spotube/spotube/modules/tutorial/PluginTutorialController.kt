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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.modules.plugin.PluginAbility
import org.spotube.spotube.modules.plugin.PluginManager
import org.spotube.spotube.modules.plugin.PluginManagerStates
import org.spotube.spotube.modules.welcome.WelcomeRepository

/**
 * Coordinates the first-run guided plugin tutorial after the user passes the welcome screen
 * without selecting a metadata plugin.
 *
 * Holds all step progression, route/dialog awareness, and spotlight target bounds so the UI
 * overlay stays a pure renderer.
 */
class PluginTutorialController(
    private val store: PluginTutorialStore,
    private val showOnboarding: StateFlow<Boolean>,
    private val pluginState: StateFlow<PluginManagerStates>,
    private val onNavigateToPlugins: () -> Unit,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) {
    constructor(
        store: PluginTutorialStore,
        welcomeRepository: WelcomeRepository,
        pluginManager: PluginManager,
        navigationCommands: NavigationCommands,
    ) : this(
        store = store,
        showOnboarding = welcomeRepository.shouldShowOnboarding,
        pluginState = pluginManager.state,
        onNavigateToPlugins = { navigationCommands.navigateTo(Routes.Plugins) },
    )

    private val currentRoute = MutableStateFlow<Routes?>(null)
    private val pausedForDialog = MutableStateFlow(false)
    private val targets = MutableStateFlow<Map<PluginTutorialTarget, Rect>>(emptyMap())
    private val activeStep = MutableStateFlow<PluginTutorialStep?>(null)

    init {
        scope.launch {
            combine(
                showOnboarding,
                store.isCompleted,
                pluginState,
                currentRoute,
            ) { onboarding, completed, plugins, route ->
                TransitionInput(onboarding, completed, plugins, route)
            }.collect { input ->
                reconcileStep(input)
            }
        }
    }

    val uiState: StateFlow<PluginTutorialUiState> = combine(
        activeStep,
        pausedForDialog,
        currentRoute,
        targets,
        pluginState,
    ) { step, paused, route, targetMap, plugins ->
        val visibleStep = if (paused || step == null || !stepMatchesRoute(step, route)) null else step
        val bounds = visibleStep?.let { resolveBounds(it, targetMap) }
        val hasInstalledMetadata = (plugins as? PluginManagerStates.Data)
            ?.plugins
            ?.any { PluginAbility.METADATA in it.abilities }
            ?: false
        PluginTutorialUiState(
            step = visibleStep,
            stepNumber = visibleStep?.stepNumber ?: 0,
            totalSteps = PluginTutorialStep.entries.size,
            targetBounds = bounds,
            hasInstalledMetadataPlugin = hasInstalledMetadata,
        )
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = PluginTutorialUiState(),
    )

    fun onRouteChanged(route: Routes?) {
        currentRoute.value = route
    }

    fun setPausedForDialog(paused: Boolean) {
        pausedForDialog.value = paused
    }

    fun registerTarget(target: PluginTutorialTarget, bounds: Rect) {
        if (bounds.isEmpty) return
        targets.update { current ->
            if (current[target] == bounds) current else current + (target to bounds)
        }
    }

    fun unregisterTarget(target: PluginTutorialTarget) {
        targets.update { current ->
            if (target in current) current - target else current
        }
    }

    fun onPrimaryAction() {
        when (activeStep.value) {
            PluginTutorialStep.OPEN_PLUGINS -> {
                val hasInstalled = hasInstalledMetadataPlugin()
                activeStep.value = if (hasInstalled) {
                    PluginTutorialStep.SELECT_DEFAULTS
                } else {
                    PluginTutorialStep.DISCOVER_AND_INSTALL
                }
                onNavigateToPlugins()
            }

            PluginTutorialStep.DISCOVER_AND_INSTALL -> {
                activeStep.value = PluginTutorialStep.SELECT_DEFAULTS
            }

            PluginTutorialStep.SELECT_DEFAULTS -> {
                finish()
            }

            null -> Unit
        }
    }

    fun skip() {
        finish()
    }

    fun finish() {
        activeStep.value = null
        scope.launch { store.markCompleted() }
    }

    private fun reconcileStep(input: TransitionInput) {
        if (input.onboarding || input.completed) {
            activeStep.value = null
            return
        }
        val data = input.plugins as? PluginManagerStates.Data ?: return

        // Once a metadata plugin is selected, the user is all set — permanently finish the tutorial.
        if (PluginAbility.METADATA in data.selectedPlugins) {
            finish()
            return
        }

        val hasInstalledMetadata = data.plugins.any { PluginAbility.METADATA in it.abilities }
        val current = activeStep.value

        when {
            current == null -> {
                activeStep.value = when (input.route) {
                    Routes.Plugins -> if (hasInstalledMetadata) {
                        PluginTutorialStep.SELECT_DEFAULTS
                    } else {
                        PluginTutorialStep.DISCOVER_AND_INSTALL
                    }

                    Routes.Home -> PluginTutorialStep.OPEN_PLUGINS
                    else -> null
                }
            }

            current == PluginTutorialStep.OPEN_PLUGINS && input.route == Routes.Plugins -> {
                activeStep.value = if (hasInstalledMetadata) {
                    PluginTutorialStep.SELECT_DEFAULTS
                } else {
                    PluginTutorialStep.DISCOVER_AND_INSTALL
                }
            }

            current == PluginTutorialStep.DISCOVER_AND_INSTALL && hasInstalledMetadata -> {
                activeStep.value = PluginTutorialStep.SELECT_DEFAULTS
            }

            (current == PluginTutorialStep.DISCOVER_AND_INSTALL || current == PluginTutorialStep.SELECT_DEFAULTS) &&
                input.route == Routes.Home -> {
                activeStep.value = PluginTutorialStep.OPEN_PLUGINS
            }
        }
    }

    private fun hasInstalledMetadataPlugin(): Boolean {
        val data = pluginState.value as? PluginManagerStates.Data ?: return false
        return data.plugins.any { PluginAbility.METADATA in it.abilities }
    }

    private fun stepMatchesRoute(step: PluginTutorialStep, route: Routes?): Boolean = when (step) {
        PluginTutorialStep.OPEN_PLUGINS -> route == Routes.Home
        PluginTutorialStep.DISCOVER_AND_INSTALL,
        PluginTutorialStep.SELECT_DEFAULTS -> route == Routes.Plugins
    }

    private fun resolveBounds(
        step: PluginTutorialStep,
        targetMap: Map<PluginTutorialTarget, Rect>,
    ): Rect? = when (step) {
        PluginTutorialStep.OPEN_PLUGINS -> targetMap[PluginTutorialTarget.OPEN_PLUGINS_BUTTON]
        PluginTutorialStep.DISCOVER_AND_INSTALL ->
            targetMap[PluginTutorialTarget.DISCOVER_PLUGINS_SECTION]
                ?: targetMap[PluginTutorialTarget.INSTALL_PLUGIN_BUTTON]

        PluginTutorialStep.SELECT_DEFAULTS -> targetMap[PluginTutorialTarget.DEFAULT_PLUGINS_SECTION]
    }

    private data class TransitionInput(
        val onboarding: Boolean,
        val completed: Boolean,
        val plugins: PluginManagerStates,
        val route: Routes?,
    )
}
