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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppleCrashesTest {
    private fun metricKitJson(signal: Int, extra: String = "") = """
        {"version":"1.0.0",
         "callStackTree":{"callStackPerThread":true,"callStacks":[
           {"threadAttributed":false,"callStackRootFrames":[{"binaryName":"idle","offsetIntoBinaryTextSegment":1,"address":2}]},
           {"threadAttributed":true,"callStackRootFrames":[
             {"binaryUUID":"70B89F27","offsetIntoBinaryTextSegment":4660,"sampleCount":1,"binaryName":"My App","address":74565,
              "subFrames":[{"binaryUUID":"AAAA","offsetIntoBinaryTextSegment":255,"binaryName":"UIKitCore","address":9}]}]}]},
         "diagnosticMetaData":{"signal":$signal,"exceptionType":1,"exceptionCode":0,"terminationReason":"Namespace SIGNAL, Code 0xb"$extra}}
    """.trimIndent()

    @Test
    fun readsTheCrashedThreadOfAMetricKitDiagnostic() {
        val parsed = assertNotNull(parseMetricKitCrash(metricKitJson(11)))
        assertFalse(parsed.aborted)
        assertEquals("SIGSEGV", parsed.crash.exceptionType)
        assertEquals("Namespace SIGNAL, Code 0xb; exception type 1, code 0", parsed.crash.message)
        assertEquals(
            """
            #00 pc 0000000000001234  My_App (My_App 0x1234)
            #01 pc 00000000000000ff  UIKitCore (UIKitCore 0xff)

            My_App 70B89F27
            UIKitCore AAAA
            """.trimIndent(), parsed.crash.stackTrace)
    }

    @Test
    fun namesTheObjectiveCExceptionWhenThereIsOne() {
        val reason = ""","objectiveCexceptionReason":{"exceptionName":"NSRangeException","composedMessage":"index 5 beyond bounds"}"""
        val parsed = assertNotNull(parseMetricKitCrash(metricKitJson(6, reason)))
        assertTrue(parsed.aborted)
        assertEquals("NSRangeException", parsed.crash.exceptionType)
        assertTrue(parsed.crash.message.startsWith("index 5 beyond bounds"))
    }

    @Test
    fun ignoresWhatIsNotACrashDiagnostic() {
        assertNull(parseMetricKitCrash("nonsense"))
        assertNull(parseMetricKitCrash("[]"))
        assertNull(parseMetricKitCrash("{}"))
    }

    @Test
    fun nsExceptionSignatureDoesNotDependOnAddresses() {
        fun trace(address: String) = nsExceptionStackTrace(listOf(
            "0   CoreFoundation                      $address __exceptionPreprocess + 164",
            "1   libobjc.A.dylib                     $address objc_exception_throw + 60",
            "2   Spotube                             $address -[Player play:] + 12"))
        assertEquals("#00 pc 00000001803d4a48  CoreFoundation (__exceptionPreprocess+164)", trace("0x00000001803d4a48").lines().first())
        assertEquals(
            CrashFingerprint.of("NSRangeException", trace("0x00000001803d4a48")).signature,
            CrashFingerprint.of("NSRangeException", trace("0x0000000102222222")).signature)
    }

    private fun session(id: String, startedAtMs: Long, end: SessionEnd) = LogSession(id, startedAtMs, 0, emptyMap(), end)

    private val running = session("now", 400, SessionEnd.Running)

    @Test
    fun metricKitCrashGoesToTheSessionThatStopped() {
        val sessions = listOf(running, session("c", 300, SessionEnd.Unexpected), session("b", 200, SessionEnd.Clean))
        assertEquals("c", sessionOfMetricKitCrash(sessions, 350, 350, aborted = false))
        // Delivered with the time of the launch that got it
        assertEquals("c", sessionOfMetricKitCrash(sessions, 410, 410, aborted = false))
        assertNull(sessionOfMetricKitCrash(listOf(running), 0, 500, aborted = false))
    }

    @Test
    fun abortAfterOurOwnReportIsNotReportedAgain() {
        val sessions = listOf(
            running, session("c", 300, SessionEnd.Background), session("b", 200, SessionEnd.Crashed), session("a", 100, SessionEnd.Unexpected))
        assertNull(sessionOfMetricKitCrash(sessions, 0, 500, aborted = true))
        assertEquals("a", sessionOfMetricKitCrash(sessions, 0, 500, aborted = false))
        assertEquals("c", sessionOfMetricKitCrash(sessions, 320, 380, aborted = true))
    }
}
