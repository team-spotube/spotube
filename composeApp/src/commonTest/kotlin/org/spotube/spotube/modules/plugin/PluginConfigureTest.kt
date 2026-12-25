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

package org.spotube.spotube.modules.plugin

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.webview.WebViewController
import org.spotube.spotube.core.zipline.host_apis.RealWebViewAPI
import org.spotube.spotube.core.zipline.permissions.CookieDomainPolicy
import org.spotube.spotube.core.zipline.permissions.PublicSuffixList
import org.spotube.spotube.core.zipline.plugin_apis.common.RealCoreAPI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PluginConfigureTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun pluginJson(extra: String = ""): String =
        """
        {
          "name": "Configurable Plugin",
          "version": "1.0.0",
          "apiVersion": "0.3.0",
          "description": "A test plugin",
          "author": "Tester",
          "capabilities": ["webview", "persistent_storage"],
          "abilities": ["metadata"],
          "contact": "",
          "repository": "",
          "bugs": "",
          "license": "MIT"$extra
        }
        """.trimIndent()

    @Test
    fun pluginEntryConfigurableDefaultsToFalse() {
        val entry = json.decodeFromString<PluginEntry>(pluginJson())
        assertFalse(entry.configurable)
    }

    @Test
    fun pluginEntryConfigurableDecodesTrue() {
        val entry = json.decodeFromString<PluginEntry>(pluginJson(extra = """, "configurable": true"""))
        assertTrue(entry.configurable)
    }

    @Test
    fun builtInPluginsAreNotConfigurable() {
        BUILT_IN_PLUGINS.forEach { plugin ->
            assertFalse(plugin.configurable, "${plugin.name} should not be configurable")
        }
    }

    @Test
    fun defaultCoreApiConfigureIsNoOp() = runTest {
        val coreApi = RealCoreAPI()
        coreApi.configure()
    }

    @Test
    fun webviewClosedFlowEmitsOnlyForOwningPlugin() = runTest {
        val controller = WebViewController(NavigationCommands())
        val policy = { CookieDomainPolicy(emptyList(), PublicSuffixList.TopLevelOnly) }
        val ownerApi = RealWebViewAPI(this, controller, pluginId = "plugin-a", cookiePolicy = policy)
        val otherApi = RealWebViewAPI(this, controller, pluginId = "plugin-b", cookiePolicy = policy)

        var otherClosed = false
        val otherJob = async(start = CoroutineStart.UNDISPATCHED) {
            otherApi.webviewClosedFlow().first()
            otherClosed = true
        }
        val ownerClosed = async(start = CoroutineStart.UNDISPATCHED) {
            ownerApi.webviewClosedFlow().first()
            true
        }

        controller.navigateToHTML("<html></html>", pluginId = "plugin-a")
        val session = controller.currentSession
        controller.dispose(session)

        assertTrue(ownerClosed.await())
        assertFalse(otherClosed)
        assertEquals(null, controller.currentPluginId)
        otherJob.cancel()
    }
}
