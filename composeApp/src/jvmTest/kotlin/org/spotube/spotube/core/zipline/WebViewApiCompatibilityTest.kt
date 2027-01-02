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

package org.spotube.spotube.core.zipline

import app.cash.zipline.EngineApi
import app.cash.zipline.Zipline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import okio.ByteString.Companion.encodeUtf8
import org.spotube.plugin_interfaces.host_apis.Cookie
import org.spotube.plugin_interfaces.host_apis.WebViewAPI
import org.spotube.plugin_interfaces.host_apis.WebViewOptions
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Makes the calls already built plugins make, byte for byte. A failure here means those plugins break:
 * fix the API, not the test.
 */
class WebViewApiCompatibilityTest {
    private val opened = mutableListOf<Pair<String, WebViewOptions?>>()

    private val api =
        object : WebViewAPI {
            override fun navigateTo(url: String) {
                opened += url to null
            }

            override fun navigateTo(
                url: String,
                options: WebViewOptions,
            ) {
                opened += url to options
            }

            override fun navigateToHTML(html: String) {
                opened += html to null
            }

            override fun navigateToHTML(
                html: String,
                options: WebViewOptions,
            ) {
                opened += html to options
            }

            override suspend fun getCookies(url: String): List<Cookie> = emptyList()

            override suspend fun evaluateJavaScript(script: String): String? = null

            override fun urlChangeFlow(): Flow<String> = emptyFlow()

            override fun webviewCreatedFlow(): Flow<Unit> = emptyFlow()

            override fun postMessagesFlow(): Flow<String> = emptyFlow()

            override fun webviewClosedFlow(): Flow<Unit> = emptyFlow()

            override fun exitWebView() = Unit
        }

    @OptIn(EngineApi::class)
    private fun call(
        signature: String,
        args: String,
    ): String {
        val function =
            signature
                .encodeUtf8()
                .sha256()
                .base64()
                .take(8)
        return Zipline.create(Dispatchers.Unconfined).use { zipline ->
            zipline.bind<WebViewAPI>("webview", api)
            zipline.quickJs
                .evaluate(
                    """
                    app_cash_zipline_outboundChannel.call(JSON.stringify(
                      {service: "webview", function: "$function", args: [$args]}));
                    """.trimIndent(),
                ).toString()
        }
    }

    @Test
    fun pluginsBuiltBeforeOptionsKeepWorking() {
        call("fun navigateTo(kotlin.String): kotlin.Unit", "'https://a.example'")
        call("fun navigateToHTML(kotlin.String): kotlin.Unit", "'<p>'")
        assertEquals(listOf<Pair<String, WebViewOptions?>>("https://a.example" to null, "<p>" to null), opened)
    }

    @Test
    fun optionsMayLackFieldsOrHaveNewerOnes() {
        call("fun navigateTo(kotlin.String, $OPTIONS): kotlin.Unit", "'https://a.example', {userAgent: 'UA'}")
        call("fun navigateToHTML(kotlin.String, $OPTIONS): kotlin.Unit", "'<p>', {supportZoom: true, addedLater: {a: 1}}")
        assertEquals(
            listOf<Pair<String, WebViewOptions?>>(
                "https://a.example" to WebViewOptions(userAgent = "UA"),
                "<p>" to WebViewOptions(supportZoom = true),
            ),
            opened,
        )
    }

    private companion object {
        const val OPTIONS = "org.spotube.plugin_interfaces.host_apis.WebViewOptions"
    }
}
