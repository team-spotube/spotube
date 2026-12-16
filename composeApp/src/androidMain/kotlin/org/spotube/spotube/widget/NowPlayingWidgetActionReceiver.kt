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

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch
import org.spotube.spotube.core.remote.RemoteControlCommand
import org.spotube.spotube.media.PlaybackService

/**
 * Runs the widget's Play / Pause / Next / Previous, on this device or, while remote-controlling another
 * Spotube device, on that one. Not exported: these actions must stay unreachable by other apps
 * (the provider itself has to be exported for the system's widget broadcasts).
 */
class NowPlayingWidgetActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val remoteCommand = when (action) {
            NowPlayingWidget.ACTION_REMOTE_TOGGLE -> RemoteControlCommand.TogglePlayPause
            NowPlayingWidget.ACTION_REMOTE_NEXT -> RemoteControlCommand.SkipNext
            NowPlayingWidget.ACTION_REMOTE_PREVIOUS -> RemoteControlCommand.SkipPrevious
            else -> null
        }
        WidgetTrace.log(context, "click action=$action remote=$remoteCommand")
        if (action == NowPlayingWidget.ACTION_PLAY && remoteCommand == null) {
            startPlaybackService(context)
        }
        val pending = goAsync()
        NowPlayingWidget.start(context)
        NowPlayingWidget.scope.launch {
            try {
                if (remoteCommand != null) NowPlayingWidget.sendRemote(remoteCommand)
                else NowPlayingWidget.handleLocal(action, intent.getLongExtra(LyricsWidget.EXTRA_SEEK_MS, -1L))
                WidgetTrace.log(context, "action $action returned")
            } catch (e: Exception) {
                WidgetTrace.log(context, "action $action failed: $e")
                Log.w("NowPlayingWidget", "Widget action $action failed", e)
            } finally {
                pending.finish()
            }
        }
    }

    /**
     * Play must hold a foreground service, or the system kills playback once the click is over: the
     * app has no activity and nothing else keeping it alive.
     *
     * A refusal (Android 12+ blocks some background foreground-service starts) is traced instead
     * of thrown: the play itself runs in-process right after this, just without the service.
     */
    private fun startPlaybackService(context: Context) {
        try {
            ContextCompat.startForegroundService(
                context,
                Intent(context, PlaybackService::class.java)
                    .setAction(PlaybackService.ACTION_PLAY_FROM_WIDGET))
            WidgetTrace.log(context, "foreground service start requested")
        } catch (e: Exception) {
            WidgetTrace.log(context, "foreground service start refused: $e")
        }
    }
}
