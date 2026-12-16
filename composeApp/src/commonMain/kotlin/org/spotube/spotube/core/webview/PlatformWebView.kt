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

package org.spotube.spotube.core.webview

import dev.nucleusframework.webview.web.WebContent
import dev.nucleusframework.webview.web.WebViewNavigator
import dev.nucleusframework.webview.cookie.CookieManager
import org.spotube.plugin_interfaces.host_apis.Cookie
import org.spotube.spotube.core.di.injectLogger
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import org.koin.core.component.KoinComponent
import kotlin.time.Duration.Companion.seconds

@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
class WebViewController(val navigationCommands: NavigationCommands): KoinComponent {
    private val logger by injectLogger<WebViewController>()
    private var cookieManager: CookieManager? = null
    private val urlFlow = MutableStateFlow("")
    private val webViewCreated = MutableSharedFlow<Unit>(replay = 1)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** Set by [navigateTo] for pages (a feedback form) that close themselves once a URL containing it loads. */
    private var completionUrlMarker: String? = null
    private var closeJob: Job? = null
    private val _closeCountdown = MutableStateFlow<Int?>(null)

    /** Plugin pages show their address; the feedback form (a page that closes itself) keeps it out of sight. */
    val showsAddress: Boolean get() = completionUrlMarker == null

    /** Seconds until the page closes by itself, or null while no countdown runs. */
    val closeCountdown = _closeCountdown.asStateFlow()
    var currentPluginId: String? = null
        private set

    /**
     * Bumped every time a plugin opens the WebView. The screen hands it back to [dispose], so a
     * screen leaving late can't tear down the session of the plugin that opened it next.
     */
    var currentSession: Int = 0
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
                    httpOnly = it.isHttpOnly ?: false
                )
            )
        }
        return cookieList
    }

    private var content: String? = null
    private var isHtmlContent: Boolean = false
    fun getContent(): String? = content
    fun getWebContent(additionalHttpHeaders: Map<String, String> = emptyMap()): WebContent {
        if (content == null) throw IllegalStateException("Content is null. This should not happen as WebView should only be opened when content is set.")
        if (isHtmlContent) return WebContent.Data(data = content!!, mimeType = "text/html")
        return WebContent.Url(url = content!!, additionalHttpHeaders = additionalHttpHeaders)
    }

    var webViewNavigator: WebViewNavigator? = null

    fun emitUrlChange(url: String) {
        urlFlow.value = url
        val marker = completionUrlMarker ?: return
        if (!url.contains(marker)) {
            cancelCloseCountdown()
        } else if (closeJob?.isActive != true) {
            closeJob = scope.launch {
                for (seconds in AUTO_CLOSE_SECONDS downTo 1) {
                    _closeCountdown.value = seconds
                    delay(1.seconds)
                }
                closeWebview()
            }
        }
    }

    private fun cancelCloseCountdown() {
        closeJob?.cancel()
        closeJob = null
        _closeCountdown.value = null
    }

    fun emitWebViewCreated() {
        webViewCreated.tryEmit(Unit)
    }

    fun setCookieManager(cookieManager: CookieManager) {
        this.cookieManager = cookieManager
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
        cancelCloseCountdown()
        completionUrlMarker = null
        cookieManager = null
        content = null
        isHtmlContent = false
        webViewNavigator = null
        currentPluginId = null
        urlFlow.value = ""
        webViewCreated.resetReplayCache()
        _postMessagesFlow.resetReplayCache()
        if (closedPluginId != null) {
            _webviewClosedFlow.tryEmit(closedPluginId)
        }
    }

    fun navigateTo(url: String, pluginId: String, completionUrlMarker: String? = null) {
        if (this.content != null) {
            throw IllegalStateException("WebView is already open. Please close the current WebView before navigating to a new URL.")
        }
        this.currentSession++
        this.currentPluginId = pluginId
        this.content = url
        this.isHtmlContent = false
        this.completionUrlMarker = completionUrlMarker
        navigationCommands.navigateTo(Routes.WebView)
    }

    fun navigateToHTML(html: String, pluginId: String) {
        if (this.content != null) {
            throw IllegalStateException("WebView is already open. Please close the current WebView before navigating to a new URL.")
        }
        this.currentSession++
        this.currentPluginId = pluginId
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
        cookieManager = null
        content = null
        isHtmlContent = false
        webViewNavigator = null
        currentPluginId = null
    }

    val urlChangedFlow = urlFlow.asStateFlow()
    val webviewCreatedFlow = webViewCreated.asSharedFlow()
    private val _webviewClosedFlow = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val webviewClosedFlow = _webviewClosedFlow.asSharedFlow()
    private val _postMessagesFlow = MutableSharedFlow<String>(replay = 1)
    fun emitPostMessage(message: String) {
        _postMessagesFlow.tryEmit(message)
    }

    val postMessagesFlow = _postMessagesFlow.asSharedFlow()
}

private const val AUTO_CLOSE_SECONDS = 10
