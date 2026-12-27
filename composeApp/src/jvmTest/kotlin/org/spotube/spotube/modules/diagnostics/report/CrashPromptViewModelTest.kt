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
package org.spotube.spotube.modules.diagnostics.report

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.IO
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toOkioPath
import okio.SYSTEM
import org.spotube.spotube.core.diagnostics.CrashKind
import org.spotube.spotube.core.diagnostics.CrashReport
import org.spotube.spotube.core.diagnostics.DiagnosticsLimits
import org.spotube.spotube.core.diagnostics.DiagnosticsRecorder
import org.spotube.spotube.core.diagnostics.DiagnosticsRepository
import org.spotube.spotube.core.diagnostics.LogRedactor
import org.spotube.spotube.core.network.github.GitHubCacheStore
import org.spotube.spotube.core.network.github.GitHubClient
import org.spotube.spotube.core.share.ExportFolder
import org.spotube.spotube.core.share.ShareFileResult
import org.spotube.spotube.core.share.ShareService
import java.nio.file.Files
import java.util.zip.ZipFile
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The launch prompt and the report flow on real files. */
@OptIn(ExperimentalCoroutinesApi::class)
class CrashPromptViewModelTest {
    private val base = Files.createTempDirectory("spotube-report").toFile()
    private val scope = CoroutineScope(Dispatchers.IO)
    private var clock = 1_766_000_000_000L
    private val controller = IssueReportController()
    private val busy = MutableStateFlow(false)
    private val viewed = mutableListOf<CrashReport>()

    @BeforeTest
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
        scope.cancel()
        base.deleteRecursively()
    }

    private fun recorder(): DiagnosticsRecorder {
        clock += 60_000
        return DiagnosticsRecorder(
            base.toOkioPath() / "diagnostics",
            mapOf("app" to "6.2.0 (49)", "os" to "Linux"),
            LogRedactor(),
            DiagnosticsLimits(),
            FileSystem.SYSTEM,
            { clock },
            scope,
        )
    }

    private fun DiagnosticsRecorder.crash(
        message: String,
        fatal: Boolean = true,
    ) = assertNotNull(recordCrash(CrashKind.Exception, "java.lang.Error", message, "java.lang.Error: $message\n\tat org.spotube.A.b(A.kt:1)", "main", fatal))

    private val store by lazy {
        PreferenceDataStoreFactory.createWithPath(scope = scope) { base.toOkioPath() / "store.preferences_pb" }
    }

    private fun repository(recorder: DiagnosticsRecorder) = DiagnosticsRepository(store, recorder = { recorder })

    private fun prompt(repository: DiagnosticsRepository) = CrashPromptViewModel(repository, controller, busy) { viewed += it }

    private suspend fun CrashPromptViewModel.await(condition: (CrashPromptUiState) -> Boolean) = withTimeout(10_000) { uiState.first(condition) }

    @Test
    fun asksOnceForAllCrashesAndHoldsOtherDialogsMeanwhile() =
        runBlocking<Unit> {
            recorder().crash("one")
            val second = recorder().crash("two")
            val repository = repository(recorder())
            val viewModel = prompt(repository)
            assertTrue(viewModel.await { it.prompt != null }.holdsLaunchDialogs)
            viewModel.view()
            assertEquals(listOf(second.id), viewed.map { it.id })
            assertEquals(CrashPromptUiState(null, holdsLaunchDialogs = false), viewModel.uiState.value)
            withTimeout(10_000) { while (repository.pendingCrashReports().isNotEmpty()) kotlinx.coroutines.delay(10) }
            // The next launch stays quiet
            assertNull(prompt(repository(recorder())).await { !it.holdsLaunchDialogs }.prompt)
        }

    @Test
    fun waitsForOnboardingWithoutHoldingOthers() =
        runBlocking<Unit> {
            recorder().crash("one")
            busy.value = true
            val viewModel = prompt(repository(recorder()))
            assertNull(viewModel.await { !it.holdsLaunchDialogs }.prompt)
            busy.value = false
            assertNotNull(viewModel.await { it.prompt != null })
        }

    @Test
    fun nonFatalProblemsAndUncleanExitsDoNotAsk() =
        runBlocking<Unit> {
            recorder().crash("caught", fatal = false)
            assertNull(prompt(repository(recorder())).await { !it.holdsLaunchDialogs }.prompt)
        }

    @Test
    fun asksWhenTheSystemReportsACrashLater() =
        runBlocking<Unit> {
            val old = recorder().also { it.flush() }
            val current = recorder()
            val viewModel = prompt(repository(current))
            assertNull(viewModel.await { !it.holdsLaunchDialogs }.prompt)

            fun report(session: String) =
                assertNotNull(
                    current.recordCrash(CrashKind.Native, "SIGSEGV", "", "#00 pc 01 /lib/a.so (f+1)", "main", true, session, clock),
                )
            report(old.sessionId)
            assertNotNull(viewModel.await { it.prompt != null })
            viewModel.dismiss()
            assertNull(viewModel.uiState.value.prompt)
        }

    private class FakeShare : ShareService {
        var shared: Path? = null

        override fun share(
            url: String,
            title: String,
        ) = Unit

        override suspend fun shareFile(
            file: Path,
            title: String,
            mimeType: String,
        ): ShareFileResult {
            shared = file
            return ShareFileResult.ShareSheetShown
        }
    }

    @Test
    @Suppress("LongMethod")
    fun reportsWithPreviewZipAndDuplicateCheck() =
        runBlocking<Unit> {
            val crash = recorder().crash("boom")
            val repository = repository(recorder())
            val opened = mutableListOf<String>()
            var browserWorks = false
            val searches = mutableListOf<String>()
            val github =
                GitHubClient(
                    HttpClient(
                        MockEngine { request ->
                            searches += request.url.toString()
                            respond("""{"items":[{"number":7,"title":"Same","state":"open","body":"${crash.signature}"}]}""")
                        },
                    ),
                    GitHubCacheStore(PreferenceDataStoreFactory.createWithPath(scope = scope) { base.toOkioPath() / "github.preferences_pb" }),
                )
            val share = FakeShare()
            val viewModel =
                IssueReportViewModel(
                    repository,
                    controller,
                    ExistingIssueFinder(github),
                    share,
                    ExportFolder { base.toOkioPath() / "export" },
                    openUrl = {
                        opened += it
                        browserWorks
                    },
                    canShare = true,
                )

            suspend fun await(condition: (IssueReportUiState) -> Boolean) = withTimeout(10_000) { viewModel.uiState.first(condition) }

            val prompt = prompt(repository)
            prompt.await { it.prompt != null }
            prompt.report()
            assertEquals(ReportTarget.Crash(crash.id), controller.target.value)
            assertTrue(prompt.uiState.value.holdsLaunchDialogs)

            val fields = await { it.visible && !it.loading }.fields
            assertEquals("Crash: ${crash.title}", fields.title.text.toString())
            viewModel.review()
            assertTrue(viewModel.uiState.value.descriptionMissing)
            fields.whatHappened.setTextAndPlaceCursorAtEnd("I pressed play")
            viewModel.review()
            val preview = assertNotNull(viewModel.uiState.value.preview)
            assertEquals("I pressed play", preview.fields[IssueField.CurrentBehavior])
            assertTrue(crash.signature in preview.fields.getValue(IssueField.Logs))
            assertTrue(searches.isEmpty() && opened.isEmpty(), "nothing is sent before the user says so")

            viewModel.shareFile()
            await { !it.exporting }
            ZipFile(assertNotNull(share.shared).toFile()).use { zip ->
                val names =
                    zip
                        .entries()
                        .asSequence()
                        .map { it.name }
                        .toList()
                assertTrue("description.txt" in names && "crashes/${crash.id}.txt" in names && names.any { it.startsWith("logs/") }, "$names")
            }

            viewModel.openOnGitHub()
            assertEquals(7, await { it.existingIssue != null && !it.opening }.existingIssue?.number)
            assertTrue(opened.isEmpty())
            assertEquals(1, searches.size)
            viewModel.openOnGitHub()
            assertEquals(listOf(preview.url), opened)
            assertEquals(ReportNotice.BrowserFailed, viewModel.uiState.value.notice)
            viewModel.copyLink()
            assertEquals(preview.url, viewModel.copyRequests.first())

            // The browser never opened, so the text is still there
            controller.close()
            assertFalse(await { !it.visible }.visible)
            controller.open(ReportTarget.Crash(crash.id))
            assertEquals(
                "I pressed play",
                await { it.visible && !it.loading }
                    .fields.whatHappened.text
                    .toString(),
            )

            // Reported from the log viewer, it is still that crash
            controller.open(ReportTarget.Session(crash.sessionId))
            assertEquals(
                "Crash: ${crash.title}",
                await { it.isCrash && !it.loading }
                    .fields.title.text
                    .toString(),
            )
            fields.whatHappened.setTextAndPlaceCursorAtEnd("From the log")
            viewModel.review()
            assertTrue(crash.signature in assertNotNull(viewModel.uiState.value.preview).fields.getValue(IssueField.Logs))
            share.shared = null
            viewModel.shareFile()
            await { !it.exporting }
            ZipFile(assertNotNull(share.shared).toFile()).use { assertNotNull(it.getEntry("crashes/${crash.id}.txt")) }

            browserWorks = true
            searches.clear()
            viewModel.openOnGitHub()
            await { it.existingIssue != null && !it.opening }
            viewModel.openOnGitHub()
            assertEquals(ReportNotice.BrowserOpened, await { it.notice != null }.notice)
            controller.close()
            controller.open(ReportTarget.Session(crash.sessionId))
            assertEquals(
                "",
                await { it.visible && !it.loading }
                    .fields.whatHappened.text
                    .toString(),
            )
        }
}
