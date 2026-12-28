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

package org.spotube.spotube

import java.awt.Desktop
import org.spotube.spotube.core.deeplink.ExternalUriHandler
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.rememberWindowState
import dev.nucleusframework.application.DecoratedWindow
import dev.nucleusframework.application.SingleInstanceRestoreEffect
import dev.nucleusframework.application.nucleusApplication
import dev.nucleusframework.graalvm.GraalVmInitializer
import dev.nucleusframework.window.tao.TaoScreenGeometry
import io.github.vinceglb.filekit.FileKit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.painterResource
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import org.spotube.spotube.core.appimage.AppImageEnvironment
import org.spotube.spotube.core.clipboard.DesktopClipboard
import org.spotube.spotube.core.clipboard.DesktopClipboardManager
import org.spotube.spotube.core.di.initKoin
import org.spotube.spotube.core.diagnostics.DesktopDiagnostics
import org.spotube.spotube.core.diagnostics.Diagnostics
import org.spotube.spotube.core.diagnostics.RustLogBridge
import org.spotube.spotube.core.i18n.AppLocaleProvider
import org.spotube.spotube.core.newpipe.NewPipeDownloader
import org.spotube.spotube.core.paths.Paths
import org.spotube.spotube.core.systemtray.SystemTray
import org.spotube.spotube.core.systemtray.SystemTrayService
import org.spotube.spotube.core.ui.component.LocalApplicationScope
import org.spotube.spotube.core.ui.component.LocalWindowScope
import org.spotube.spotube.core.ui.component.LocalWindowState
import org.spotube.spotube.core.window.MiniPlayerWindow
import org.spotube.spotube.core.window.PersistedWindowState
import org.spotube.spotube.core.window.WindowStateRepository
import org.spotube.spotube.core.window.coerceForScreen
import org.spotube.spotube.modules.settings.SettingsProvider
import org.spotube.spotube.modules.settings.SupportedLanguages
import org.spotube.spotube.modules.shell.desktop.DesktopShellState
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.spotube_logo

object KoinPathsProvider : KoinComponent {
    val paths: Paths get() = get()
}

private object KoinServicesProvider : KoinComponent {
    val systemTrayService: SystemTrayService get() = get()
    val settingsProvider: SettingsProvider get() = get()
    val windowStateRepository: WindowStateRepository get() = get()
    val desktopShellState: DesktopShellState get() = get()
}

private const val WINDOW_SCREEN_FRACTION = 0.85f
private const val WINDOW_ASPECT_RATIO = 16f / 10f
private val MAX_WINDOW_WIDTH = 1440.dp
private val MAX_WINDOW_HEIGHT = 960.dp
private val MIN_WINDOW_SIZE = DpSize(800.dp, 500.dp)
private const val WINDOW_STATE_SAVE_DEBOUNCE_MS = 500L
private const val SKIKO_GPU_CACHE_PROPERTY = "skiko.gpu.resourceCacheLimit"

// Nucleus defaults Skia's GPU resource cache to 256 MB on every desktop. On Windows ANGLE
// keeps those textures in system RAM (write-combined D3D11 allocations), so cap it based on
// the monitor's physical work area: 32 MB at 1080p, scaling up for larger/HiDPI displays, up to
// Nucleus' 256 MB default so very large screens keep enough reusable artwork/render targets.
private const val DESKTOP_GPU_CACHE_BASE_MB = 32L
private const val DESKTOP_GPU_CACHE_MAX_MB = 256L
private const val REFERENCE_WORK_AREA_PIXELS = 1920L * 1080

/** Largest [WINDOW_ASPECT_RATIO] size that fits inside [maxWidth] x [maxHeight]. */
private fun fitAspectRatio(
    maxWidth: Dp,
    maxHeight: Dp,
): DpSize {
    val width = minOf(maxWidth, maxHeight * WINDOW_ASPECT_RATIO)
    return DpSize(width, width / WINDOW_ASPECT_RATIO)
}

/**
 * A 16:10 window that fits in 85% of the primary monitor's work area (screen minus
 * taskbar/dock), capped at 1440x960.
 *
 * Uses Nucleus' Tao screen geometry rather than AWT, which doesn't exist on the Tao runtime.
 * The work area is in physical pixels, so it's divided by the monitor scale factor to get dp.
 * Falls back to the cap box when the platform bridge can't report a monitor.
 */
private fun initialWindowSize(): DpSize {
    val workArea =
        availableScreenSize()
            ?: return fitAspectRatio(MAX_WINDOW_WIDTH, MAX_WINDOW_HEIGHT)

    return fitAspectRatio(
        maxWidth = (workArea.width * WINDOW_SCREEN_FRACTION).coerceAtMost(MAX_WINDOW_WIDTH),
        maxHeight = (workArea.height * WINDOW_SCREEN_FRACTION).coerceAtMost(MAX_WINDOW_HEIGHT),
    )
}

private fun primaryMonitorWorkAreaPx(): LongArray? =
    runCatching { TaoScreenGeometry.primaryMonitorWorkAreaPx() }
        .getOrNull()
        ?.takeIf { it.size >= 4 && it[2] > 0 && it[3] > 0 }

/** The primary monitor's work area in dp, or null when the platform bridge can't report it. */
private fun availableScreenSize(): DpSize? {
    val workArea = primaryMonitorWorkAreaPx() ?: return null

    val scale =
        runCatching { TaoScreenGeometry.primaryMonitorScaleFactor() }
            .getOrDefault(1f)
            .takeIf { it > 0f } ?: 1f

    return DpSize((workArea[2] / scale).dp, (workArea[3] / scale).dp)
}

private fun applyDesktopGpuCacheDefault() {
    if (System.getProperty(SKIKO_GPU_CACHE_PROPERTY) != null) return
    val areaPixels =
        primaryMonitorWorkAreaPx()?.let { it[2] * it[3] }
            ?: REFERENCE_WORK_AREA_PIXELS
    val limitMb =
        (
            (areaPixels * DESKTOP_GPU_CACHE_BASE_MB + REFERENCE_WORK_AREA_PIXELS - 1) /
                REFERENCE_WORK_AREA_PIXELS
        ).coerceIn(DESKTOP_GPU_CACHE_BASE_MB, DESKTOP_GPU_CACHE_MAX_MB)
    System.setProperty(SKIKO_GPU_CACHE_PROPERTY, "${limitMb}M")
}

/** Saved size if there is one (clamped to this screen), otherwise the default for a first launch. */
private fun restoreWindowState(saved: PersistedWindowState?): PersistedWindowState {
    if (saved == null || saved.widthDp <= 0f || saved.heightDp <= 0f) {
        return PersistedWindowState.of(initialWindowSize(), WindowPlacement.Floating)
    }
    val screen = availableScreenSize()
    val size =
        saved.size.coerceForScreen(
            min = MIN_WINDOW_SIZE,
            maxWidth = screen?.width,
            maxHeight = screen?.height,
        )
    return PersistedWindowState.of(size, saved.placement)
}

/** Runs [block] on a fresh thread and waits for it, rethrowing whatever it threw. */
private fun runOnWorkerThread(
    name: String,
    block: () -> Unit,
) {
    var failure: Throwable? = null
    val thread = Thread({ runCatching(block).onFailure { failure = it } }, name)
    thread.start()
    thread.join()
    failure?.let { throw it }
}

/**
 * Koin eager singletons and library initializers may touch COM on the calling thread. In the native image the main
 * thread also creates the Tao window, whose OleInitialize needs a single-threaded apartment and panics with
 * RPC_E_CHANGED_MODE, so on Windows they run elsewhere. COM doesn't exist on macOS/Linux, where [block] stays on the
 * main thread.
 */
private fun runOffWindowsMainThread(
    name: String,
    block: () -> Unit,
) {
    if (getPlatform().type == PlatformType.Windows) runOnWorkerThread(name, block) else block()
}

@OptIn(ExperimentalComposeUiApi::class, FlowPreview::class)
fun main(args: Array<String>) {
    // Sets compose.application.resources.dir and library paths in the native image before Koin
    // initializes the audio player, so it can't wait for nucleusApplication() (which calls this
    // again, harmlessly).
    GraalVmInitializer.initialize()
    // As early as the data directory can be looked up, so that startup crashes are recorded
    runOffWindowsMainThread("spotube-diagnostics") { Diagnostics.install() }
    DesktopDiagnostics.installHandlers()
    // Must be set before Nucleus creates the first Skia context (and before anything can touch
    // SkikoProperties, which reads the property once). Querying Tao screen geometry needs the
    // native library paths initialized above.
    applyDesktopGpuCacheDefault()
    AppImageEnvironment.apply()
    // Loads native code on another thread, so not before the environment variables above are set
    RustLogBridge.start()
    FileKit.init(appId = "org.spotube.spotube")
    val initApp = {
        initKoin()
        NewPipeDownloader.init(KoinPathsProvider.paths)
    }
    runOffWindowsMainThread("spotube-init", initApp)
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // Music files handed over by the OS (`spotube song.mp3`, Finder's "Open With"); the app plays them once it
    // is up. Anything that isn't an audio file path is ignored by the listener.
    args.forEach(ExternalUriHandler::onNewUri)
    runCatching {
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.APP_OPEN_FILE)) {
            Desktop.getDesktop().setOpenFileHandler { event ->
                event.files.forEach { ExternalUriHandler.onNewUri(it.absolutePath) }
            }
        }
    }

    nucleusApplication(args) {
        DesktopDiagnostics.onUiStarted()
        val windowStateRepository = remember { KoinServicesProvider.windowStateRepository }
        // Needed before the window is created, so the one-time read at startup is blocking
        val restored = remember { restoreWindowState(runBlocking { windowStateRepository.load() }) }
        val windowState = rememberWindowState(placement = restored.placement, size = restored.size)

        // The size to restore into when un-maximizing; only floating windows update it
        var normalSize by remember { mutableStateOf(restored.size) }
        val currentWindowState = { PersistedWindowState.of(normalSize, windowState.placement) }
        // Exit paths can't wait on a coroutine that is about to be cancelled
        val persistWindowStateBlocking = { runBlocking { windowStateRepository.save(currentWindowState()) } }

        LaunchedEffect(windowState) {
            snapshotFlow { windowState.placement to windowState.size }
                .onEach { (placement, size) ->
                    if (placement == WindowPlacement.Floating && size.isSpecified &&
                        size.width > 0.dp && size.height > 0.dp
                    ) {
                        normalSize = size
                    }
                }.debounce(WINDOW_STATE_SAVE_DEBOUNCE_MS)
                .collect { windowStateRepository.save(currentWindowState()) }
        }

        val settingsProvider = KoinServicesProvider.settingsProvider
        val settings by settingsProvider.settingsState.collectAsState(initial = null)
        val minimizeToTray = settings?.minimizeToTray ?: false

        val trayService = KoinServicesProvider.systemTrayService

        var isWindowVisible by remember { mutableStateOf(true) }

        // The mini window stands in for the main one, which stays composed but hidden meanwhile.
        val desktopShell = remember { KoinServicesProvider.desktopShellState.also { it.miniPlayerSupported = true } }
        val isMiniPlayerOpen by desktopShell.miniPlayerOpen.collectAsState()
        val returnToMainWindow = {
            desktopShell.closeMiniPlayer()
            isWindowVisible = true
        }
        // Nucleus brings every window back on a second launch, so the state has to follow.
        SingleInstanceRestoreEffect(returnToMainWindow)

        val onToggleWindowVisibility = {
            if (isMiniPlayerOpen) returnToMainWindow() else isWindowVisible = !isWindowVisible
        }
        val onExit = {
            persistWindowStateBlocking()
            trayService.close()
            appScope.cancel()
            exitApplication()
        }

        trayService.setCallbacks(onToggleWindowVisibility)

        if (minimizeToTray) {
            // The tray lives outside App(), so it needs its own provider to follow the app language.
            AppLocaleProvider(settings?.language ?: SupportedLanguages.SYSTEM) {
                SystemTray(
                    isWindowVisible = isWindowVisible && !isMiniPlayerOpen,
                    onToggleWindowVisibility = onToggleWindowVisibility,
                    onExit = onExit,
                )
            }
        }

        DecoratedWindow(
            state = windowState,
            onCloseRequest = {
                if (minimizeToTray && !isQuitting) {
                    isWindowVisible = false
                } else {
                    persistWindowStateBlocking()
                    trayService.close()
                    appScope.cancel()
                    exitApplication()
                }
            },
            title = "Spotube",
            icon = painterResource(Res.drawable.spotube_logo),
            visible = isWindowVisible && !isMiniPlayerOpen,
        ) {
            val desktopClipboard = remember { DesktopClipboard() }
            val desktopClipboardManager = remember { DesktopClipboardManager() }
            @Suppress("DEPRECATION")
            CompositionLocalProvider(
                LocalApplicationScope provides this@nucleusApplication,
                LocalWindowScope provides this@DecoratedWindow,
                LocalWindowState provides windowState,
                LocalClipboard provides desktopClipboard,
                LocalClipboardManager provides desktopClipboardManager,
            ) {
                App()
            }
        }

        if (isMiniPlayerOpen) MiniPlayerWindow(onClose = returnToMainWindow)
    }
}
