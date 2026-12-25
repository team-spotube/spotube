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

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Severity
import io.github.vinceglb.filekit.PlatformFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toOkioPath
import okio.SYSTEM
import org.spotube.spotube.core.diagnostics.DiagnosticsRecorder
import org.spotube.spotube.core.diagnostics.DiagnosticsRepository
import org.spotube.spotube.core.diagnostics.SessionEnd
import org.spotube.spotube.core.share.ExportFolder
import org.spotube.spotube.core.share.ShareFileResult
import org.spotube.spotube.core.share.ShareService
import org.spotube.spotube.modules.diagnostics.report.IssueReportController
import org.spotube.spotube.modules.diagnostics.report.ReportTarget
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class LogViewerViewModelTest {
    private val base = Files.createTempDirectory("spotube-log-viewer").toFile()
    private val logs = base.toOkioPath() / "diagnostics"
    private val exports = base.toOkioPath() / "exports"
    private val scope = CoroutineScope(Dispatchers.IO)
    private var clock = 1_766_000_000_000L
    private val shared = mutableListOf<Path>()
    private val controller = IssueReportController()
    private val viewModels = mutableListOf<LogViewerViewModel>()

    private val shareService = object : ShareService {
        override fun share(url: String, title: String) = Unit
        override suspend fun shareFile(file: Path, title: String, mimeType: String): ShareFileResult {
            shared += file
            return ShareFileResult.ShareSheetShown
        }
    }

    @BeforeTest
    fun setUp() = Dispatchers.setMain(Dispatchers.Default.limitedParallelism(1))

    @AfterTest
    fun cleanup() {
        viewModels.forEach { it.viewModelScope.cancel() }
        scope.cancel()
        Dispatchers.resetMain()
        base.deleteRecursively()
    }

    private fun recorder(): DiagnosticsRecorder {
        clock += 60_000
        return DiagnosticsRecorder(logs, mapOf("state" to "foreground"), now = { clock }, scope = scope)
    }

    private fun viewModel(recorder: DiagnosticsRecorder, sessionId: String? = null): LogViewerViewModel {
        val store = PreferenceDataStoreFactory.createWithPath(scope = scope) { base.toOkioPath() / "store.preferences_pb" }
        val repository = DiagnosticsRepository(store, recorder = { recorder })
        return LogViewerViewModel(sessionId, repository, shareService, ExportFolder { exports }, controller).also {
            viewModels += it
            // The screen's subscription
            it.viewModelScope.launch { it.uiState.collect {} }
        }
    }

    private suspend fun LogViewerViewModel.waitFor(condition: (LogViewerUiState) -> Boolean): LogViewerUiState =
        withTimeout(10_000) { uiState.first(condition) }

    private fun LogViewerUiState.messages() = rows.map { it.entry.message }

    @Test
    fun liveEntriesAreAddedOnceAndInOrder() = runBlocking {
        val recorder = recorder()
        repeat(50) { recorder.record(Severity.Info, "Before", "entry $it") }
        val viewModel = viewModel(recorder)
        repeat(300) {
            recorder.record(Severity.Info, "During", "entry ${50 + it}")
            if (it % 20 == 0) Thread.sleep(5)
        }
        val state = viewModel.waitFor { it.rows.size >= 350 }
        assertEquals(List(350) { "entry $it" }, state.messages())
        assertEquals(listOf("Before", "During"), state.tags)
        assertTrue(state.selected!!.isLive)
        assertTrue(state.isFollowing)
    }

    @Test
    fun aCrashedSessionShowsItsStackTraceAndOnlyItIsShared() = runBlocking {
        val old = recorder()
        old.record(Severity.Info, "Player", "started")
        old.recordCrash(IllegalStateException("boom"), "main", fatal = true)
        val current = recorder()
        current.record(Severity.Info, "Player", "private to this session")
        val viewModel = viewModel(current, sessionId = old.sessionId)

        val state = viewModel.waitFor { it.rows.isNotEmpty() }
        assertEquals(listOf(current.sessionId, old.sessionId), state.sessions.map { it.id })
        assertEquals(SessionEnd.Crashed, state.selected?.end)
        assertTrue(state.rows.last().entry.throwable!!.startsWith("java.lang.IllegalStateException: boom"))
        assertEquals(1, state.rows.count { it.entry.tag == "Crash" })

        viewModel.share()
        withTimeout(10_000) { while (shared.isEmpty()) kotlinx.coroutines.delay(10) }
        val names = ZipFile(shared.single().toFile()).use { zip -> zip.entries().toList().map { it.name } }
        assertEquals(2, names.size)
        assertTrue(names.all { old.sessionId in it })

        viewModel.reportProblem()
        assertEquals(ReportTarget.Session(old.sessionId), controller.target.value)
    }

    @Test
    fun savingWritesToTheChosenFile() = runBlocking {
        val recorder = recorder()
        recorder.record(Severity.Info, "T", "kept")
        val viewModel = viewModel(recorder)
        viewModel.waitFor { it.rows.isNotEmpty() }
        // Cancelled: nothing is written, and it can be tried again
        viewModel.save()
        viewModel.saveRequests.first()
        viewModel.onSaveFileSelected(null)
        viewModel.save()
        val request = viewModel.saveRequests.first()
        val target = File(base, "${request.suggestedName}.${request.extension}")
        viewModel.onSaveFileSelected(PlatformFile(target))
        viewModel.waitFor { it.exporting == null && target.length() > 0 || it.exporting != null }
        viewModel.waitFor { it.exporting == null }
        ZipFile(target).use { zip ->
            val text = zip.getInputStream(zip.entries().toList().single()).readBytes().decodeToString()
            assertTrue("[T] kept" in text)
        }
    }

    @Test
    fun filtersNarrowTheRowsAndClear() = runBlocking {
        val recorder = recorder()
        recorder.record(Severity.Info, "A", "one")
        recorder.record(Severity.Error, "B", "two")
        val viewModel = viewModel(recorder)
        viewModel.waitFor { it.rows.size == 2 }
        viewModel.setLevel(LogLevelFilter.Errors)
        assertEquals(listOf("two"), viewModel.waitFor { it.rows.size == 1 }.messages())
        viewModel.setTag("A")
        assertTrue(viewModel.waitFor { it.rows.isEmpty() }.hasEntries)
        viewModel.clearFilters()
        assertFalse(viewModel.waitFor { it.rows.size == 2 }.filter.isActive)
    }

    @Test
    fun clearingDeletesLogsReportsAndExports() = runBlocking {
        val old = recorder()
        old.recordCrash(IllegalStateException("boom"), "main", fatal = true)
        val current = recorder()
        current.record(Severity.Info, "T", "gone")
        FileSystem.SYSTEM.createDirectories(exports)
        FileSystem.SYSTEM.write(exports / "old.zip") { writeUtf8("x") }
        val viewModel = viewModel(current)
        viewModel.waitFor { it.rows.isNotEmpty() }
        viewModel.askToClear()
        viewModel.waitFor { it.isConfirmingClear }
        viewModel.clear()
        val state = viewModel.waitFor { !it.isLoading && it.sessions.size == 1 && it.rows.isEmpty() }
        assertFalse(state.hasEntries)
        assertEquals(emptyList(), current.crashReports())
        assertEquals(emptyList(), FileSystem.SYSTEM.list(exports))
        // The view goes on with the emptied session
        current.record(Severity.Info, "T", "new")
        assertEquals(listOf("new"), viewModel.waitFor { it.rows.isNotEmpty() }.messages())
    }

    @Test
    fun onlyTheNewestExportsAreKept() = runBlocking {
        val folder = ExportFolder { exports }
        repeat(5) { index ->
            val file = folder.newFile("$index.zip")
            FileSystem.SYSTEM.write(file) { writeUtf8("$index") }
            file.toFile().setLastModified(1_000_000L * (index + 1))
        }
        assertEquals(listOf("2.zip", "3.zip", "4.zip"), FileSystem.SYSTEM.list(exports).map { it.name }.sorted())
        assertTrue(runCatching { folder.newFile("../escape.zip") }.isFailure)
    }
}
