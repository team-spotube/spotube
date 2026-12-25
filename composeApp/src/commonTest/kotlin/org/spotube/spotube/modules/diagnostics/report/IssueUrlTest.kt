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

import io.ktor.http.Url
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IssueUrlTest {
    private val trace = "java.lang.IllegalStateException: boom\n" + (1..2_000).joinToString("\n") { " at org.spotube.Foo$it.bar(Foo.kt:$it)" }
    private val lines = (1..5_000).map { "10:15:00 I Tag: entry number $it" }

    private fun draft(
        what: String = "It crashed",
        expected: String = "",
        steps: String = "",
        summary: String = "Crash signature: 1234abcd",
        trace: String = "",
        lines: List<String> = emptyList(),
        title: String = "Crash: X in Y",
        info: String = "",
    ) = IssueDraft(title, what, expected, steps, summary, trace, lines, "Linux 6.1", "6.2.0 (49)", InstallSource.Flathub, info)

    private fun build(draft: IssueDraft): IssueUrl = IssueUrlBuilder.build(draft).also { issue ->
        assertTrue(issue.url.length <= IssueUrlBuilder.MAX_URL_LENGTH, "${issue.url.length}")
        val login = IssueUrlBuilder.loginUrlLength(issue.url)
        assertTrue(login <= IssueUrlBuilder.MAX_LOGIN_URL_LENGTH, "$login")
        // The counted length must be the real one
        assertEquals(("https://github.com/login?return_to=" + IssueUrlBuilder.encode(issue.url)).length, login)
        // The preview is exactly what GitHub reads back
        val parameters = Url(issue.url).parameters
        assertEquals("bug_report.yml", parameters["template"])
        assertEquals(issue.title, parameters["title"])
        for (field in IssueField.entries) assertEquals(issue.fields[field], parameters[field.id], field.id)
        assertEquals(2 + issue.fields.size, parameters.names().size)
    }

    private val IssueUrl.logs get() = fields.getValue(IssueField.Logs)

    @Test
    fun encodesEverythingThatIsNotPlainAscii() {
        assertEquals("a-b_c.d~+%2B%26%3D%23%25%0A", IssueUrlBuilder.encode("a-b_c.d~ +&=#%\n"))
        assertEquals("%C3%A9%E0%A6%AC%F0%9F%98%80", IssueUrlBuilder.encode("éব😀"))
        val issue = build(draft(what = "Ünïcödé বাংলা 日本語 😀 & more=stuff #1 100%+", title = "ছবি 😀"))
        assertEquals("Ünïcödé বাংলা 日本語 😀 & more=stuff #1 100%+", issue.fields[IssueField.CurrentBehavior])
        assertFalse(issue.shortened)
    }

    @Test
    fun shortReportsAreComplete() {
        val issue = build(draft(expected = "Music", steps = "1. a\n2. b", trace = "E: x\n at a.b", lines = listOf("l1", "l2"), info = "device: X"))
        assertFalse(issue.shortened)
        assertEquals(
            "<details>\n<summary>Logs</summary>\n\n```\nCrash signature: 1234abcd\n\nE: x\n at a.b\n\nl1\nl2\n```\n</details>", issue.logs)
        assertEquals("```\ndevice: X\n```", issue.fields[IssueField.AdditionalInfo])
        assertEquals("Flathub (Flatpak)", issue.fields[IssueField.InstallSource])
    }

    @Test
    fun emptyFieldsAreLeftOutButTheRequiredLogIsNot() {
        val issue = build(IssueDraft(title = " ", currentBehavior = "x"))
        assertEquals(setOf(IssueField.CurrentBehavior, IssueField.Logs), issue.fields.keys)
        assertTrue("No log was recorded." in issue.logs)
        assertEquals("Bug report", issue.title)
    }

    @Test
    fun longLogsKeepTheTopOfTheTraceAndTheNewestLines() {
        val issue = build(draft(what = "My words", trace = trace, lines = lines))
        assertTrue(issue.shortened)
        assertEquals("My words", issue.fields[IssueField.CurrentBehavior])
        assertTrue("Crash signature: 1234abcd\n\njava.lang.IllegalStateException: boom\n at org.spotube.Foo1.bar" in issue.logs)
        assertTrue("entry number 5000\n```\n</details>" in issue.logs)
        assertFalse("entry number 1\n" in issue.logs)
        assertFalse("Foo2000." in issue.logs)
        // Uses the room it has
        assertTrue(IssueUrlBuilder.loginUrlLength(issue.url) > IssueUrlBuilder.MAX_LOGIN_URL_LENGTH - 400)
    }

    @Test
    fun aShortTraceLeavesItsRoomToTheLog() {
        val alone = build(draft(lines = lines)).logs.lines().size
        val withTrace = build(draft(trace = "E: x\n at a.b", lines = lines)).logs.lines().size
        assertTrue(alone - withTrace < 5, "$alone $withTrace")
    }

    @Test
    fun neverExceedsTheLimitOrSplitsAnEmoji() {
        for (unit in listOf("😀", "a😀", "ab😀", "ব", "é", "x", "%", "\n", " ", "`", "@a", "```\n", "~~~~~\n", "a b\n")) {
            val long = unit.repeat(9_000)
            val issue = build(IssueDraft(long, long, long, long, long, long, listOf(long, long), long, long, InstallSource.GitHubActions, long))
            assertEquals(unit.isNotBlank(), issue.shortened)
            assertFalse(issue.url.contains("%EF%BF%BD"), "broken character with $unit")
            for (text in issue.fields.values + issue.title) assertEquals(text, text.encodeToByteArray().decodeToString())
        }
    }

    @Test
    fun loneSurrogatesAndControlCharactersAreReplaced() {
        val issue = build(draft(what = "a\uD83Db\u0000c\uDE00", lines = listOf("x\u001B[0m")))
        assertEquals("a\uFFFDb c\uFFFD", issue.fields[IssueField.CurrentBehavior])
        assertTrue("x [0m" in issue.logs)
    }

    @Test
    fun logTextStaysInItsCodeBlockAndNotifiesNobody() {
        val evil = listOf("```", "</details>", "`````` @KRTirtho and @team-spotube/core", "~~~", "mail a@b.c")
        val issue = build(draft(summary = "sig ``` @x", trace = "```\n@y", lines = evil, info = "plugins: ```\n@KRTirtho"))
        // Only the opening and the closing fence are left
        assertEquals(2, Regex("```").findAll(issue.logs).count())
        assertTrue(issue.logs.endsWith("\n```\n</details>"))
        assertEquals(2, Regex("```").findAll(issue.fields.getValue(IssueField.AdditionalInfo)).count())
        for (field in listOf(IssueField.Logs, IssueField.AdditionalInfo)) {
            assertFalse(Regex("@[A-Za-z0-9]").containsMatchIn(issue.fields.getValue(field)))
        }
    }

    @Test
    fun anOpenCodeBlockOfTheUserIsClosed() {
        assertEquals("look:\n```\nerror\n```", build(draft(what = "look:\n```\nerror")).fields[IssueField.CurrentBehavior])
        assertEquals("a\n~~~~x\n~~~".replace("~~~~", "~~~"), build(draft(what = "a\n~~~~x")).fields[IssueField.CurrentBehavior])
        assertEquals("```\nx\n```", build(draft(what = "```\nx\n```")).fields[IssueField.CurrentBehavior])
        // Cutting the text removes its closing fence
        val cut = build(draft(what = "```\n" + "word word\n".repeat(3_000) + "```"))
        assertTrue(cut.fields.getValue(IssueField.CurrentBehavior).endsWith("(shortened)\n```"))
    }

    @Test
    fun aLongDescriptionStillLeavesRoomForLogs() {
        val issue = build(draft(what = "word ".repeat(5_000), steps = "tap play", trace = trace, lines = lines))
        assertEquals("tap play", issue.fields[IssueField.Steps])
        assertTrue("org.spotube.Foo1.bar" in issue.logs)
        assertTrue("entry number 5000" in issue.logs)
    }
}
