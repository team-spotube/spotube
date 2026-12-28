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

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import co.touchlab.kermit.Logger
import co.touchlab.kermit.Severity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.ByteString.Companion.decodeHex
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toOkioPath
import okio.Path.Companion.toPath
import okio.SYSTEM
import okio.Sink
import org.spotube.spotube.core.zip.readZipEntryCapped
import java.nio.file.Files
import java.util.zip.ZipFile
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DiagnosticsRecorderTest {
    private val fs = FileSystem.SYSTEM
    private val base = Files.createTempDirectory("spotube-diagnostics").toFile()
    private val dir = base.toOkioPath() / "diagnostics"
    private val scopes = mutableListOf<CoroutineScope>()
    private var clock = 1_766_000_000_000L

    @AfterTest
    fun cleanup() {
        scopes.forEach { it.cancel() }
        base.deleteRecursively()
    }

    private fun recorder(
        limits: DiagnosticsLimits = DiagnosticsLimits(),
        info: Map<String, String> = mapOf("app" to "6.2.0 (49)", "state" to "foreground"),
        fileSystem: FileSystem = fs,
        running: Boolean = true,
    ): DiagnosticsRecorder {
        clock += 60_000 // Launches a minute apart
        val scope = CoroutineScope(Dispatchers.IO).also { scopes += it }
        if (!running) scope.cancel()
        return DiagnosticsRecorder(dir, info, LogRedactor(), limits, fileSystem, { clock }, scope)
    }

    private fun repository(recorder: DiagnosticsRecorder?): DiagnosticsRepository {
        val scope = CoroutineScope(Dispatchers.IO).also { scopes += it }
        val store = PreferenceDataStoreFactory.createWithPath(scope = scope) { base.toOkioPath() / "store${clock}.preferences_pb" }
        return DiagnosticsRepository(store, recorder = { recorder })
    }

    private fun sessionPath(id: String): Path = dir / "session-$id.log"

    private suspend fun waitFor(what: String, condition: () -> Boolean) = withTimeout(10_000) {
        while (!condition()) delay(10)
        what
    }

    @Test
    fun entriesReachTheDiskOnTheirOwnAndRedacted() = runBlocking {
        val recorder = recorder()
        recorder.record(Severity.Warn, "Http", "GET https://x.com/a?token=abc", IllegalStateException("password=hunter2"))
        waitFor("warning on disk") { fs.exists(sessionPath(recorder.sessionId)) && "Http" in fs.read(sessionPath(recorder.sessionId)) { readUtf8() } }
        val log = assertNotNull(recorder.readSession(recorder.sessionId))
        assertEquals("GET https://x.com/a?<redacted>", log.entries.single().message)
        assertTrue(log.entries.single().throwable!!.startsWith("java.lang.IllegalStateException: password=<redacted>"))
        assertTrue(log.session.isCurrent)
        assertEquals("6.2.0 (49)", log.session.info["app"])
        assertEquals(clock / 1000, log.session.startedAtMs / 1000)
    }

    @Test
    fun overflowIsCountedAndNeverBlocks() = runBlocking {
        val recorder = recorder(DiagnosticsLimits(queueCapacity = 10), running = false)
        repeat(25) { recorder.record(Severity.Info, "T", "entry $it") }
        assertTrue(recorder.flushBlocking())
        val messages = recorder.readSession(recorder.sessionId)!!.entries.map { it.message }
        assertEquals(List(10) { "entry $it" }, messages.take(10))
        assertTrue(messages.last().startsWith("15 log entries were dropped"))
    }

    @Test
    fun aFullSessionDropsItsOldestEntriesButKeepsTheHeader() = runBlocking {
        val limits = DiagnosticsLimits(maxSessionBytes = 20_000, keptAfterTrimBytes = 8_000)
        val recorder = recorder(limits)
        repeat(1_000) {
            recorder.record(Severity.Info, "T", "entry $it " + "x".repeat(50))
            if (it % 50 == 0) recorder.flush()
        }
        recorder.updateInfo(mapOf("plugins" to "YouTube 1.0"))
        recorder.flush()
        val log = recorder.readSession(recorder.sessionId)!!
        assertTrue(log.session.sizeBytes < 30_000, "${log.session.sizeBytes}")
        assertTrue(log.entries.last().message.startsWith("entry 999 "))
        assertTrue(log.entries.any { "removed to save space" in it.message })
        assertEquals("6.2.0 (49)", log.session.info["app"])
        assertEquals("YouTube 1.0", log.session.info["plugins"])
        assertFalse(fs.list(dir).any { it.name.endsWith(".tmp") })
    }

    @Test
    fun briefLaunchesDoNotPushOutOtherSessions() = runBlocking {
        // One of them crashed at startup, which is brief and runs the exit hook as well
        val crashed = recorder()
        crashed.recordCrash(IllegalStateException("startup"), "main", fatal = true)
        crashed.updateInfo(mapOf("exit" to "clean"))
        crashed.flush()
        java.io.File(sessionPath(crashed.sessionId).toString()).setLastModified(clock + 1_000)
        val kept = listOf(crashed.sessionId) + List(3) { recorder().also { it.flush() }.sessionId }
        fun logs() = fs.list(dir).count { it.name.startsWith("session-") }
        repeat(6) {
            val brief = recorder()
            brief.updateInfo(mapOf("exit" to "clean"))
            brief.flush()
            java.io.File(sessionPath(brief.sessionId).toString()).setLastModified(clock + 1_000)
            waitFor("old sessions removed") { logs() <= 5 }
        }
        val last = recorder()
        last.flush()
        waitFor("old sessions removed") { logs() == 5 }
        assertEquals((kept + last.sessionId).reversed(), last.sessions().map { it.id })
    }

    @Test
    fun onlyTheNewestSessionsAreKept() = runBlocking {
        val ids = List(8) { recorder().also { r -> r.flush() }.sessionId }
        val last = recorder()
        last.flush()
        waitFor("old sessions removed") { fs.list(dir).size == 5 }
        assertEquals((ids.takeLast(4) + last.sessionId).reversed(), last.sessions().map { it.id })
    }

    @Test
    fun sessionEndsAreToldApart() = runBlocking {
        val unexpected = recorder().also { it.flush() }
        val background = recorder().also { it.updateInfo(mapOf("state" to "background")); it.flushBlocking() }
        val clean = recorder().also { it.updateInfo(mapOf("exit" to "clean")); it.flushBlocking() }
        val crashed = recorder().also { it.recordCrash(IllegalStateException("x"), "main", fatal = true) }
        // The process survived this one and was then closed normally
        val survived = recorder().also {
            it.recordCrash(IllegalStateException("x"), "worker", fatal = false)
            it.updateInfo(mapOf("exit" to "clean"))
            it.flushBlocking()
        }
        val current = recorder(DiagnosticsLimits(maxSessions = 10))
        val ends = current.sessions().associate { it.id to it.end }
        assertEquals(SessionEnd.Unexpected, ends[unexpected.sessionId])
        assertEquals(SessionEnd.Background, ends[background.sessionId])
        assertEquals(SessionEnd.Clean, ends[clean.sessionId])
        assertEquals(SessionEnd.Crashed, ends[crashed.sessionId])
        assertEquals(SessionEnd.Clean, ends[survived.sessionId])
        assertEquals(SessionEnd.Running, ends[current.sessionId])
        assertFalse("state" in current.sessions().first().info)
    }

    @Test
    fun aCrashIsWrittenSynchronouslyWithoutTheWriter() = runBlocking {
        val recorder = recorder(running = false)
        recorder.record(Severity.Info, "T", "last words")
        val crash = IllegalStateException("token=abc")
        val report = assertNotNull(recorder.recordCrash(crash, "main", fatal = true))
        assertNull(recorder.recordCrash(crash, "main", fatal = true), "the same exception is reported once")

        val next = recorder()
        assertEquals(report, next.crashReports().single())
        assertEquals("token=<redacted>", report.message)
        assertFalse("abc" in report.stackTrace.lines().first())
        assertEquals("6.2.0 (49)", report.info["app"])
        assertTrue(next.readSession(recorder.sessionId)!!.entries.any { it.message == "last words" })
    }

    @Test
    fun crashReportsAreBoundedAndFatalOnesStillCount() = runBlocking {
        val recorder = recorder()
        repeat(50) { recorder.recordCrash(IllegalStateException("$it"), "worker", fatal = false) }
        assertNotNull(recorder.recordCrash(IllegalStateException("end"), "main", fatal = true))
        assertEquals(6, recorder.crashReports().size)
    }

    @Test
    fun aCrashOfAnEarlierSessionIsReportedOnce() = runBlocking {
        val old = recorder().also { it.recordCrash(IllegalStateException("caught"), "worker", fatal = false) }
        val next = recorder()
        fun report() = next.recordCrash(CrashKind.Native, "SIGSEGV", "", "#00 pc 01 /lib/a.so (f+1)", "main", true, old.sessionId, clock)
        assertEquals("6.2.0 (49)", assertNotNull(report()).info["app"])
        assertNull(report())
        assertNull(next.recordCrash(CrashKind.Native, "X", "", "", "", true, "../../evil", clock))
        assertEquals(SessionEnd.Crashed, next.sessions().last().end)
    }

    @Test
    fun aCrashWhileTheWriterHoldsTheFileDoesNotHang() = runBlocking {
        val release = java.util.concurrent.CountDownLatch(1)
        val writing = java.util.concurrent.CountDownLatch(1)
        val stuck = object : ForwardingFileSystem(fs) {
            override fun appendingSink(file: Path, mustExist: Boolean): Sink {
                writing.countDown()
                release.await()
                return super.appendingSink(file, mustExist)
            }
        }
        val recorder = recorder(fileSystem = stuck)
        writing.await()
        var report: CrashReport? = null
        val crashing = thread { report = recorder.recordCrash(IllegalStateException("x"), "main", fatal = true) }
        crashing.join(5_000)
        assertFalse(crashing.isAlive)
        assertNotNull(report)
        release.countDown()
    }

    @Test
    fun aBrokenDiskNeverThrows() = runBlocking {
        val broken = object : ForwardingFileSystem(fs) {
            override fun appendingSink(file: Path, mustExist: Boolean): Sink = throw IOException("disk full")
            override fun sink(file: Path, mustCreate: Boolean): Sink = throw IOException("disk full")
        }
        val recorder = recorder(fileSystem = broken)
        repeat(5_000) { recorder.record(Severity.Error, "T", "x") }
        repeat(10) { assertFalse(recorder.flushBlocking()) }
        assertNull(recorder.recordCrash(IllegalStateException("x"), "main", fatal = true))
        assertEquals(emptyList(), recorder.crashReports())
    }

    @Test
    fun writingGoesOnAfterTheDiskRecovers() = runBlocking {
        var full = true
        var attempts = 0
        val disk = object : ForwardingFileSystem(fs) {
            override fun appendingSink(file: Path, mustExist: Boolean): Sink {
                attempts++
                return if (full) throw IOException("disk full") else super.appendingSink(file, mustExist)
            }
        }
        val recorder = recorder(fileSystem = disk, running = false)
        repeat(20) { recorder.record(Severity.Info, "T", "lost"); recorder.flush() }
        assertEquals(5, attempts, "a broken disk is left alone for a while")
        full = false
        recorder.record(Severity.Info, "T", "lost too")
        recorder.flush()
        clock += 31_000
        recorder.record(Severity.Info, "T", "back")
        assertEquals(listOf("back", "21 log entries could not be written"),
            recorder.readSession(recorder.sessionId)!!.entries.map { it.message })
    }

    @Test
    fun theExitMarkIsTriedEvenIfWritingFailedBefore() = runBlocking {
        var full = true
        val disk = object : ForwardingFileSystem(fs) {
            override fun appendingSink(file: Path, mustExist: Boolean): Sink =
                if (full) throw IOException("disk full") else super.appendingSink(file, mustExist)
        }
        val recorder = recorder(fileSystem = disk, running = false)
        repeat(6) { recorder.flush() }
        full = false
        recorder.updateInfo(mapOf("exit" to "clean"))
        assertTrue(recorder.flushBlocking())
        assertEquals(SessionEnd.Clean, recorder().sessions().last().end)
    }

    @Test
    fun filesThatCannotBeDeletedDoNotThrow() = runBlocking {
        val old = recorder().also { it.flush() }
        val locked = object : ForwardingFileSystem(fs) {
            override fun delete(path: Path, mustExist: Boolean) = throw IOException("in use")
            override fun atomicMove(source: Path, target: Path) = throw IOException("in use")
        }
        val recorder = recorder(fileSystem = locked)
        recorder.record(Severity.Info, "T", "gone")
        recorder.clear()
        assertEquals(emptyList(), recorder.readSession(recorder.sessionId)!!.entries)
        assertTrue(fs.exists(sessionPath(old.sessionId)))
    }

    @Test
    fun anExceptionThatCannotBePrintedIsContained() = runBlocking {
        class Nasty : RuntimeException() {
            override val message: String get() = error("no message for you")
        }
        val recorder = recorder()
        recorder.record(Severity.Error, "T", "secret", Nasty())
        recorder.record(Severity.Error, "T", "after")
        recorder.flush()
        val messages = recorder.readSession(recorder.sessionId)!!.entries.map { it.message }
        assertEquals(2, messages.size)
        assertFalse("secret" in messages[0])
        assertEquals("after", messages[1])
        assertNotNull(recorder.recordCrash(Nasty(), "main", fatal = true))
        Unit
    }

    @Test
    fun corruptFilesAreTolerated() = runBlocking {
        val old = recorder().also { it.record(Severity.Info, "T", "fine"); it.flush() }
        fs.appendingSink(sessionPath(old.sessionId)).use { it.write(okio.Buffer().write("fffe0000c328".decodeHex()), 6) }
        fs.write(dir / "session-garbage.log") { write("00ff00ff".decodeHex()) }
        fs.write(dir / "crash-garbage.txt") { write("00ff00ff".decodeHex()) }
        fs.write(dir / "notes.md") { writeUtf8("unrelated") }
        val next = recorder(DiagnosticsLimits(maxSessions = 10))
        assertEquals("fine", next.readSession(old.sessionId)!!.entries.single().message)
        assertEquals(3, next.sessions().size)
        assertEquals(emptyList(), next.crashReports())
        assertNull(next.readSession("missing"))
        assertNull(next.readSessionText("../store"))
    }

    @Test
    fun clearingEmptiesTheRunningSessionAndDeletesTheRest() = runBlocking {
        recorder().also { it.record(Severity.Info, "T", "old"); it.flush(); it.recordCrash(IllegalStateException("x"), "main", true) }
        val recorder = recorder()
        recorder.record(Severity.Info, "T", "before")
        recorder.clear()
        recorder.record(Severity.Info, "T", "after")
        val log = recorder.readSession(recorder.sessionId)!!
        assertEquals(listOf("after"), log.entries.map { it.message })
        assertEquals("6.2.0 (49)", log.session.info["app"])
        assertEquals(1, recorder.sessions().size)
        assertEquals(emptyList(), recorder.crashReports())
    }

    @Test
    fun liveEntriesAreRedacted() = runBlocking {
        val recorder = recorder(running = false)
        val next = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { recorder.liveEntries.first() }
        recorder.record(Severity.Info, "T", "password=hunter2")
        recorder.flush()
        assertEquals("password=<redacted>", withTimeout(5_000) { next.await() }.message)
    }

    @Test
    fun problemsAreOfferedUntilAcknowledged() = runBlocking {
        val old = recorder().also { it.flush() }
        val crashed = recorder()
        val report = crashed.recordCrash(IllegalStateException("x"), "main", fatal = true)!!
        assertEquals(emptyList(), repository(crashed).pendingCrashReports(), "not while it is still running")

        val afterCrash = repository(recorder())
        assertEquals(PreviousProblem.Crashed(report), afterCrash.previousProblem())
        afterCrash.acknowledge(report.id)
        // The older unexpected end isn't the last launch, so it is not brought up
        assertNull(afterCrash.previousProblem())
        assertEquals(1, afterCrash.crashReports().size)
        assertTrue(old.sessionId != crashed.sessionId)

        val unexpected = recorder().also { it.flush() }
        val afterUnexpected = repository(recorder())
        afterUnexpected.acknowledge(report.id)
        assertEquals(unexpected.sessionId, assertIs<PreviousProblem.ClosedUnexpectedly>(afterUnexpected.previousProblem()).id)
        afterUnexpected.acknowledge(unexpected.sessionId)
        assertNull(afterUnexpected.previousProblem())

        assertNull(repository(null).previousProblem())
        assertEquals(emptyList(), repository(null).sessions())
    }

    @Test
    fun theZipHoldsWhatWasChosen() = runBlocking {
        val old = recorder().also { it.record(Severity.Info, "T", "old"); it.flush() }
        val recorder = recorder()
        val report = recorder.recordCrash(IllegalStateException("x"), "main", fatal = true)!!
        val target = base.toOkioPath() / "out" / "spotube.zip"
        repository(recorder).exportZip(
            target, listOf(old.sessionId, recorder.sessionId, "gone"), listOf(report.id), mapOf("description.txt" to "It broke"))
        ZipFile(target.toFile()).use { zip ->
            assertEquals(
                setOf("description.txt", "crashes/${report.id}.txt", "logs/session-${old.sessionId}.log", "logs/session-${recorder.sessionId}.log"),
                zip.entries().asSequence().map { it.name }.toSet())
        }
        val bytes = fs.read(target) { readByteArray() }
        assertContentEquals(
            fs.read(sessionPath(old.sessionId)) { readByteArray() },
            readZipEntryCapped(bytes, "logs/session-${old.sessionId}.log", 1_000_000))
    }

    /** The one test that touches the global [Diagnostics] and Kermit's global logger. */
    @Test
    fun installOnceCapturesTheAppsLoggersAndKeepsTheConsole() = runBlocking {
        val early = Logger.withTag("Early")
        val writers = Logger.config.logWriterList
        Breadcrumbs.screen("Too early")
        try {
            assertTrue(Diagnostics.install(dir, PlatformSessionInfo(os = "TestOS 1", userNames = listOf("alice")), startsInForeground = true))
            val id = Diagnostics.currentSessionId
            assertTrue(Diagnostics.install("/nowhere".toPath()))
            assertEquals(id, Diagnostics.currentSessionId)
            assertEquals(writers, Logger.config.logWriterList.drop(1))

            early.v { "verbose" }
            early.i { "hello alice" }
            Breadcrumbs.playback("play", "track" to 7)
            val repository = repository(Diagnostics.recorder)
            val log = repository.readSession(id!!)!!
            assertEquals(listOf("hello <user>", "play track=7"), log.entries.map { it.message })
            assertEquals(BreadcrumbType.Playback, log.entries[1].breadcrumb)
            assertEquals("TestOS 1", log.session.info[SessionInfoKeys.OS])
            Diagnostics.markCleanExit()
            assertTrue("# exit: clean" in fs.read(sessionPath(id)) { readUtf8() })
        } finally {
            Logger.setLogWriters(writers)
        }
    }
}
