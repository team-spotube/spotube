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

package org.spotube.spotube.modules.diagnostics.logs

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.use
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import co.touchlab.kermit.Severity
import okio.Path.Companion.toOkioPath
import org.jetbrains.skia.EncodedImageFormat
import org.spotube.spotube.core.diagnostics.BreadcrumbType
import org.spotube.spotube.core.diagnostics.DiagnosticsRepository
import org.spotube.spotube.core.diagnostics.LogEntry
import org.spotube.spotube.core.diagnostics.SessionEnd
import org.spotube.spotube.core.share.ExportFolder
import org.spotube.spotube.core.share.ShareFileResult
import org.spotube.spotube.core.share.ShareService
import org.spotube.spotube.core.ui.theming.SpotubeTheme
import org.spotube.spotube.core.ui.theming.appBackground
import org.spotube.spotube.modules.diagnostics.report.IssueReportController
import org.spotube.spotube.modules.settings.Theme
import org.spotube.spotube.modules.settings.UserSettings
import java.io.File
import java.nio.file.Files
import kotlin.test.Test

/** Renders the viewer to `build/log-viewer-gallery`. Look at the images after changing its layout. */
class LogViewerGalleryTest {
    private val entries = listOf(
        LogEntry(1_766_652_738_148, Severity.Info, "Screen", "Home", breadcrumb = BreadcrumbType.Screen),
        LogEntry(1_766_652_738_168, Severity.Info, "ZiplinePluginService", "[LastFM] start(): loadOnce succeeded, consuming services"),
        LogEntry(1_766_652_742_790, Severity.Info, "StreamingUrlRepository",
            "[Resolve 2374M0fQpWi3dLnB54qaLX] selecting from 6 candidates (matched source QAo_Ycocl1E), want opus/webm " +
                "Lossy(bitrate=256000) (rank key = formatMismatch, bitrateDistance, container)"),
        LogEntry(1_766_652_742_790, Severity.Warn, "StreamingUrlRepository",
            "[Resolve 2374M0fQpWi3dLnB54qaLX] QUALITY FALLBACK: wanted Lossy(bitrate=256000), got lossy codec=opus"),
        LogEntry(1_766_652_743_100, Severity.Error, "PlaybackRecoveryService", "Failed to invalidate stream URL for 2374M0fQpWi3dLnB54qaLX",
            throwable = "java.io.IOException: HTTP 403 Forbidden\n\tat org.spotube.spotube.core.server.StreamProxy.fetch(StreamProxy.kt:210)\n" +
                "\tat org.spotube.spotube.core.server.StreamProxy.serve(StreamProxy.kt:98)"),
        LogEntry(1_766_652_745_812, Severity.Info, "Screen", "Settings", breadcrumb = BreadcrumbType.Screen))

    @Test
    fun renderWideAndCompact() {
        val base = Files.createTempDirectory("log-gallery").toFile()
        try {
            val share = object : ShareService {
                override fun share(url: String, title: String) = Unit
                override suspend fun shareFile(file: okio.Path, title: String, mimeType: String) = ShareFileResult.Failed
            }
            val store = PreferenceDataStoreFactory.createWithPath { base.toOkioPath() / "store.preferences_pb" }
            val viewModel = LogViewerViewModel(
                null, DiagnosticsRepository(store, recorder = { null }), share, ExportFolder { base.toOkioPath() }, IssueReportController())
            val live = LogSessionItem("a", "2026-12-25 14:52", SessionEnd.Running)
            val crashed = LogSessionItem("b", "2026-12-24 21:07", SessionEnd.Crashed)
            val state = LogViewerUiState(
                isLoading = false, sessions = listOf(live, crashed), selected = live, hasEntries = true,
                filter = LogFilter(level = LogLevelFilter.Default), rows = entries.mapIndexed { i, entry -> LogRow(i.toLong(), entry) })
            render("wide", 970, 620, state, viewModel)
            render("wide-crashed-dark", 970, 620, state.copy(selected = crashed, expandedIds = setOf(4)), viewModel, Theme.DARK)
            render("compact", 400, 720, state.copy(canShare = true), viewModel)
            render("compact-crashed", 360, 720, state.copy(selected = crashed, isFollowing = false), viewModel)
        } finally {
            base.deleteRecursively()
        }
    }

    private fun render(name: String, width: Int, height: Int, state: LogViewerUiState, viewModel: LogViewerViewModel, theme: Theme = Theme.LIGHT) {
        ImageComposeScene(width, height) {
            SpotubeTheme(UserSettings(theme = theme), theme = null) {
                Box(Modifier.fillMaxSize().appBackground()) { LogViewerContent(state, TextFieldState(), viewModel) }
            }
        }.use { scene ->
            repeat(30) { scene.render(it * 16_000_000L) }
            val png = scene.render(500_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes
            File("build/log-viewer-gallery").apply { mkdirs() }.resolve("$name.png").writeBytes(png)
        }
    }
}
