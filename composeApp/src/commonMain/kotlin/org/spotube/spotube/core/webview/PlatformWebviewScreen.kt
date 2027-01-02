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

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.composeunstyled.Text
import compose.icons.FeatherIcons
import compose.icons.feathericons.ChevronLeft
import compose.icons.feathericons.ChevronRight
import compose.icons.feathericons.X
import dev.nucleusframework.webview.jsbridge.IJsMessageHandler
import dev.nucleusframework.webview.jsbridge.JsMessage
import dev.nucleusframework.webview.jsbridge.rememberWebViewJsBridge
import dev.nucleusframework.webview.web.LoadingState
import dev.nucleusframework.webview.web.WebView
import dev.nucleusframework.webview.web.WebViewNavigator
import dev.nucleusframework.webview.web.WebViewState
import dev.nucleusframework.webview.web.rememberWebViewNavigator
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.spotube.core.ui.component.ApplicationMainBar
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.AppTheme
import spotube.composeapp.generated.resources.*

class PostMessageHandler(
    private val onMessageReceived: (String) -> Unit = {},
) : IJsMessageHandler {
    override fun methodName(): String {
        return "sendMessage"
    }

    override fun handle(
        message: JsMessage,
        navigator: WebViewNavigator?,
        callback: (String) -> Unit,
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

    // All fixed when the screen opens. Reading them from the controller again would load the page of
    // the next plugin to open the WebView in this one's, with its data directory and User-Agent.
    val session = remember { webViewController.currentSession }
    val pluginId = remember { webViewController.currentPluginId }
    val options = remember { webViewController.options }
    val state =
        remember { WebViewState(webViewController.getWebContent()) }.apply {
            platformWebviewConfig(this, pluginId, options)
        }

    val navigator = rememberWebViewNavigator()
    val webViewBridge = rememberWebViewJsBridge(navigator)

    val bridgeBootstrapScript =
        remember {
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
                webViewController.emitUrlChange(session, url)
                navigator.evaluateJavaScript(bridgeBootstrapScript)
                webViewController.emitWebViewCreated(session)
            } else if (loadingState is LoadingState.Finished) {
                // HTML data pages (e.g. Last.fm login form on Linux WebKitGTK) may leave
                // lastLoadedUrl null/unchanged; still bootstrap the JS bridge on finish (#3236).
                navigator.evaluateJavaScript(bridgeBootstrapScript)
                webViewController.emitWebViewCreated(session)
            }
        }
    }

    LaunchedEffect(state.cookieManager, navigator) {
        webViewController.attach(session, state.cookieManager, navigator)
    }

    LaunchedEffect(webViewBridge) {
        webViewBridge.register(
            PostMessageHandler { message ->
                webViewController.emitPostMessage(session, message)
            },
        )
    }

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
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Start,
                        modifier = Modifier.height(56.dp),
                    ) {
                        MillenniumIconButton(
                            onClick = {
                                navigator.navigateBack()
                            },
                            enabled = navigator.canGoBack,
                            style = MillenniumIconButtonStyle.Quiet,
                        ) {
                            AppIcon(
                                FeatherIcons.ChevronLeft,
                                contentDescription = stringResource(Res.string.webview_go_back),
                            )
                        }
                        MillenniumIconButton(
                            onClick = {
                                navigator.navigateForward()
                            },
                            enabled = navigator.canGoForward,
                            style = MillenniumIconButtonStyle.Quiet,
                        ) {
                            AppIcon(
                                FeatherIcons.ChevronRight,
                                contentDescription = stringResource(Res.string.webview_go_forward),
                            )
                        }
                    }
                    Box(
                        modifier =
                            Modifier
                                .weight(1f)
                                .height(36.dp)
                                .padding(horizontal = 4.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .background(AppTheme.colors.surfaceVariant.copy(alpha = 0.5f))
                                .border(
                                    BorderStroke(1.dp, Color.Gray.copy(alpha = 0.5f)),
                                    RoundedCornerShape(18.dp),
                                ),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        BasicTextField(
                            value = state.lastLoadedUrl ?: "",
                            onValueChange = {}, // Read-only
                            readOnly = true,
                            singleLine = true,
                            textStyle =
                                AppTheme.typography.bodyMedium.copy(
                                    color = AppTheme.colors.onSurface,
                                    textAlign = TextAlign.Start,
                                ),
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp)
                                    .wrapContentHeight(Alignment.CenterVertically),
                        )
                    }
                }
            },
        )
        Box(modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
            WebView(
                state = state,
                modifier = Modifier.fillMaxSize(),
                navigator = navigator,
                webViewJsBridge = webViewBridge,
                onCreated = { webView ->
                    navigator.evaluateJavaScript(bridgeBootstrapScript)
                },
            )
        }
    }
}
