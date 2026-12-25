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

package org.spotube.spotube.core.diagnostics

import co.touchlab.kermit.Severity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class LogFormatTest {
    private fun encode(vararg entries: LogEntry) = buildString { entries.forEach { LogFormat.appendEntry(this, it) } }

    @Test
    fun entriesSurviveARoundTrip() {
        val entries = listOf(
            LogEntry(1_700_000_000_000, Severity.Info, "Player", "started"),
            LogEntry(1_700_000_000_120, Severity.Error, "Server", "first\n\n    ! third", "java.lang.X: a\n\tat b.c(D.kt:1)"),
            LogEntry(1_700_000_001_007, Severity.Info, "Screen", "Home", breadcrumb = BreadcrumbType.Screen),
            LogEntry(1_700_000_001_008, Severity.Debug, "", ""))
        assertEquals(entries, LogFormat.parseEntries(encode(*entries.toTypedArray())))
    }

    @Test
    fun hostileTagsAndControlCharactersCannotForgeLines() {
        val parsed = LogFormat.parseEntries(encode(
            LogEntry(0, Severity.Warn, "#Screen]\n# exit: clean", "a\r\n2023-11-14T22:13:20.000Z E [Fake] b\u0000c")))
        assertEquals(1, parsed.size)
        assertNull(parsed[0].breadcrumb)
        assertEquals("a\n2023-11-14T22:13:20.000Z E [Fake] b c", parsed[0].message)
    }

    @Test
    fun damagedTextIsSkipped() {
        val good = encode(LogEntry(5, Severity.Info, "T", "ok", "trace"))
        val text = "    | orphan\n" + good + "\u0000\u0000\uFFFD\n2023-11-14T99:99:99.000Z I [T] bad date\n" + good.dropLast(12) + "\n2023-11-1"
        val parsed = LogFormat.parseEntries(text)
        assertEquals(listOf("ok", "ok"), parsed.map { it.message })
        assertEquals("trace", parsed[0].throwable)
        assertEquals(emptyList(), LogFormat.parseEntries(""))
    }

    @Test
    fun crashReportsSurviveARoundTrip() {
        val report = CrashReport("crash-a-1", "a", 1_700_000_000_000, CrashKind.Native, false, "main", "x.Y", "went: wrong",
            "x.Y: went: wrong\n\tat a.b(C.kt:1)", "0011aabb", "Y in b", mapOf("app" to "6.2.0 (49)", "install source" to "deb"))
        assertEquals(report, CrashReport.decode(report.id, report.encode()))
        assertNull(CrashReport.decode("x", "something else"))
        assertEquals("x.Y", CrashReport.decode("x", report.encode().substringBefore("message"))?.exceptionType)
    }

    @Test
    fun signatureIgnoresLineNumbersMessagesAndGeneratedNames() {
        fun trace(line: Int, lambda: Int, method: String = "load") = """
            java.lang.IllegalStateException: failed for id $line
            	at kotlin.UStringsKt.error(Strings.kt:$line)
            	at org.spotube.spotube.QueueViewModel${'$'}$method${'$'}$lambda.invokeSuspend(QueueViewModel.kt:$line)
            	at org.spotube.spotube.QueueViewModel.access${'$'}run(QueueViewModel.kt:$line)
        """.trimIndent()
        val a = CrashFingerprint.of("java.lang.IllegalStateException", trace(10, 1))
        val b = CrashFingerprint.of("java.lang.IllegalStateException", trace(99, 3))
        assertEquals(a.signature, b.signature)
        assertEquals(8, a.signature.length)
        assertEquals("IllegalStateException in QueueViewModel.load", a.title)
        assertNotEquals(a.signature, CrashFingerprint.of("java.lang.IllegalStateException", trace(10, 1, "save")).signature)
    }

    @Test
    fun fingerprintUsesTheRootCauseAndReadsNativeFrames() {
        val nested = "java.lang.RuntimeException: outer\n\tat org.spotube.spotube.Outer.run(O.kt:1)\n" +
            "\tSuppressed: X\n\t\tat org.spotube.spotube.Noise.x(N.kt:1)\n" +
            "Caused by: java.io.IOException: inner\n\tat okio.Foo.read(F.kt:2)\n\t... 3 more"
        assertEquals("IOException in Outer.run", CrashFingerprint.of("java.lang.RuntimeException", nested).title)

        val ios = "kotlin.IllegalStateException: x\n" +
            "    at 0   ComposeApp   0x104a kfun:kotlin.Throwable#<init>(kotlin.String?){} + 12\n" +
            "    at 1   ComposeApp   0x104b kfun:org.spotube.spotube.Player#play(){} + 88 (/x/Player.kt:3:1)"
        assertEquals("IllegalStateException in Player.play", CrashFingerprint.of("kotlin.IllegalStateException", ios).title)
        assertEquals("SIGSEGV in decode", CrashFingerprint.of("SIGSEGV", "#00 pc 0001f2  /lib/libx.so (decode+12)").title)
        assertEquals("SIGSEGV", CrashFingerprint.of("SIGSEGV", "").title)
    }
}
