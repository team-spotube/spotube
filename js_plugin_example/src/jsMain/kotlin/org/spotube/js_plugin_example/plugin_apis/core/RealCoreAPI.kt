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

package org.spotube.js_plugin_example.plugin_apis.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import org.spotube.plugin_interfaces.host_apis.PersistedStorageAPI
import org.spotube.plugin_interfaces.host_apis.WebViewAPI
import org.spotube.plugin_interfaces.plugin_apis.core.CoreAPI
import org.spotube.plugin_interfaces.plugin_apis.core.PluginUpdateInfo

class RealCoreAPI(
    private val webViewAPI: WebViewAPI,
    private val storageAPI: PersistedStorageAPI
) : CoreAPI {
    override suspend fun checkPluginUpdates(currentVersion: net.swiftzer.semver.SemVer): PluginUpdateInfo? {
        return null
    }

    override fun supportMarkdownText(currentVersion: net.swiftzer.semver.SemVer): String {
        return "Support us please!"
    }

    override val requiresAuthentication = true

    private val stateFlow = MutableStateFlow(false)
    override val loggedInFlow: StateFlow<Boolean> = stateFlow.asStateFlow()

    override suspend fun login() {
        stateFlow.value = true
    }

    override suspend fun logout() {
        stateFlow.value = false
    }

    override suspend fun configure() {
        val currentEndpoint = storageAPI.getString(CONFIG_ENDPOINT_KEY) ?: ""
        val escapedEndpoint = currentEndpoint
            .replace("&", "&amp;")
            .replace("\"", "&quot;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")

        webViewAPI.navigateToHTML(
            """
            <!DOCTYPE html>
            <html>
            <head>
                <meta charset="utf-8" />
                <meta name="viewport" content="width=device-width, initial-scale=1" />
                <title>Plugin Configuration</title>
                <style>
                    body { font-family: system-ui, sans-serif; padding: 24px; max-width: 480px; margin: 0 auto; }
                    label { display: block; margin-bottom: 8px; font-weight: 600; }
                    input { width: 100%; padding: 8px 10px; box-sizing: border-box; margin-bottom: 16px; }
                    button { padding: 8px 16px; cursor: pointer; }
                </style>
            </head>
            <body>
                <h2>Example Plugin Configuration</h2>
                <form id="config-form">
                    <label for="endpoint">API Endpoint</label>
                    <input id="endpoint" type="url" value="$escapedEndpoint" placeholder="https://api.example.com" />
                    <button type="submit">Save</button>
                </form>
                <script>
                    document.getElementById("config-form").addEventListener("submit", function(e) {
                        e.preventDefault();
                        var value = document.getElementById("endpoint").value;
                        if (typeof window.sendMessage === "function") {
                            window.sendMessage(value);
                        }
                    });
                </script>
            </body>
            </html>
            """.trimIndent()
        )

        val result = merge(
            webViewAPI.postMessagesFlow().map<String, String?> { it },
            webViewAPI.webviewClosedFlow().map<Unit, String?> { null }
        ).first()

        if (result != null) {
            storageAPI.putString(CONFIG_ENDPOINT_KEY, result)
            webViewAPI.exitWebView()
        }
    }

    private companion object {
        const val CONFIG_ENDPOINT_KEY = "config_endpoint"
    }
}