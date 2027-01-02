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

@file:Suppress("ktlint:standard:filename")

package org.spotube.spotube.core.webview

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import dev.nucleusframework.webview.cookie.CookieManager
import dev.nucleusframework.webview.web.WebContent
import dev.nucleusframework.webview.web.WebViewNavigator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import org.koin.core.component.KoinComponent
import org.spotube.plugin_interfaces.host_apis.Cookie
import org.spotube.plugin_interfaces.host_apis.WebViewOptions
import org.spotube.spotube.core.di.injectLogger
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes

@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
class WebViewController(
    val navigationCommands: NavigationCommands,
) : KoinComponent {
    private val logger by injectLogger<WebViewController>()
    private var cookieManager: CookieManager? = null
    private val urlFlow = MutableStateFlow("")
    private val webViewCreated = MutableSharedFlow<Unit>(replay = 1)
    var currentPluginId: String? = null
        private set

    /** What the plugin that opened the WebView asked for; the defaults when nothing is open. */
    var options: WebViewOptions = WebViewOptions()
        private set

    /**
     * Bumped every time a plugin opens the WebView. The screen hands it back to [dispose], so a
     * screen leaving late can't tear down the session of the plugin that opened it next. Compose state,
     * because every session needs a fresh screen.
     */
    var currentSession: Int by mutableIntStateOf(0)
        private set

    suspend fun getCookies(url: String): List<Cookie> {
        if (cookieManager == null) {
            logger.w { "CookieManager is not initialized. Returning empty cookie list." }
            return emptyList()
        }
        val cookies = cookieManager!!.getCookies(url)
        val cookieList = mutableListOf<Cookie>()
        cookies.forEach {
            cookieList.add(
                Cookie(
                    name = it.name,
                    value = it.value,
                    domain = it.domain ?: "",
                    path = it.path,
                    expiresAt = it.expiresDate,
                    secure = it.isSecure ?: false,
                    httpOnly = it.isHttpOnly ?: false,
                ),
            )
        }
        return cookieList
    }

    private var content: String? = null
    private var isHtmlContent: Boolean = false

    fun getContent(): String? = content

    fun getWebContent(): WebContent {
        if (content == null) throw IllegalStateException("Content is null. This should not happen as WebView should only be opened when content is set.")
        if (isHtmlContent) return WebContent.Data(data = content!!, mimeType = "text/html")
        return WebContent.Url(url = content!!, additionalHttpHeaders = options.headers)
    }

    private var webViewNavigator: WebViewNavigator? = null

    /**
     * Whether the WebView opened as [session] is still the current one. A closed WebView stays on
     * screen, and its page keeps running, until the navigation away from it is done. By then another
     * plugin may own the WebView, so everything a screen reports carries its session and is dropped
     * when that's over. Otherwise one plugin's pages and messages would reach the next plugin.
     */
    fun isOpen(session: Int): Boolean = session == currentSession && content != null

    fun emitUrlChange(
        session: Int,
        url: String,
    ) {
        if (isOpen(session)) urlFlow.value = url
    }

    fun emitWebViewCreated(session: Int) {
        if (isOpen(session)) webViewCreated.tryEmit(Unit)
    }

    /** Connects the page shown for [session], which cookie reads and scripts then use. */
    fun attach(
        session: Int,
        cookieManager: CookieManager,
        navigator: WebViewNavigator,
    ) {
        if (!isOpen(session)) return
        this.cookieManager = cookieManager
        webViewNavigator = navigator
    }

    fun closeWebview() {
        navigationCommands.pop(Routes.WebView)
        endSession()
    }

    /**
     * The WebView screen of [session] left (back button, or the plugin closed it). Ends that
     * session unless another plugin has already opened a new one.
     */
    fun dispose(session: Int) {
        if (session == currentSession) endSession()
    }

    /**
     * Forgets everything about the open WebView, including the replayed URL, "created" and message
     * events and who owns it, so none of it reaches the next plugin that opens the WebView.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun endSession() {
        val closedPluginId = currentPluginId
        cookieManager = null
        content = null
        isHtmlContent = false
        webViewNavigator = null
        currentPluginId = null
        options = WebViewOptions()
        urlFlow.value = ""
        webViewCreated.resetReplayCache()
        _postMessagesFlow.resetReplayCache()
        if (closedPluginId != null) {
            _webviewClosedFlow.tryEmit(closedPluginId)
        }
    }

    fun navigateTo(
        url: String,
        pluginId: String,
        options: WebViewOptions = WebViewOptions(),
    ) {
        if (this.content != null) {
            throw IllegalStateException("WebView is already open. Please close the current WebView before navigating to a new URL.")
        }
        this.currentSession++
        this.currentPluginId = pluginId
        this.options = options
        this.content = url
        this.isHtmlContent = false
        navigationCommands.navigateTo(Routes.WebView)
    }

    fun navigateToHTML(
        html: String,
        pluginId: String,
        options: WebViewOptions = WebViewOptions(),
    ) {
        if (this.content != null) {
            throw IllegalStateException("WebView is already open. Please close the current WebView before navigating to a new URL.")
        }
        this.currentSession++
        this.currentPluginId = pluginId
        this.options = options
        this.content = html
        this.isHtmlContent = true
        navigationCommands.navigateTo(Routes.WebView)
    }

    suspend fun evaluateJavascript(jsCode: String): String? {
        if (webViewNavigator == null) {
            throw IllegalStateException("WebView is not initialized. Cannot evaluate JavaScript.")
        }
        val completer = CompletableDeferred<String?>()
        try {
            webViewNavigator?.evaluateJavaScript(jsCode) { result ->
                completer.complete(result)
            }
        } catch (e: Exception) {
            completer.completeExceptionally(e)
            throw e
        }
        return completer.await()
    }

    suspend fun clearData(pluginId: String? = null) {
        cookieManager?.removeAllCookies()
        val targetPluginId = pluginId ?: currentPluginId
        platformClearWebviewData(targetPluginId)
        endSession()
    }

    val urlChangedFlow = urlFlow.asStateFlow()
    val webviewCreatedFlow = webViewCreated.asSharedFlow()
    private val _webviewClosedFlow = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val webviewClosedFlow = _webviewClosedFlow.asSharedFlow()
    private val _postMessagesFlow = MutableSharedFlow<String>(replay = 1)

    fun emitPostMessage(
        session: Int,
        message: String,
    ) {
        if (isOpen(session)) _postMessagesFlow.tryEmit(message)
    }

    val postMessagesFlow = _postMessagesFlow.asSharedFlow()
}
