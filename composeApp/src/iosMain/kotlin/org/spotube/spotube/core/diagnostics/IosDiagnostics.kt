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

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.CFunction
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.invoke
import kotlinx.cinterop.staticCFunction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okio.FileSystem
import okio.Path
import okio.SYSTEM
import platform.Foundation.NSException
import platform.Foundation.NSGetUncaughtExceptionHandler
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSSetUncaughtExceptionHandler
import platform.Foundation.NSString
import platform.Foundation.NSThread
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.timeIntervalSince1970
import platform.MetricKit.MXCrashDiagnostic
import platform.MetricKit.MXDiagnosticPayload
import platform.MetricKit.MXMetricManager
import platform.MetricKit.MXMetricManagerSubscriberProtocol
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillTerminateNotification
import platform.darwin.NSObject
import kotlin.experimental.ExperimentalNativeApi

/** Starts [Diagnostics] on iOS: exception handlers, foreground tracking and MetricKit's crash reports. */
object IosDiagnostics {
    private var installed = false
    private var foreground = false
    // MetricKit only holds its subscribers weakly
    private var crashSubscriber: CrashDiagnosticsSubscriber? = null

    /** Main thread only. Later calls do nothing. */
    fun install() {
        if (installed) return
        installed = true
        Diagnostics.install()
        runCatching { excludeFromBackup(Diagnostics.defaultDirectory()) }
        recordKotlinExceptions()
        recordNSExceptions()
        trackLifecycle()
        runCatching { crashSubscriber = CrashDiagnosticsSubscriber().also { MXMetricManager.sharedManager.addSubscriber(it) } }
    }

    /** Logs must not reach iCloud or a computer on their own. The folder's mark covers everything in it. */
    @OptIn(ExperimentalForeignApi::class)
    private fun excludeFromBackup(directory: Path) {
        FileSystem.SYSTEM.createDirectories(directory)
        NSURL.fileURLWithPath(directory.toString(), isDirectory = true)
            .setResourceValue(true, forKey = NSURLIsExcludedFromBackupKey, error = null)
    }

    @OptIn(ExperimentalNativeApi::class)
    private fun recordKotlinExceptions() {
        var previous: ((Throwable) -> Unit)? = null
        previous = setUnhandledExceptionHook { throwable ->
            Diagnostics.recordCrash(throwable, currentThreadName())
            previous?.invoke(throwable)
            // With a hook installed Kotlin leaves this to the hook. Without it a failed coroutine would no longer end the app.
            terminateWithUnhandledException(throwable)
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun recordNSExceptions() {
        previousNSExceptionHandler = NSGetUncaughtExceptionHandler()
        NSSetUncaughtExceptionHandler(staticCFunction(::onUncaughtNSException))
    }

    private fun trackLifecycle() {
        observe(UIApplicationDidBecomeActiveNotification) {
            // Also sent after a system dialog or the control centre was closed
            if (!foreground) {
                foreground = true
                Diagnostics.onForeground()
            }
        }
        observe(UIApplicationDidEnterBackgroundNotification) {
            foreground = false
            Diagnostics.onBackground()
        }
        observe(UIApplicationWillTerminateNotification) { Diagnostics.markCleanExit() }
    }

    /** Without a queue the block runs right in the notification, which matters when the app is about to end. */
    private fun observe(name: String?, action: () -> Unit) {
        NSNotificationCenter.defaultCenter.addObserverForName(name, `object` = null, queue = null) { action() }
    }
}

private fun currentThreadName(): String =
    if (NSThread.isMainThread) "main" else NSThread.currentThread.name.orEmpty().ifEmpty { "background" }

@OptIn(ExperimentalForeignApi::class)
private var previousNSExceptionHandler: CPointer<CFunction<(NSException?) -> Unit>>? = null

/** Runs on the throwing thread, not in a signal handler, so writing files is fine here. The system aborts afterwards. */
@OptIn(ExperimentalForeignApi::class)
private fun onUncaughtNSException(exception: NSException?) {
    if (exception != null) {
        Diagnostics.recordCrash(
            kind = CrashKind.Exception,
            exceptionType = exception.name ?: "NSException",
            message = exception.reason.orEmpty(),
            stackTrace = nsExceptionStackTrace(exception.callStackSymbols.filterIsInstance<String>()),
            threadName = currentThreadName())
    }
    previousNSExceptionHandler?.invoke(exception)
}

/**
 * Native crashes can only be seen by the system, which hands them over on a later launch. A class: Kotlin/Native can't
 * generate an `object` that extends an Objective-C class.
 */
private class CrashDiagnosticsSubscriber : NSObject(), MXMetricManagerSubscriberProtocol {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private class Delivered(val crash: MetricKitCrash, val beginMs: Long, val endMs: Long)

    // Performance metrics, which the app has no use for
    override fun didReceiveMetricPayloads(payloads: List<*>) = Unit

    override fun didReceiveDiagnosticPayloads(payloads: List<*>) {
        val crashes = runCatching { payloads.filterIsInstance<MXDiagnosticPayload>().flatMap(::readCrashes) }.getOrDefault(emptyList())
        if (crashes.isEmpty()) return
        scope.launch {
            // One after another: each report changes how its session ended
            for (delivered in crashes) runCatching {
                val sessions = Diagnostics.recorder?.sessions().orEmpty()
                sessionOfMetricKitCrash(sessions, delivered.beginMs, delivered.endMs, delivered.crash.aborted)
                    ?.let { delivered.crash.crash.record(it, delivered.endMs) }
            }
        }
    }

    @OptIn(BetaInteropApi::class)
    private fun readCrashes(payload: MXDiagnosticPayload): List<Delivered> {
        val beginMs = (payload.timeStampBegin.timeIntervalSince1970 * 1000).toLong()
        val endMs = (payload.timeStampEnd.timeIntervalSince1970 * 1000).toLong()
        return payload.crashDiagnostics.orEmpty().filterIsInstance<MXCrashDiagnostic>().mapNotNull { diagnostic ->
            val json = NSString.create(diagnostic.JSONRepresentation(), NSUTF8StringEncoding)?.toString()
            json?.let(::parseMetricKitCrash)?.let { Delivered(it, beginMs, endMs) }
        }
    }
}
