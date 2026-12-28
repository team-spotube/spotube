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

import co.touchlab.kermit.Severity
import org.spotube.spotube.core.diagnostics.BreadcrumbType
import org.spotube.spotube.core.diagnostics.CrashKind
import org.spotube.spotube.core.diagnostics.CrashReport
import org.spotube.spotube.core.diagnostics.LogEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class LogRowsTest {
    private fun entry(message: String, severity: Severity = Severity.Info, tag: String = "T", time: Long = 0, throwable: String? = null) =
        LogEntry(time, severity, tag, message, throwable)

    private fun crash(time: Long, signature: String = "0badcafe") = CrashReport(
        id = "crash-s-1", sessionId = "s", timestampMs = time, kind = CrashKind.Exception, fatal = true, threadName = "main",
        exceptionType = "a.B", message = "boom", stackTrace = "a.B: boom\n\tat c.d(E.kt:1)", signature = signature,
        title = "B in c.d", info = emptyMap())

    @Test
    fun filtersCombine() {
        val filter = LogFilter(query = " Timeout ", level = LogLevelFilter.Warnings, tag = "Http")
        assertTrue(filter.matches(entry("timeout", Severity.Warn, "Http")))
        assertTrue(filter.matches(entry("failed", Severity.Error, "Http", throwable = "java.net.SocketTimeoutException")))
        assertFalse(filter.matches(entry("timeout", Severity.Info, "Http")))
        assertFalse(filter.matches(entry("timeout", Severity.Error, "Player")))
        assertFalse(filter.matches(entry("other", Severity.Error, "Http")))
        assertFalse(LogFilter(query = "  ").isActive)
        val screen = LogEntry(0, Severity.Info, "Screen", "Home", breadcrumb = BreadcrumbType.Screen)
        assertTrue(LogFilter(timelineOnly = true).matches(screen))
        assertFalse(LogFilter(timelineOnly = true).matches(entry("Home")))
    }

    @Test
    fun appendedRowsAreFilteredLikeAFullPass() {
        val errors = LogFilter(level = LogLevelFilter.Errors)
        val first = LoadedLog.of("s", listOf(entry("a", Severity.Error), entry("b")))
        val second = first.append(listOf(entry("c"), entry("d", Severity.Error, tag = "New")))
        assertEquals(listOf("New", "T"), second.tags)
        assertEquals(listOf(0L, 1L, 2L, 3L), second.rows.map { it.id })
        val filtered = FilteredLog.Empty.next(first, errors).next(second, errors)
        assertEquals(listOf("a", "d"), filtered.rows.map { it.entry.message })
        // Nothing new passes: the same list, so the UI has nothing to do
        assertSame(filtered.rows, filtered.next(second.append(listOf(entry("e"))), errors).rows)
        assertEquals(4, filtered.next(second, LogFilter()).rows.size)
        assertEquals(emptyList(), filtered.next(null, errors).rows)
    }

    @Test
    fun aLongRunningViewDropsTheOldestRowsButKeepsIds() {
        val errors = LogFilter(level = LogLevelFilter.Errors)
        val log = LoadedLog.of("s", List(8) { entry("$it", Severity.Error) })
        val trimmed = log.append(List(4) { entry("${8 + it}", Severity.Error) }, maxRows = 10)
        assertEquals((5L..11L).toList(), trimmed.rows.map { it.id })
        assertNotEquals(log.generation, trimmed.generation)
        assertEquals(trimmed.rows, FilteredLog.Empty.next(log, errors).next(trimmed, errors).rows)
    }

    @Test
    fun crashReportsReplaceTheirLogLine() {
        val entries = listOf(
            entry("before", time = 1),
            entry("B in c.d (0badcafe) on thread main", Severity.Assert, "Crash", time = 5),
            entry("after", time = 6))
        val merged = mergeCrashReports(entries, listOf(crash(time = 5)))
        assertEquals(listOf("before", "B in c.d: boom", "after"), merged.map { it.message })
        assertEquals("a.B: boom", LogRow(0, merged[1]).traceSummary)
        // One the system only told about later has no line, and may be newer than all entries
        assertEquals("B in c.d: boom", mergeCrashReports(entries, listOf(crash(time = 9, signature = "11111111"))).last().message)
        assertEquals("B in c.d: boom", mergeCrashReports(emptyList(), listOf(crash(time = 9))).single().message)
    }

    @Test
    fun copyingKeepsTheNewestThatFit() {
        val rows = List(10) { LogRow(it.toLong(), entry("message $it")) }
        val (all, count) = rows.newestAsText(10_000)
        assertEquals(10, count)
        assertTrue(all.indexOf("message 0") in 0..<all.indexOf("message 9"))
        val (some, fitting) = rows.newestAsText(all.length / 2)
        assertEquals(5, fitting)
        assertFalse("message 4" in some)
        assertTrue("message 9" in some)
        assertEquals("" to 0, emptyList<LogRow>().newestAsText(10))
    }

    @Test
    fun liveEntriesCompareEqualToTheFile() {
        val live = entry("a\r\nb\u0000", Severity.Error, tag = "x]y", throwable = "trace\n\n")
        val written = live.asWritten()
        assertEquals(entry("a\nb ", Severity.Error, tag = "x_y", throwable = "trace"), written)
        assertEquals(written, written.asWritten())
        assertNull(LogRow(0, entry("plain")).traceSummary)
    }
}
