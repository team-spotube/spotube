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

package org.spotube.spotube

import android.app.Application
import android.os.Process
import org.spotube.spotube.core.di.initKoin
import org.spotube.spotube.core.newpipe.NewPipeDownloader
import org.spotube.spotube.core.diagnostics.AndroidDiagnostics
import org.spotube.spotube.core.diagnostics.RustLogBridge
import org.spotube.spotube.core.paths.Paths
import org.spotube.spotube.core.server.PlayTrace
import org.spotube.spotube.widget.NowPlayingWidget
import org.spotube.spotube.widget.LyricsWidget
import org.spotube.spotube.widget.WidgetTrace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.koin.android.ext.koin.androidContext
import org.koin.core.component.KoinComponent

class MyApplication : Application(), KoinComponent {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        // Marks where a process begins: playback that "just stops" is usually a process that died,
        // and a new process starts from a fresh, idle player that looks like a paused song.
        WidgetTrace.log(this, "process started (pid=${Process.myPid()})")
        installCrashTrace()
        Paths.init(this)
        // Before anything else, so that startup crashes are recorded
        AndroidDiagnostics.install(this)
        RustLogBridge.start()
        // The YouTube audio plugin resolves through NewPipe, whose global downloader used to be
        // initialised in MainActivity only. Play from the widget starts the process without any
        // Activity, so every track failed there with "NullPointerException: downloader is null".
        // Init is idempotent, so MainActivity's call stays a no-op.
        NewPipeDownloader.init(Paths())
        initKoin {
            androidContext(this@MyApplication)
        }
        // Widget/track playback is diagnosed from a phone without a computer: point the stream
        // proxy's diagnostics at the on-device trace file.
        PlayTrace.sink = { WidgetTrace.log(this, it) }
        NowPlayingWidget.startIfPlaced(this)
        LyricsWidget.startIfPlaced(this)
    }

    override fun onTerminate() {
        appScope.cancel()
        super.onTerminate()
    }

    /**
     * A crash is one of the ways sound disappears, and it leaves nothing behind for a user with no
     * adb: the process is simply gone and the launcher keeps the last widget frame. Record it.
     */
    private fun installCrashTrace() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                WidgetTrace.log(
                    this,
                    "CRASH on ${thread.name}: $throwable\n${
                        throwable.stackTraceToString().take(3_000)
                    }"
                )
            }
            previous?.uncaughtException(thread, throwable)
        }
    }
}