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

import co.touchlab.kermit.Severity
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.spotube.spotube.core.diagnostics.BreadcrumbType
import org.spotube.spotube.core.diagnostics.CrashKind
import org.spotube.spotube.core.diagnostics.CrashReport
import org.spotube.spotube.core.diagnostics.LogEntry
import org.spotube.spotube.core.diagnostics.LogSession
import org.spotube.spotube.core.diagnostics.SessionEnd
import org.spotube.spotube.core.diagnostics.SessionLog
import org.spotube.spotube.core.network.github.GitHubClient
import org.spotube.spotube.core.network.github.testGitHubCacheStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class IssueReportTest {
    private val info = mapOf(
        "app" to "6.2.0 (49)", "channel" to "nightly", "os" to "Android 14 (API 34)", "architecture" to "arm64-v8a",
        "device" to "Google Pixel 8", "install source" to "GitHub release", "plugins" to "YouTube 1.0")
    private val time = 1_766_000_000_000L

    private fun crash(kind: CrashKind = CrashKind.Exception, trace: String = "java.lang.Error: boom\n\tat a.B.c(D.kt:1)\n\n") = CrashReport(
        "crash-1", "s1", time, kind, true, "main", "java.lang.Error", "boom", trace, "1234abcd", "Error in B.c", info)

    private fun session(end: SessionEnd, entries: List<LogEntry> = emptyList()) =
        SessionLog(LogSession("s1", time - 5_000, 10, info, end), entries)

    private fun entry(at: Long, severity: Severity, message: String, breadcrumb: BreadcrumbType? = null, throwable: String? = null) =
        LogEntry(at, severity, "Tag", message, throwable, breadcrumb)

    @Test
    fun aCrashFillsInWhatTheUserCannotKnow() {
        val draft = issueDraft(IssueDescription("", "It broke\nbadly"), crash(), session(SessionEnd.Crashed))
        assertEquals("It broke", draft.title)
        assertEquals("Android 14 (API 34), arm64-v8a", draft.operatingSystem)
        assertEquals("6.2.0 (49) nightly", draft.version)
        assertEquals(InstallSource.GitHubActions, draft.installSource)
        assertEquals("device: Google Pixel 8\ninstall source: GitHub release\nplugins: YouTube 1.0", draft.additionalInfo)
        assertEquals("java.lang.Error: boom\n at a.B.c(D.kt:1)", draft.stackTrace)
        assertTrue(draft.crashSummary.startsWith("Crash signature: 1234abcd\n"))
        assertTrue("boom" !in draft.crashSummary)
        assertTrue(issueDraft(IssueDescription("", "x"), crash(trace = "#00 pc 01 lib.so"), null).crashSummary.endsWith("java.lang.Error: boom"))
    }

    @Test
    fun onlyRealCrashesAreCalledACrash() {
        assertEquals("Crash: Error in B.c", suggestedIssueTitle(crash(), null))
        assertEquals("App stops responding: Error in B.c", suggestedIssueTitle(crash(CrashKind.NotResponding), null))
        assertEquals("App closed unexpectedly", suggestedIssueTitle(null, session(SessionEnd.Unexpected)))
        assertEquals("", suggestedIssueTitle(null, session(SessionEnd.Running)))
    }

    @Test
    fun logLinesStopAtTheCrashAndLeaveOutDebug() {
        val entries = listOf(
            entry(time - 3_000, Severity.Debug, "noise"),
            entry(time - 2_000, Severity.Info, "Home", BreadcrumbType.Screen),
            entry(time - 1_000, Severity.Warn, "two\nlines", throwable = "E: x\n\tat 1\n\tat 2\n\tat 3"),
            entry(time + 60_000, Severity.Error, "later"))
        assertEquals(listOf("Home", "two lines"), relevantLogLines(entries, time).filter { "Tag: " in it }.map { it.substringAfter("Tag: ") })
        assertEquals(5, relevantLogLines(entries, time).size)
        assertTrue(relevantLogLines(entries, null).last().endsWith("later"))
        assertTrue(relevantLogLines(entries.take(1), null).single().endsWith("D Tag: noise"))
    }

    @Test
    fun installSourcesAreOnlyFilledInWhenSure() {
        for (source in InstallSource.entries) assertEquals(source, installSourceOf(source.option, nightly = false))
        assertEquals(InstallSource.Aur, installSourceOf("aur (spotube-bin)", false))
        assertEquals(InstallSource.PlayStore, installSourceOf("com.android.vending", false))
        assertEquals(InstallSource.GitHubReleases, installSourceOf("github", false))
        assertNull(installSourceOf("AppImage", false))
        assertNull(installSourceOf("restaurant", false))
        assertNull(installSourceOf(null, true))
    }

    // ---- existing issues ---------------------------------------------------------------------------------------------

    private val requests = mutableListOf<HttpRequestData>()

    private suspend fun TestScope.find(
        signature: String = "1234abcd",
        timeout: Duration = 5.seconds,
        answer: suspend MockRequestHandleScope.() -> HttpResponseData,
    ): ExistingIssue? {
        val github = GitHubClient(HttpClient(MockEngine { requests += it; answer() }), testGitHubCacheStore())
        // On a real clock: the engine has its own threads, so virtual time would run into the timeout at once
        return withContext(Dispatchers.Default) { ExistingIssueFinder(github, timeout).find(signature) }
    }

    @Test
    fun prefersAnOpenIssueThatReallyHasTheSignature() = runTest {
        val issue = find {
            respond("""{"total_count":3,"items":[
                {"number":9,"title":"other","state":"open","body":"something else"},
                {"number":5,"title":"closed","state":"closed","body":"x 1234abcd"},
                {"number":3,"title":"open","state":"open","body":"Crash signature: 1234abcd"},
                {"number":2,"title":"no body","state":"open","body":null}]}""")
        }
        assertEquals(ExistingIssue(3, "open", isOpen = true), issue)
        assertEquals("https://github.com/team-spotube/spotube/issues/3", issue?.url)
        val request = requests.single().url
        assertEquals("api.github.com", request.host)
        assertEquals("repo:team-spotube/spotube is:issue in:body \"1234abcd\"", request.parameters["q"])
    }

    @Test
    fun failuresAndSlowAnswersNeverBlockTheReport() = runTest {
        assertNull(find { respondError(HttpStatusCode.InternalServerError) })
        assertNull(find { respond("not json") })
        assertNull(find { error("offline") })
        assertNull(find(timeout = 200.milliseconds) { awaitCancellation() })
        assertEquals(4, requests.size)
        requests.clear()
        assertNull(find("x\" repo:other/repo") { respond("{}") })
        assertEquals(0, requests.size)
    }
}
