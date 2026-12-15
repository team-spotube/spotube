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


import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds

import org.spotube.spotube.core.ui.theming.AppTheme

import com.composeunstyled.Text
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import compose.icons.FeatherIcons
import compose.icons.feathericons.ChevronLeft
import compose.icons.feathericons.ChevronRight
import compose.icons.feathericons.X
import org.spotube.spotube.core.tools.user_agents.UserAgents
import org.spotube.spotube.core.ui.component.ApplicationMainBar
import dev.nucleusframework.webview.jsbridge.IJsMessageHandler
import dev.nucleusframework.webview.jsbridge.JsMessage
import dev.nucleusframework.webview.jsbridge.rememberWebViewJsBridge
import dev.nucleusframework.webview.web.LoadingState
import dev.nucleusframework.webview.web.WebView
import dev.nucleusframework.webview.web.WebViewNavigator
import dev.nucleusframework.webview.web.WebViewState
import dev.nucleusframework.webview.web.rememberWebViewNavigator
import org.jetbrains.compose.resources.stringResource
import spotube.composeapp.generated.resources.*

class PostMessageHandler(
    private val onMessageReceived: (String) -> Unit = {}
) : IJsMessageHandler {
    override fun methodName(): String {
        return "sendMessage"
    }

    override fun handle(
        message: JsMessage, navigator: WebViewNavigator?, callback: (String) -> Unit
    ) {
        onMessageReceived(message.params)
        callback(message.params)
    }
}

@Composable
fun PlatformWebViewScreen(webViewController: WebViewController) {
    if (webViewController.getContent() == null) {
        // This should never happen, but just in case
        Text(stringResource(Res.string.webview_no_url))
        return
    }

    val state = remember {
        WebViewState(
            webViewController.getWebContent(
                additionalHttpHeaders = mapOf(
                    "User-Agent" to UserAgents.random()
                )
            )
        )
    }.apply {
        this.content = webViewController.getWebContent()
        platformWebviewConfig(this, webViewController.currentPluginId)
    }

    val navigator = rememberWebViewNavigator()
    val webViewBridge = rememberWebViewJsBridge(navigator)

    val bridgeBootstrapScript = remember {
        """
        (function() {
            function initBridge(attemptsLeft) {
                if (typeof window.kmpJsBridge === "undefined") {
                    if (attemptsLeft > 0) {
                        setTimeout(function() { initBridge(attemptsLeft - 1); }, 100);
                    }
                    return;
                }
                if (typeof window.sendMessage !== "function") {
                    window.sendMessage = function(message) {
                        if (typeof message !== "string") {
                            throw new TypeError("[window.sendMessage] Message must be a string");
                        }
                        window.kmpJsBridge.callNative("sendMessage", message);
                    };
                }
                if (!window.bridgeReady) {
                    const event = new CustomEvent("onBridgeReady");
                    window.dispatchEvent(event);
                    window.bridgeReady = true;
                }
            }
            initBridge(30);
        })();
        """.trimIndent()
    }

    LaunchedEffect(state) {
        var lastEmittedUrl: String? = null
        snapshotFlow { state.loadingState to state.lastLoadedUrl }.collect { (loadingState, url) ->
            if (url != null && url != lastEmittedUrl) {
                lastEmittedUrl = url
                webViewController.emitUrlChange(url)
                navigator.evaluateJavaScript(bridgeBootstrapScript)
                webViewController.emitWebViewCreated()
            } else if (loadingState is LoadingState.Finished) {
                // HTML data pages (e.g. Last.fm login form on Linux WebKitGTK) may leave
                // lastLoadedUrl null/unchanged; still bootstrap the JS bridge on finish (#3236).
                navigator.evaluateJavaScript(bridgeBootstrapScript)
                webViewController.emitWebViewCreated()
            }
        }
    }

    LaunchedEffect(state.cookieManager, navigator) {
        webViewController.setCookieManager(cookieManager = state.cookieManager)
        webViewController.webViewNavigator = navigator
    }

    LaunchedEffect(webViewBridge) {
        webViewBridge.register(PostMessageHandler { message ->
            webViewController.emitPostMessage(message)
        })
    }

    val session = remember { webViewController.currentSession }
    DisposableEffect(Unit) {
        onDispose {
            webViewController.dispose(session)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        ApplicationMainBar(
                title = {
                    Row(
                        modifier = Modifier.fillMaxWidth().height(56.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Start,
                            modifier = Modifier.height(56.dp)
                        ) {
                            MillenniumIconButton(
                                onClick = {
                                    navigator.navigateBack()
                                },
                                enabled = navigator.canGoBack,
                                style = MillenniumIconButtonStyle.Quiet
                            ) {
                                AppIcon(
                                    FeatherIcons.ChevronLeft,
                                    contentDescription = stringResource(Res.string.webview_go_back)
                                )
                            }
                            MillenniumIconButton(
                                onClick = {
                                    navigator.navigateForward()
                                },
                                enabled = navigator.canGoForward,
                                style = MillenniumIconButtonStyle.Quiet
                            ) {
                                AppIcon(
                                    FeatherIcons.ChevronRight,
                                    contentDescription = stringResource(Res.string.webview_go_forward)
                                )
                            }
                        }
                        if (webViewController.showsAddress) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(36.dp)
                                    .padding(horizontal = 4.dp)
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(AppTheme.colors.surfaceVariant.copy(alpha = 0.5f))
                                    .border(
                                        BorderStroke(1.dp, Color.Gray.copy(alpha = 0.5f)),
                                        RoundedCornerShape(18.dp)),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                BasicTextField(
                                    value = state.lastLoadedUrl ?: "",
                                    onValueChange = {}, // Read-only
                                    readOnly = true,
                                    singleLine = true,
                                    textStyle = AppTheme.typography.bodyMedium.copy(
                                        color = AppTheme.colors.onSurface,
                                        textAlign = TextAlign.Start
                                    ),
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)
                                        .wrapContentHeight(Alignment.CenterVertically)
                                )
                            }
                        } else {
                            Text(
                                text = stringResource(Res.string.settings_support_feedback_title),
                                color = AppTheme.colors.onSurface,
                                modifier = Modifier.weight(1f).padding(horizontal = 12.dp)
                            )
                        }
                    }
                }
        )
        // Keeps the page clear of the gesture bar, the keyboard and a notch in landscape; the top bar owns the status bar.
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                .clipToBounds()
        ) {
            WebView(
                state = state,
                modifier = Modifier.fillMaxSize(),
                navigator = navigator,
                webViewJsBridge = webViewBridge,
                onCreated = { webView ->
                    navigator.evaluateJavaScript(bridgeBootstrapScript)
                })
            // Shown while a form page that closes itself (feedback form) counts down after a submit.
            val closeCountdown by webViewController.closeCountdown.collectAsState()
            CloseCountdownBanner(closeCountdown, Modifier.align(Alignment.TopEnd))
        }
    }
}

/** Slides in while a self-closing page (the feedback form) counts down after a submit. */
@Composable
private fun CloseCountdownBanner(seconds: Int?, modifier: Modifier) {
    AnimatedVisibility(
        visible = seconds != null,
        modifier = modifier.padding(top = 10.dp),
        enter = slideInHorizontally { it },
        exit = slideOutHorizontally { it }
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(topStart = 6.dp, bottomStart = 6.dp))
                .background(AppTheme.colors.primary)
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Text(
                text = stringResource(Res.string.webview_form_closing_countdown, seconds ?: 0),
                color = AppTheme.colors.onPrimary
            )
        }
    }
}
