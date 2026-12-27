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

package org.spotube.spotube.modules.shell.desktop

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import org.spotube.millennium.composables.MillenniumSeparator
import org.spotube.spotube.core.ui.component.LocalWindowControlsPlacement
import org.spotube.spotube.core.ui.component.WindowControlButtons
import org.spotube.spotube.core.ui.component.WindowControlsPlacement
import org.spotube.spotube.core.ui.misc.LocalReducedMotion
import org.spotube.spotube.core.ui.theming.appBackground
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.DesktopSlots

/**
 * Sidebar, page and side panel over the player bar. Now Playing covers the page and the panel but never the
 * bar, so the artwork that opened it can close it.
 */
@Composable
internal fun DesktopShellScaffold(
    state: DesktopShellUiState,
    shell: DesktopShellState,
    /** The open page; going to another one closes what floats over it. */
    route: Any?,
    sidebar: @Composable () -> Unit,
    player: @Composable () -> Unit,
    nowPlaying: @Composable () -> Unit,
    panel: @Composable (SidePanelTab) -> Unit,
    windowControls: @Composable (Modifier) -> Unit = { WindowControlButtons(it) },
    page: @Composable () -> Unit,
) {
    var lastRoute by remember { mutableStateOf(route) }
    LaunchedEffect(route) {
        if (route != lastRoute) shell.onNavigated()
        lastRoute = route
    }

    Column(Modifier.fillMaxSize().appBackground()) {
        Row(Modifier.weight(1f)) {
            sidebar()
            MillenniumSeparator(modifier = Modifier.fillMaxHeight(), vertical = true)
            Box(Modifier.weight(1f).fillMaxHeight()) {
                PageArea(state, shell, nowPlaying, panel, page)
                // Drawn once and last, so they keep their place in the window's corner whatever opens under them.
                windowControls(Modifier.align(Alignment.TopEnd))
            }
        }
        Box(Modifier.fillMaxWidth()) { player() }
    }
}

/** The page with the side panel next to or over it, and Now Playing over both. */
@Composable
private fun PageArea(
    state: DesktopShellUiState,
    shell: DesktopShellState,
    nowPlaying: @Composable () -> Unit,
    panel: @Composable (SidePanelTab) -> Unit,
    page: @Composable () -> Unit,
) {
    val theme = AppComponents.slot(DesktopSlots.SidePanelRoot)[AppState.Default]
    val reducedMotion = LocalReducedMotion.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val metrics = sidePanelMetrics(maxWidth, state.layout.panelWidthDp?.dp, theme)
        LaunchedEffect(metrics.docked) { shell.onLayoutChanged(active = true, docked = metrics.docked) }

        val sidePanel: @Composable (Modifier) -> Unit = { modifier ->
            DesktopSidePanel(
                tab = state.layout.panelTab,
                metrics = metrics,
                onSelectTab = shell::selectTab,
                onClose = shell::closePanel,
                onResize = { shell.setPanelWidth(it?.value) },
                modifier = modifier,
                content = panel,
            )
        }

        val besidePage = metrics.docked && state.panelDocked && state.isPanelVisible
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxHeight()) {
                CompositionLocalProvider(
                    LocalWindowControlsPlacement provides
                        if (besidePage) WindowControlsPlacement.Elsewhere else WindowControlsPlacement.OverBar,
                    content = page,
                )
            }
            AnimatedVisibility(
                visible = besidePage,
                enter =
                    if (reducedMotion) {
                        fadeIn(tween(theme.transitionMillis))
                    } else {
                        expandHorizontally(tween(theme.transitionMillis), expandFrom = Alignment.Start)
                    },
                exit =
                    if (reducedMotion) {
                        fadeOut(tween(theme.transitionMillis))
                    } else {
                        shrinkHorizontally(tween(theme.transitionMillis), shrinkTowards = Alignment.Start)
                    },
            ) { sidePanel(Modifier) }
        }

        val floating = !metrics.docked && !state.panelDocked && state.isPanelVisible
        AnimatedVisibility(floating, enter = fadeIn(tween(theme.transitionMillis)), exit = fadeOut(tween(theme.transitionMillis))) {
            // Pointer-only: the panel has its own close button for everyone else.
            Box(
                Modifier
                    .fillMaxSize()
                    .background(theme.floatingScrim)
                    .clickable(remember { MutableInteractionSource() }, indication = null, onClick = shell::closePanel)
                    .clearAndSetSemantics {},
            )
        }
        AnimatedVisibility(
            visible = floating,
            modifier = Modifier.align(Alignment.CenterEnd),
            enter =
                if (reducedMotion) {
                    fadeIn(tween(theme.transitionMillis))
                } else {
                    slideInHorizontally(tween(theme.transitionMillis)) { it }
                },
            exit =
                if (reducedMotion) {
                    fadeOut(tween(theme.transitionMillis))
                } else {
                    slideOutHorizontally(tween(theme.transitionMillis)) { it }
                },
        ) { sidePanel(Modifier.shadow(theme.floatingElevation, RectangleShape).swallowPointer()) }

        AnimatedVisibility(
            visible = state.nowPlayingOpen,
            enter =
                if (reducedMotion) {
                    fadeIn(tween(theme.transitionMillis))
                } else {
                    fadeIn(tween(theme.transitionMillis)) + slideInVertically(tween(theme.transitionMillis)) { it / 8 }
                },
            exit =
                if (reducedMotion) {
                    fadeOut(tween(theme.transitionMillis))
                } else {
                    fadeOut(tween(theme.transitionMillis)) + slideOutVertically(tween(theme.transitionMillis)) { it / 8 }
                },
        ) {
            Box(Modifier.fillMaxSize().appBackground().swallowPointer()) {
                CompositionLocalProvider(LocalWindowControlsPlacement provides WindowControlsPlacement.OverBar, content = nowPlaying)
            }
        }
    }
}

/**
 * Keeps presses and the wheel on an overlay from reaching the page under it. Being hit is enough: consuming
 * the events here would cancel the taps and drags of the overlay's own controls.
 */
private fun Modifier.swallowPointer(): Modifier = pointerInput(Unit) {}
