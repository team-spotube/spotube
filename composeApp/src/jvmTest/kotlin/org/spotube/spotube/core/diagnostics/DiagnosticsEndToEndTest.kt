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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toOkioPath
import okio.Path.Companion.toPath
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A launch that logs secrets and dies of an uncaught exception, followed by one that offers the report. */
class DiagnosticsEndToEndTest {
    private val base = createTempDirectory("spotube-diagnostics-e2e").toFile()
    private val directory = File(base, "diagnostics")
    private val scope = CoroutineScope(Dispatchers.IO)

    @AfterTest
    fun cleanUp() {
        scope.cancel()
        base.deleteRecursively()
    }

    @Test
    fun aCrashIsReportedOnTheNextLaunchWithoutSecrets() = runBlocking {
        // Diagnostics is global to a process and the crash ends it, so the first launch is a process of its own
        val process = ProcessBuilder(
            File(System.getProperty("java.home"), "bin/java").path, "-cp", System.getProperty("java.class.path"),
            CrashingApp::class.java.name, directory.path).redirectErrorStream(true).redirectOutput(File(base, "output.txt")).start()
        assertTrue(process.waitFor(60, TimeUnit.SECONDS), "the process did not end")
        val output = File(base, "output.txt").readText()
        assertEquals(1, process.exitValue(), output)
        assertTrue("IllegalStateException" in output, "the default handler must still run")

        // What is on disk, before anything reads it
        val files = directory.listFiles().orEmpty().toList()
        assertEquals(2, files.size, files.toString())
        files.forEach { assertNoSecrets(it.name, it.readText()) }

        val recorder = DiagnosticsRecorder(directory.toOkioPath())
        val store = PreferenceDataStoreFactory.createWithPath(scope = scope) { base.toOkioPath() / "store.preferences_pb" }
        val repository = DiagnosticsRepository(store, recorder = { recorder })

        val report = repository.pendingCrashReports().single()
        assertEquals(report, assertIs<PreviousProblem.Crashed>(repository.previousProblem()).report)
        assertTrue(report.fatal)
        assertEquals("main", report.threadName)
        assertEquals("java.lang.IllegalStateException", report.exceptionType)
        assertTrue("CrashingApp" in report.stackTrace)
        assertEquals(SessionEnd.Crashed, repository.sessions().single { it.id == report.sessionId }.end)
        val messages = repository.readSession(report.sessionId)!!.entries.map { it.message }
        assertEquals("Fetching https://<redacted>@api.example.com/tracks?<redacted>", messages.first())

        val zip = repository.exportZip(
            base.toOkioPath() / "out" / "report.zip", listOf(report.sessionId), listOf(report.id), mapOf("description.txt" to "It crashed"))
        ZipFile(zip.toFile()).use { archive ->
            val texts = archive.entries().asSequence().associate { it.name to archive.getInputStream(it).reader().readText() }
            assertEquals(setOf("description.txt", "crashes/${report.id}.txt", "logs/session-${report.sessionId}.log"), texts.keys)
            texts.forEach { (name, text) -> assertNoSecrets(name, text) }
        }

        repository.acknowledge(report.id)
        assertTrue(repository.pendingCrashReports().isEmpty())
        assertNull(repository.previousProblem())
    }

    private fun assertNoSecrets(name: String, text: String) =
        SECRETS.forEach { assertFalse(it in text, "$it leaked into $name:\n$text") }

    private companion object {
        val SECRETS = listOf("s3cr3t", "203.0.113.7", System.getProperty("user.home"))
    }
}

object CrashingApp {
    @JvmStatic
    fun main(args: Array<String>) {
        Diagnostics.install(args[0].toPath())
        DesktopDiagnostics.installHandlers()
        val logger = Logger.withTag("Test")
        logger.i { "Fetching https://user:s3cr3t-a@api.example.com/tracks?access_token=s3cr3t-b" }
        logger.w { "Authorization: Bearer s3cr3t-c" }
        logger.w { "Cookie: sid=s3cr3t-d; theme=dark" }
        logger.e(IllegalArgumentException("refresh_token=s3cr3t-e")) { "Login failed for 203.0.113.7" }
        Breadcrumbs.playback("Track started", "file" to "${System.getProperty("user.home")}/Music/a.mp3")
        Diagnostics.updateInfo(mapOf("plugins" to "Test 1.0 (api_key=s3cr3t-f)"))
        throw IllegalStateException(
            "password=s3cr3t-g in ${System.getProperty("user.home")}/a", RuntimeException("https://cdn.example.com/x?sig=s3cr3t-h"))
    }
}
