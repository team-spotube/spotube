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

import org.spotube.spotube.openerSucceeded
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import java.util.logging.Level
import java.util.logging.Logger
import kotlin.system.exitProcess
import okio.Path.Companion.toPath

class DesktopDiagnosticsTest {
    private val directory: File = createTempDirectory("desktop-diagnostics").toFile()

    @AfterTest
    fun cleanUp() {
        directory.deleteRecursively()
    }

    private fun root(vararg paths: String): (String) -> File {
        val root = File(directory, "root")
        paths.forEach { path ->
            val file = File(root, path)
            if (path.endsWith("/")) file.mkdirs() else file.apply { parentFile.mkdirs() }.createNewFile()
        }
        return { File(root, it) }
    }

    @Test
    fun recognisesLinuxPackages() {
        val opt = "/opt/Spotube/spotube"
        assertEquals("deb", linuxInstallSource(opt, emptyMap(), root("/var/lib/dpkg/info/org.spotube.spotube.list")))
        directory.resolve("root").deleteRecursively()
        assertEquals("rpm", linuxInstallSource(opt, emptyMap(), root("/usr/lib/sysimage/rpm/")))
        assertEquals("AUR", linuxInstallSource(opt, emptyMap(), root("/var/lib/pacman/local/spotube-bin-6.2.0-1/")))
        assertEquals("portable", linuxInstallSource("/home/a/spotube/spotube", emptyMap(), root()))
        assertEquals("Flatpak", linuxInstallSource("/app/spotube", emptyMap(), root("/.flatpak-info")))
    }

    @Test
    fun appImageVariablesOfAnotherAppAreIgnored() {
        val environment = mapOf("APPDIR" to "/tmp/.mount_abc")
        assertEquals("AppImage", linuxInstallSource("/tmp/.mount_abc/spotube", environment, root()))
        assertEquals("portable", linuxInstallSource("/home/a/spotube", environment, root()))
    }

    @Test
    fun readsTheDistributionName() {
        assertEquals("Fedora Linux 44", osReleaseName("ID=fedora\nPRETTY_NAME=\"Fedora Linux 44\"\n"))
        assertNull(osReleaseName("ID=fedora"))
    }

    @Test
    fun aFailingOpenerIsNoticed() {
        if (System.getProperty("os.name").startsWith("Windows")) return
        assertTrue(openerSucceeded(ProcessBuilder("true").start()))
        assertFalse(openerSucceeded(ProcessBuilder("false").start()))
        // Some openers become the browser
        val running = ProcessBuilder("sleep", "30").start()
        assertTrue(openerSucceeded(running))
        running.destroy()
    }

    // The handlers are global to a process and act as it dies, so these run in processes of their own

    @Test
    fun normalExitIsClean() {
        assertEquals(0, launch("exit").exitCode)
        assertTrue("exit: clean" in log())
        assertTrue(crashes().isEmpty())
    }

    @Test
    fun terminationSignalIsClean() {
        if (System.getProperty("os.name").startsWith("Windows")) return
        launch("wait") { it.destroy() }
        assertTrue("exit: clean" in log())
    }

    @Test
    fun forceKillIsNotClean() {
        launch("wait") { it.destroyForcibly() }
        assertFalse("exit: clean" in log())
        assertTrue(crashes().isEmpty())
    }

    @Test
    fun startupCrashIsFatalAndStillEndsTheProcess() {
        val result = launch("crash")
        assertEquals(1, result.exitCode)
        assertTrue("IllegalStateException: startup" in result.output, result.output)
        val report = crashes().single()
        assertTrue("fatal: true" in report && "IllegalStateException" in report, report)
    }

    @Test
    fun backgroundThreadCrashIsNotFatal() {
        assertEquals(0, launch("background").exitCode)
        assertTrue("fatal: false" in crashes().single())
        assertTrue("exit: clean" in log())
    }

    @Test
    fun crashesNucleusCatchesItselfAreRecorded() {
        launch("nucleus")
        val reports = crashes()
        assertEquals(3, reports.size)
        assertTrue("message: ui" in reports.single { "fatal: true" in it })
        assertEquals(1, reports.count { "fatal: false" in it && "message: gesture" in it })
        // Shutting down Windows ends the app normally, whatever its clean-up does
        assertEquals(1, reports.count { "fatal: false" in it && "message: teardown" in it })
    }

    private class Result(val exitCode: Int, val output: String)

    private fun launch(mode: String, whenReady: (Process) -> Unit = {}): Result {
        val process = ProcessBuilder(
            File(System.getProperty("java.home"), "bin/java").path, "-cp", System.getProperty("java.class.path"),
            DesktopDiagnosticsTestApp::class.java.name, directory.path, mode).redirectErrorStream(true).start()
        val reader = process.inputStream.bufferedReader()
        val output = StringBuilder()
        while (true) {
            val line = reader.readLine() ?: break
            output.appendLine(line)
            if (line == "ready") {
                whenReady(process)
                break
            }
        }
        runCatching { output.append(reader.readText()) }
        assertTrue(process.waitFor(30, TimeUnit.SECONDS), "the process did not end")
        return Result(process.exitValue(), output.toString())
    }

    private fun files(prefix: String) = directory.listFiles().orEmpty().filter { it.name.startsWith(prefix) }.map { it.readText() }

    private fun log() = files("session-").single()

    private fun crashes() = files("crash-")
}

object DesktopDiagnosticsTestApp {
    @JvmStatic
    fun main(args: Array<String>) {
        Diagnostics.install(args[0].toPath())
        DesktopDiagnostics.installHandlers()
        Diagnostics.flushBlocking()
        val tao = Logger.getLogger("dev.nucleusframework.window.tao.TaoApplication")
        when (args[1]) {
            "exit" -> exitProcess(0)
            "wait" -> {
                println("ready")
                Thread.sleep(60_000)
            }
            "crash" -> error("startup")
            "background" -> Thread { error("worker") }.apply { start() }.join()
            "nucleus" -> {
                tao.log(Level.SEVERE, "Unhandled exception in an isolated Tao coroutine", IllegalStateException("gesture"))
                tao.log(Level.SEVERE, "Windows session end teardown failed", IllegalStateException("teardown"))
                tao.log(Level.SEVERE, "Unhandled exception on the Tao main thread — closing", IllegalArgumentException("ui"))
                exitProcess(1)
            }
        }
    }
}
