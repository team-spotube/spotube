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

package org.spotube.spotube.widget

import android.content.Context
import android.os.Process
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Trace for the widget's Play button, written to a file the user can open with any file manager:
 * `Android/data/org.spotube.spotube/files/widget-play.log`.
 *
 * Play from the widget crosses four boundaries (launcher → receiver → foreground service →
 * player → stream proxy) and the process is usually cold at the time, so a report of "it doesn't
 * play" says nothing about which one broke. This keeps the evidence on the device.
 */
object WidgetTrace {
    private const val TAG = "WidgetPlay"
    private const val FILE_NAME = "widget-play.log"
    private const val MAX_BYTES = 128 * 1024L

    private val timeFormat = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    fun log(context: Context, message: String) {
        Log.i(TAG, message)
        runCatching {
            val dir = context.getExternalFilesDir(null) ?: context.filesDir
            val file = File(dir, FILE_NAME)
            // A cold start's trace is what matters; don't grow this without bound.
            if (file.exists() && file.length() > MAX_BYTES) file.delete()
            // The pid is the point of half these lines: a fresh process has a fresh player (idle,
            // playWhenReady=false), so "the player is idle" at a given moment means nothing until
            // you know whether you are looking at the process that was playing or a new one.
            file.appendText(
                "${timeFormat.format(Date())} pid=${Process.myPid()} " +
                    "${Thread.currentThread().name}: $message\n"
            )
        }
    }
}
