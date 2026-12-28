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

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.annotation.RequiresApi

/** Starts [Diagnostics] on Android: crash handler, foreground tracking and what the system knows about the last exit. */
object AndroidDiagnostics {
    private const val MAX_ANR_TRACE_BYTES = 1024 * 1024
    private const val MAX_TOMBSTONE_BYTES = 4 * 1024 * 1024

    /** Needs [org.spotube.spotube.core.paths.Paths], but not Koin. */
    fun install(application: Application) {
        Diagnostics.install(platform = runCatching { sessionInfo(application) }.getOrNull())
        // Android ends the process for an uncaught exception on any thread
        recordUncaughtExceptions { true }
        runCatching { application.registerActivityLifecycleCallbacks(ForegroundTracker()) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) runCatching { recordPreviousExit(application) }
    }

    /**
     * Native crashes, ANRs and system kills can't be seen from inside the process, so Android is asked on the next
     * launch. Each process tags itself with its session id, and only the app's latest exit is looked at: every launch
     * handles the one before it, so a report the user deleted never comes back.
     *
     * On the main thread on purpose, so that the report exists before the UI asks for it. That is one quick system call,
     * except on the launch after a crash.
     */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun recordPreviousExit(context: Context) {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return
        // Newest first. The list also has the sandboxed WebView processes, which die right after the app does.
        val exit = runCatching {
            manager.getHistoricalProcessExitReasons(null, 0, 0).firstOrNull { it.processName == context.applicationInfo.processName }
        }.getOrNull()
        Diagnostics.currentSessionId?.let { manager.setProcessStateSummary(it.encodeToByteArray()) }
        if (exit == null) return

        Breadcrumbs.action("Previous process ended", "reason" to reasonName(exit.reason), "description" to exit.description)
        val sessionId = exit.processStateSummary?.decodeToString()?.ifEmpty { null } ?: return
        readCrash(exit)?.record(sessionId, exit.timestamp)
    }

    /** Null for exits that aren't the app's fault, such as low memory, updates and the user closing it. */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun readCrash(exit: ApplicationExitInfo): SystemCrash? = when (exit.reason) {
        ApplicationExitInfo.REASON_ANR -> SystemCrash(
            kind = CrashKind.NotResponding,
            exceptionType = "ApplicationNotResponding",
            message = exit.description.orEmpty(),
            stackTrace = anrStackTrace(readTrace(exit, MAX_ANR_TRACE_BYTES)?.decodeToString().orEmpty()),
            threadName = "main")
        // Tombstones are only available from Android 12 on
        ApplicationExitInfo.REASON_CRASH_NATIVE -> readTrace(exit, MAX_TOMBSTONE_BYTES)?.let(::parseTombstone)
            ?: SystemCrash(CrashKind.Native, "Native crash", "signal ${exit.status}; ${exit.description.orEmpty()}", "")
        // Already reported by the exception handler, unless that failed
        ApplicationExitInfo.REASON_CRASH ->
            SystemCrash(CrashKind.Exception, "Uncaught exception", exit.description.orEmpty(), "")
        else -> null
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun readTrace(exit: ApplicationExitInfo, limit: Int): ByteArray? =
        runCatching { exit.traceInputStream?.use { it.readCapped(limit) } }.getOrNull()

    private fun reasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_EXIT_SELF -> "exited by itself"
        ApplicationExitInfo.REASON_SIGNALED -> "killed by a signal"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "low memory"
        ApplicationExitInfo.REASON_CRASH -> "crash"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
        ApplicationExitInfo.REASON_ANR -> "not responding"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "permission change"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "excessive resource usage"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "user request"
        ApplicationExitInfo.REASON_USER_STOPPED -> "user stopped"
        else -> "reason $reason"
    }

    private fun sessionInfo(context: Context): PlatformSessionInfo {
        val basic = platformSessionInfo()
        val debuggable = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        return basic.copy(
            installSource = installSource(context),
            // The flavor decides this, not the Gradle flag behind AppBuildInfo
            channel = if (context.packageName.endsWith(".nightly")) "nightly" else "stable",
            extra = buildMap {
                put("system build", Build.DISPLAY)
                if (debuggable) put("build type", "debug")
            },
            userNames = deviceNames(context, basic.device.orEmpty()))
    }

    private fun installSource(context: Context): String {
        val installer = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getInstallerPackageName(context.packageName)
            }
        }.getOrNull()
        return when (installer) {
            null -> "unknown (sideloaded)"
            "com.android.vending" -> "Google Play"
            "org.fdroid.fdroid", "org.fdroid.basic" -> "F-Droid"
            "com.google.android.packageinstaller", "com.android.packageinstaller" -> "APK file"
            else -> installer
        }
    }

    /** People name their phone after themselves ("Anna's Pixel"). A name that is just the model stays readable. */
    private fun deviceNames(context: Context, device: String): List<String> {
        val name = runCatching { Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) }
            .getOrNull()?.trim().orEmpty()
        return if (name.isEmpty() || device.contains(name, ignoreCase = true)) emptyList() else listOf(name)
    }

    private class ForegroundTracker : Application.ActivityLifecycleCallbacks {
        private var started = 0
        private var foreground = false

        override fun onActivityStarted(activity: Activity) {
            started++
            if (!foreground) {
                foreground = true
                Diagnostics.onForeground()
            }
        }

        override fun onActivityStopped(activity: Activity) {
            started--
            // A rotation stops the activity and starts it again right away
            if (started <= 0 && foreground && !activity.isChangingConfigurations) {
                foreground = false
                Diagnostics.onBackground()
            }
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }
}
