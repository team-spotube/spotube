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

package org.spotube.spotube.core.window

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.rememberWindowState
import dev.nucleusframework.application.DecoratedWindow
import dev.nucleusframework.application.NucleusApplicationScope
import dev.nucleusframework.window.WindowDoubleClickAction
import dev.nucleusframework.window.windowDragArea
import org.jetbrains.compose.resources.painterResource
import org.koin.compose.koinInject
import org.spotube.spotube.SpotubeThemeHost
import org.spotube.spotube.core.shortcuts.AppShortcuts
import org.spotube.spotube.core.shortcuts.isPlainSpaceKey
import org.spotube.spotube.core.shortcuts.isTypedSpace
import org.spotube.spotube.modules.shell.mini.MiniPlayer
import org.spotube.spotube.modules.shell.mini.miniPlayerSize
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.spotube_logo

/** The small always-on-top player that stands in for the main window. Any way of closing it calls [onClose]. */
@Composable
fun NucleusApplicationScope.MiniPlayerWindow(onClose: () -> Unit) {
    val state = rememberWindowState(size = DpSize(400.dp, 148.dp))
    DecoratedWindow(
        onCloseRequest = onClose,
        state = state,
        title = "Spotube",
        icon = painterResource(Res.drawable.spotube_logo),
        resizable = false,
        maximizable = false,
        alwaysOnTop = true,
        undecorated = true,
        // Wayland doesn't let a window ask to stay on top; an X11 surface of its own can.
        forceX11 = true,
    ) {
        SpotubeThemeHost {
            val size = miniPlayerSize()
            LaunchedEffect(size) { state.size = size }

            val shortcuts: AppShortcuts = koinInject()
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
            Box(
                Modifier
                    .fillMaxSize()
                    .onShortcuts(shortcuts)
                    .focusRequester(focus)
                    .focusable(),
            ) {
                MiniPlayer(
                    onClose = onClose,
                    dragModifier = Modifier.windowDragArea(doubleClickAction = WindowDoubleClickAction.None),
                )
            }
        }
    }
}

/** The player's shortcuts only: the ones for pages and panels act on the window that is hidden. */
private fun Modifier.onShortcuts(shortcuts: AppShortcuts): Modifier =
    this
        .onPreviewKeyEvent { event ->
            when {
                event.isTypedSpace() -> shortcuts.onKeyEvent(event)

                // Swallow the key-up too, so a focused button doesn't also "click".
                event.isPlainSpaceKey() -> event.type == KeyEventType.KeyUp || shortcuts.onKeyEvent(event)

                else -> false
            }
        }.onKeyEvent { shortcuts.onKeyEvent(it, playerOnly = true) }
