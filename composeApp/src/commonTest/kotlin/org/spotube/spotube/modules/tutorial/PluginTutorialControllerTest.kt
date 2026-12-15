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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.modules.plugin.GitHubOwner
import org.spotube.spotube.modules.plugin.GitHubRepo
import org.spotube.spotube.modules.plugin.PluginAbility
import org.spotube.spotube.modules.plugin.PluginEntry
import org.spotube.spotube.modules.plugin.PluginManagerStates
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PluginTutorialControllerTest {

    private class FakeStore(initialCompleted: Boolean = false) : PluginTutorialStore {
        private val state = MutableStateFlow(initialCompleted)
        override val isCompleted: StateFlow<Boolean> = state
        var markCompletedCalls = 0

        override suspend fun markCompleted() {
            markCompletedCalls++
            state.value = true
        }
    }

    private fun metadataPlugin() = PluginEntry(
        name = "Test Metadata",
        version = "1.0.0",
        apiVersion = "1.0.0",
        description = "Test",
        author = "Tester",
        capabilities = emptyList(),
        abilities = listOf(PluginAbility.METADATA),
        contact = "",
        repository = "",
        bugs = "",
        license = "MIT",
    )

    private fun createController(
        testScope: TestScope,
        store: FakeStore = FakeStore(),
        showOnboarding: MutableStateFlow<Boolean> = MutableStateFlow(false),
        pluginState: MutableStateFlow<PluginManagerStates> = MutableStateFlow(PluginManagerStates.Data(emptyList())),
        onNavigateToPlugins: () -> Unit = {},
    ): PluginTutorialController = PluginTutorialController(
        store = store,
        showOnboarding = showOnboarding,
        pluginState = pluginState,
        onNavigateToPlugins = onNavigateToPlugins,
        scope = testScope.backgroundScope,
    )

    @Test
    fun staysHiddenDuringOnboardingThenStartsOnHomeWhenNoPluginSelected() = runTest(UnconfinedTestDispatcher()) {
        val showOnboarding = MutableStateFlow(true)
        val controller = createController(this, showOnboarding = showOnboarding)
        controller.onRouteChanged(Routes.Welcome)
        assertNull(controller.uiState.value.step)

        showOnboarding.value = false
        controller.onRouteChanged(Routes.Home)

        assertEquals(PluginTutorialStep.OPEN_PLUGINS, controller.uiState.value.step)
        assertEquals(1, controller.uiState.value.stepNumber)
    }

    @Test
    fun neverShowsWhenAlreadyCompleted() = runTest(UnconfinedTestDispatcher()) {
        val store = FakeStore(initialCompleted = true)
        val controller = createController(this, store = store)
        controller.onRouteChanged(Routes.Home)

        assertNull(controller.uiState.value.step)
    }

    @Test
    fun marksCompletedImmediatelyWhenMetadataPluginAlreadySelected() = runTest(UnconfinedTestDispatcher()) {
        val store = FakeStore()
        val plugin = metadataPlugin()
        val pluginState = MutableStateFlow<PluginManagerStates>(
            PluginManagerStates.Data(
                plugins = listOf(plugin),
                selectedPlugins = mapOf(PluginAbility.METADATA to plugin),
            ),
        )
        val controller = createController(this, store = store, pluginState = pluginState)
        controller.onRouteChanged(Routes.Home)

        assertNull(controller.uiState.value.step)
        assertTrue(store.isCompleted.value)
        assertEquals(1, store.markCompletedCalls)
    }

    @Test
    fun fullFlowFromHomeThroughInstallToSelection() = runTest(UnconfinedTestDispatcher()) {
        val store = FakeStore()
        val pluginState = MutableStateFlow<PluginManagerStates>(PluginManagerStates.Data(emptyList()))
        var navigatedToPlugins = 0
        val controller = createController(
            this,
            store = store,
            pluginState = pluginState,
            onNavigateToPlugins = { navigatedToPlugins++ },
        )

        // Step 1: Home -> Open Plugins
        controller.onRouteChanged(Routes.Home)
        assertEquals(PluginTutorialStep.OPEN_PLUGINS, controller.uiState.value.step)

        controller.onPrimaryAction()
        assertEquals(1, navigatedToPlugins)
        controller.onRouteChanged(Routes.Plugins)
        assertEquals(PluginTutorialStep.DISCOVER_AND_INSTALL, controller.uiState.value.step)

        // Pause while install dialog is open, then resume
        controller.setPausedForDialog(true)
        assertFalse(controller.uiState.value.isVisible)
        controller.setPausedForDialog(false)
        assertEquals(PluginTutorialStep.DISCOVER_AND_INSTALL, controller.uiState.value.step)

        // Step 2 -> 3: Installing a metadata plugin advances automatically to SELECT_DEFAULTS
        val plugin = metadataPlugin()
        pluginState.value = PluginManagerStates.Data(plugins = listOf(plugin))
        assertEquals(PluginTutorialStep.SELECT_DEFAULTS, controller.uiState.value.step)

        // Selecting the metadata plugin finishes and persists completion
        pluginState.value = PluginManagerStates.Data(
            plugins = listOf(plugin),
            selectedPlugins = mapOf(PluginAbility.METADATA to plugin),
        )
        assertNull(controller.uiState.value.step)
        assertTrue(store.isCompleted.value)
    }

    @Test
    fun skipsDiscoverStepWhenMetadataPluginAlreadyInstalled() = runTest(UnconfinedTestDispatcher()) {
        val plugin = metadataPlugin()
        val pluginState = MutableStateFlow<PluginManagerStates>(
            PluginManagerStates.Data(plugins = listOf(plugin)),
        )
        val controller = createController(this, pluginState = pluginState)
        controller.onRouteChanged(Routes.Home)
        assertEquals(PluginTutorialStep.OPEN_PLUGINS, controller.uiState.value.step)

        controller.onRouteChanged(Routes.Plugins)
        assertEquals(PluginTutorialStep.SELECT_DEFAULTS, controller.uiState.value.step)
    }

    @Test
    fun resolvesDiscoverFallbackToInstallButtonWhenDiscoverSectionMissing() = runTest(UnconfinedTestDispatcher()) {
        val controller = createController(this)
        controller.onRouteChanged(Routes.Plugins)
        assertEquals(PluginTutorialStep.DISCOVER_AND_INSTALL, controller.uiState.value.step)

        val installRect = Rect(10f, 20f, 110f, 60f)
        val discoverRect = Rect(10f, 200f, 310f, 400f)

        controller.registerTarget(PluginTutorialTarget.INSTALL_PLUGIN_BUTTON, installRect)
        assertEquals(installRect, controller.uiState.value.targetBounds)

        controller.registerTarget(PluginTutorialTarget.DISCOVER_PLUGINS_SECTION, discoverRect)
        assertEquals(discoverRect, controller.uiState.value.targetBounds)

        controller.unregisterTarget(PluginTutorialTarget.DISCOVER_PLUGINS_SECTION)
        assertEquals(installRect, controller.uiState.value.targetBounds)
    }

    @Test
    fun skipCompletesAndHidesTutorial() = runTest(UnconfinedTestDispatcher()) {
        val store = FakeStore()
        val controller = createController(this, store = store)
        controller.onRouteChanged(Routes.Home)
        assertEquals(PluginTutorialStep.OPEN_PLUGINS, controller.uiState.value.step)

        controller.skip()
        assertNull(controller.uiState.value.step)
        assertTrue(store.isCompleted.value)
    }

    @OptIn(ExperimentalEncodingApi::class)
    @Test
    fun findFeaturedPluginIndexPrefersOfficialMatch() {
        val token = Base64.decode("c3BvdGlmeQ==").decodeToString()
        fun repo(id: Long, owner: String, name: String) = GitHubRepo(
            id = id,
            fullName = "$owner/$name",
            htmlUrl = "https://github.com/$owner/$name",
            owner = GitHubOwner(login = owner, avatarUrl = ""),
        )

        val repos = listOf(
            repo(1, "someone", "spotube-plugin-other"),
            repo(2, "community", "spotube-plugin-$token-alt"),
            repo(3, "KRTirtho", "spotube-plugin-$token"),
        )
        assertEquals(2, findFeaturedPluginIndex(repos))
        assertEquals(1, findFeaturedPluginIndex(repos.take(2)))
        assertEquals(-1, findFeaturedPluginIndex(repos.take(1)))
    }
}
