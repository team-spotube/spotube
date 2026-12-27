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

package org.spotube.spotube.modules.shell

import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.unit.dp
import com.composeunstyled.Sheet
import com.composeunstyled.SheetDetent
import com.composeunstyled.UnstyledBottomSheet
import com.composeunstyled.rememberBottomSheetState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import org.spotube.millennium.composables.MillenniumSeparator
import org.spotube.millennium.composables.MillenniumSnackbarHost
import org.spotube.millennium.composables.MillenniumSnackbarHostState
import org.spotube.millennium.theme.MillenniumTheme
import org.spotube.spotube.core.messages.AppMessenger
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.NavigationState
import org.spotube.spotube.core.navigation.Navigator
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.core.playback.TrackActionHandler
import org.spotube.spotube.core.remote.ConnectionRequestDialogHost
import org.spotube.spotube.core.remote.RemotePlaybackController
import org.spotube.spotube.core.shortcuts.AppShortcuts
import org.spotube.spotube.core.shortcuts.isPlainSpaceKey
import org.spotube.spotube.core.shortcuts.isTypedSpace
import org.spotube.spotube.core.ui.theming.appBackground
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppSlots
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.ScreensSlots
import org.spotube.spotube.modules.devices.PlayDestinationPickerHost
import org.spotube.spotube.modules.diagnostics.report.IssueReportController
import org.spotube.spotube.modules.library.playlist.AddToPlaylistPicker
import org.spotube.spotube.modules.lyrics.LyricsScreen
import org.spotube.spotube.modules.shell.alternative_track.AlternativeTrackContent
import org.spotube.spotube.modules.shell.alternative_track.AlternativeTrackContentViewModel
import org.spotube.spotube.modules.shell.alternative_track.AlternativeTrackSheet
import org.spotube.spotube.modules.shell.desktop.DesktopShellScaffold
import org.spotube.spotube.modules.shell.desktop.DesktopShellState
import org.spotube.spotube.modules.shell.desktop.LyricsPanel
import org.spotube.spotube.modules.shell.desktop.SidePanelTab
import org.spotube.spotube.modules.shell.desktop.TrackPanel
import org.spotube.spotube.modules.shell.nowplaying.DesktopNowPlaying
import org.spotube.spotube.modules.shell.player_queue.PlayerQueueContent
import org.spotube.spotube.modules.shell.player_queue.PlayerQueueContentViewModel
import org.spotube.spotube.modules.shell.player_queue.QueueSheet

val LocalAppShellBottomInset = staticCompositionLocalOf { 0.dp }
internal val LocalAppShellViewModel = staticCompositionLocalOf<AppShellViewModel?> { null }
val LocalAppSnackbarHostState = staticCompositionLocalOf<MillenniumSnackbarHostState?> { null }

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun AppShell(
    navigator: Navigator,
    navigationState: NavigationState,
    viewModel: AppShellViewModel = koinViewModel<AppShellViewModel>(),
    queueViewModel: PlayerQueueContentViewModel = koinViewModel<PlayerQueueContentViewModel>(),
    alternativeViewModel: AlternativeTrackContentViewModel = koinViewModel<AlternativeTrackContentViewModel>(),
    content: @Composable () -> Unit,
) {
    val navigatorCommands: NavigationCommands = koinInject()
    val remotePlaybackController: RemotePlaybackController = koinInject()
    val messenger: AppMessenger = koinInject()
    val issueReports: IssueReportController = koinInject()
    val appShortcuts: AppShortcuts = koinInject()
    val shortcutFocus = remember { FocusRequester() }
    val snackbarHostState = remember { MillenniumSnackbarHostState() }
    LaunchedEffect(remotePlaybackController) {
        remotePlaybackController.events.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }
    LaunchedEffect(messenger) {
        messenger.messages.collect { message -> snackbarHostState.show(message, issueReports) }
    }
    val isQueueVisible by queueViewModel.isQueueVisible.collectAsState()
    val isAlternativeVisible by alternativeViewModel.isAlternativeVisible.collectAsState()
    val isLyricsOverlayVisible by viewModel.isLyricsOverlayVisible.collectAsState()
    val desktopShell: DesktopShellState = koinInject()
    val shellState by desktopShell.uiState.collectAsState()

    LaunchedEffect(navigatorCommands, navigator) {
        launch {
            navigatorCommands.navigationCommandFlow.collect { route ->
                desktopShell.onNavigated()
                navigator.navigate(route)
            }
        }
        launch {
            navigatorCommands.navigationPopCommandFlow.collect { route ->
                navigationState.backStacks[navigationState.topLevelRoute]?.let { backStack ->
                    backStack.lastOrNull()?.let { currentRoute ->
                        if (route == null || route == currentRoute) {
                            navigator.pop()
                        }
                    }
                }
            }
        }
    }

    // Onboarding is a bootstrap, full-screen destination. It draws its own app bar (and thus
    // the desktop window controls), so render it without the sidebar, players or bottom bar.
    if (navigationState.topLevelRoute == Routes.Welcome) {
        content()
        return
    }

    ConnectionRequestDialogHost()
    PlayDestinationPickerHost()
    AddToPlaylistHost()

    // Bubbling (not preview) key events, so a focused text field or button handles its own
    // keys (e.g. typing a space) before the global shortcuts see them.
    // Key events only reach this subtree while something inside it holds focus, so claim
    // focus at startup (retrying until the node is attached) and reclaim it on any press
    // when focus has been lost, without stealing it from a focused child such as a text field.
    var shellHasFocus by remember { mutableStateOf(false) }
    // True while any descendant text field has an active input session. Space is intercepted
    // before focused buttons (which would consume it) only when the user isn't typing.
    var textInputActive by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        repeat(20) {
            if (shellHasFocus || runCatching { shortcutFocus.requestFocus() }.isSuccess) return@LaunchedEffect
            delay(100)
        }
    }
    InterceptPlatformTextInput(
        interceptor =
            PlatformTextInputInterceptor { request, next ->
                textInputActive = true
                try {
                    next.startInputMethod(request)
                } finally {
                    textInputActive = false
                }
            },
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .onPreviewKeyEvent { event ->
                        when {
                            isLyricsOverlayVisible && event.key == Key.Escape && event.type == KeyEventType.KeyDown -> {
                                viewModel.hideLyricsOverlay()
                                true
                            }

                            shellState.nowPlayingOpen && event.key == Key.Escape && event.type == KeyEventType.KeyDown -> {
                                desktopShell.closeNowPlaying()
                                true
                            }

                            textInputActive -> {
                                false
                            }

                            // Desktop delivers Space as a typed-character event; others as a key-down.
                            event.isTypedSpace() -> {
                                appShortcuts.onKeyEvent(event)
                            }

                            event.isPlainSpaceKey() -> {
                                // Swallow the key-up too, so a focused button doesn't also "click".
                                event.type == KeyEventType.KeyUp || appShortcuts.onKeyEvent(event)
                            }

                            else -> {
                                false
                            }
                        }
                    }.onKeyEvent { appShortcuts.onKeyEvent(it, textInputActive) }
                    .focusRequester(shortcutFocus)
                    .onFocusChanged { shellHasFocus = it.hasFocus }
                    .focusable()
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                awaitPointerEvent(PointerEventPass.Initial)
                                if (!shellHasFocus) runCatching { shortcutFocus.requestFocus() }
                            }
                        }
                    },
        ) {
            val useSidebar = viewModel.useSidebar()
            val chromeUiState by viewModel.compactChromeUiState.collectAsState()
            val density = LocalDensity.current
            val navigationBarInset =
                with(density) {
                    WindowInsets.navigationBars.getBottom(this).toDp()
                }
            val bottomOverlayInset =
                viewModel.bottomOverlayInset(useSidebar, navigationBarInset, chromeUiState)

            CompositionLocalProvider(
                LocalAppShellBottomInset provides bottomOverlayInset,
                LocalAppShellViewModel provides viewModel,
                LocalAppSnackbarHostState provides snackbarHostState,
            ) {
                if (!useSidebar) {
                    LaunchedEffect(Unit) { desktopShell.onLayoutChanged(active = false, docked = false) }
                }
                if (useSidebar) {
                    DesktopShellScaffold(
                        state = shellState,
                        shell = desktopShell,
                        route = navigationState.backStacks[navigationState.topLevelRoute]?.lastOrNull(),
                        sidebar = { AppSidebar(navigator = navigator, navigationState = navigationState) },
                        player = {
                            AppLargePlayer(
                                Modifier.fillMaxWidth().onSizeChanged {
                                    viewModel.onLargePlayerMeasured(with(density) { it.height.toDp() })
                                },
                            )
                        },
                        nowPlaying = { DesktopNowPlaying(onClose = desktopShell::closeNowPlaying, modifier = Modifier.fillMaxSize()) },
                        panel = { tab ->
                            when (tab) {
                                SidePanelTab.Queue -> {
                                    PlayerQueueContent(viewModel = queueViewModel, modifier = Modifier.fillMaxSize(), showTitle = false)
                                }

                                SidePanelTab.Lyrics -> {
                                    LyricsPanel(onOpenFullScreen = { navigatorCommands.navigateTo(Routes.Lyrics) })
                                }

                                SidePanelTab.Track -> {
                                    if (shellState.choosingSource) {
                                        AlternativeTrackContent(
                                            viewModel = alternativeViewModel,
                                            modifier = Modifier.fillMaxSize(),
                                            onBack = desktopShell::stopChoosingSource,
                                            onSourceSelected = desktopShell::stopChoosingSource,
                                        )
                                    } else {
                                        TrackPanel(onChangeSource = desktopShell::chooseSource)
                                    }
                                }
                            }
                        },
                        page = content,
                    )
                } else {
                    Box(modifier = Modifier.fillMaxSize()) {
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxSize()
                                    .appBackground(),
                        )
                        CompactPlayerOverlay(
                            navigator = navigator,
                            navigationState = navigationState,
                            viewModel = viewModel,
                            onQueue = queueViewModel::toggleQueueVisibility,
                            onAlternativeSource = alternativeViewModel::toggleAlternativeVisibility,
                            onExpandLyrics = viewModel::showLyricsOverlay,
                            content = content,
                        )

                        QueueSheet(
                            isVisible = isQueueVisible,
                            onDismiss = { queueViewModel.setQueueVisibility(false) },
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            PlayerQueueContent(
                                viewModel = queueViewModel,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }

                        AlternativeTrackSheet(
                            isVisible = isAlternativeVisible,
                            onDismiss = { alternativeViewModel.setAlternativeVisibility(false) },
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            AlternativeTrackContent(
                                viewModel = alternativeViewModel,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }

                        if (isLyricsOverlayVisible) {
                            // An in-window overlay (not a separate Dialog window) so the main window's
                            // desktop window controls stay visible and clickable; LyricsScreen draws
                            // its own ApplicationMainBar while onClose != null.
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxSize()
                                        .appBackground()
                                        .pointerInput(Unit) {
                                            awaitPointerEventScope {
                                                while (true) {
                                                    awaitPointerEvent().changes.forEach { it.consume() }
                                                }
                                            }
                                        },
                            ) {
                                LyricsScreen(
                                    modifier = Modifier.fillMaxSize(),
                                    onClose = { viewModel.hideLyricsOverlay() },
                                )
                            }
                        }
                    }
                }
            }

            // Slim connectivity/recovery strip, just above the bottom player (large or compact).
            NetworkStatusBanner(
                modifier =
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = bottomOverlayInset),
            )

            // Drawn last so it floats above the players/sheets, just above the
            // bottom overlay (large player or compact player + bottombar).
            MillenniumSnackbarHost(
                hostState = snackbarHostState,
                modifier =
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = bottomOverlayInset + AppComponents.slot(ScreensSlots.AppShellRoot)[AppState.Default].snackbarOffset),
            )
        }
    }
}

@OptIn(
    ExperimentalSharedTransitionApi::class,
    ExperimentalFoundationApi::class,
)
@Composable
internal fun CompactPlayerOverlay(
    navigator: Navigator,
    navigationState: NavigationState,
    viewModel: AppShellViewModel,
    onQueue: () -> Unit,
    onAlternativeSource: () -> Unit,
    onExpandLyrics: () -> Unit,
    floatingPlayer: @Composable (Modifier) -> Unit = { AppFloatingPlayer(modifier = it) },
    expandedPlayer: @Composable (modifier: Modifier, onCollapse: () -> Unit) -> Unit = { modifier, onCollapse ->
        AppExpandedPlayer(
            modifier = modifier,
            onCollapse = onCollapse,
            onQueue = onQueue,
            onAlternativeSource = onAlternativeSource,
            onExpandLyrics = onExpandLyrics,
        )
    },
    bottomBar: @Composable (Modifier) -> Unit = {
        AppBottombar(navigator = navigator, navigationState = navigationState, modifier = it)
    },
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val chromeUiState by viewModel.compactChromeUiState.collectAsState()

    val floatingPlayerHeightPx = with(density) { viewModel.floatingPlayerHeight.toPx() }
    val navBarInsetPx = WindowInsets.navigationBars.getBottom(density).toFloat()
    val bottomBarHeightPx =
        with(density) {
            chromeUiState.measuredBottomBarHeight?.toPx()
                ?: (viewModel.bottomBarHeight.toPx() + navBarInsetPx)
        }
    val peekHeightPx = floatingPlayerHeightPx + bottomBarHeightPx
    val peekHeight = with(density) { peekHeightPx.toDp() }

    val partialDetent =
        remember(peekHeight) {
            SheetDetent("player-peek") { _, _ -> peekHeight }
        }
    // The library remembers its detent definitions at creation. Recreate the state when
    // the measured chrome height changes, rather than keeping a stale peek anchor.
    val sheetState =
        key(peekHeight) {
            rememberBottomSheetState(
                initialDetent = partialDetent,
                detents = listOf(partialDetent, SheetDetent.FullyExpanded),
                // A spring carries the fling velocity into the settle, so releasing mid-drag
                // glides to the nearest detent instead of stalling and then easing like a tween.
                animationSpec =
                    spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
            )
        }

    // Read only inside draw/derived scopes: the sheet offset changes every drag frame, and
    // reading it in composition would recompose the whole player on each one.
    val progress by remember(sheetState, partialDetent) {
        derivedStateOf {
            val value =
                if (!sheetState.offset.isFinite() ||
                    (sheetState.isIdle && sheetState.currentDetent == partialDetent)
                ) {
                    0f
                } else {
                    runCatching {
                        sheetState.progress(partialDetent, SheetDetent.FullyExpanded)
                    }.getOrDefault(0f).takeIf { it.isFinite() } ?: 0f
                }
            value.coerceIn(0f, 1f)
        }
    }
    // Keyed on the sheet state: it is recreated when the peek height changes, and a derived
    // value left reading the previous sheet's progress would never update again.
    val expandedPlayerVisible by remember(sheetState) {
        derivedStateOf { viewModel.compactSheetUiState(progress).showExpandedPlayer }
    }
    val floatingPlayerVisible by remember(sheetState, chromeUiState.hideFloatingPlayer) {
        derivedStateOf {
            !chromeUiState.hideFloatingPlayer &&
                viewModel.compactSheetUiState(progress).floatingPlayerAlpha > 0.01f
        }
    }
    val bottomBarVisible by remember(sheetState) {
        derivedStateOf { viewModel.compactSheetUiState(progress).floatingPlayerAlpha > 0.01f }
    }
    // Once shown, keep the expanded player composed: composing it (view models, lyrics, cover
    // art) on the first drag frame of every gesture is the hitch the user feels as lag.
    var expandedPlayerComposed by remember { mutableStateOf(false) }
    if (expandedPlayerVisible) expandedPlayerComposed = true

    Box(modifier = Modifier.fillMaxSize()) {
        content()

        UnstyledBottomSheet(
            state = sheetState,
            modifier =
                Modifier
                    .fillMaxSize()
                    .zeroSizeUnless(!chromeUiState.hideFloatingPlayer || expandedPlayerVisible),
        ) {
            Sheet(modifier = Modifier.fillMaxSize()) {
                Box(modifier = Modifier.fillMaxSize()) {
                    if (expandedPlayerComposed) {
                        expandedPlayer(
                            Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    alpha = viewModel.compactSheetUiState(progress).expandedPlayerAlpha
                                },
                            { scope.launch { sheetState.animateTo(partialDetent) } },
                        )
                    }

                    // Always composed: building it (view model, cover art, player state) only once
                    // progress drops below the fade-out point stalls the collapse mid-drag.
                    Column(modifier = Modifier.fillMaxWidth()) {
                        floatingPlayer(
                            Modifier
                                .zeroSizeUnless(floatingPlayerVisible)
                                .graphicsLayer {
                                    alpha = viewModel.floatingPlayerAlpha(progress)
                                }.clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    enabled = floatingPlayerVisible,
                                    onClick = { scope.launch { sheetState.animateTo(SheetDetent.FullyExpanded) } },
                                ),
                        )
                    }
                }
            }
        }

        bottomBar(
            Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .zeroSizeUnless(bottomBarVisible)
                .onSizeChanged { size ->
                    viewModel.onBottomBarMeasured(with(density) { size.height.toDp() })
                }.graphicsLayer {
                    alpha = viewModel.floatingPlayerAlpha(progress)
                },
        )
    }
}

/** The playlist picker of [TrackActionHandler], drawn once for every screen. */
@Composable
private fun AddToPlaylistHost(trackActions: TrackActionHandler = koinInject()) {
    val request by trackActions.addToPlaylist.collectAsState()
    AddToPlaylistPicker(
        visible = request != null,
        currentUserId = request?.currentUserId,
        onDismiss = trackActions::dismissAddToPlaylist,
        onPlaylistSelected = trackActions::addToPlaylist,
    )
}

/**
 * Keeps the content composed but takes it out of layout, drawing and hit testing while it is
 * fully faded out, so it neither steals touches from what is above it nor costs a re-composition
 * when it comes back.
 */
private fun Modifier.zeroSizeUnless(visible: Boolean): Modifier =
    if (visible) {
        this
    } else {
        layout { measurable, constraints ->
            measurable.measure(constraints)
            layout(0, 0) {}
        }
    }
