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

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.os.Bundle

/**
 * Home screen widget that is the player when small and the player with the song's lyrics when made taller
 * (see [LyricsWidget]).
 */
class LyricsWidgetProvider : AppWidgetProvider() {

    override fun onEnabled(context: Context) = LyricsWidget.start(context)

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) =
        LyricsWidget.start(context)

    /** Resized: it may have crossed the small / large line, so both forms redraw the ones that are theirs now. */
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        LyricsWidget.start(context)
        NowPlayingWidget.refresh(context)
        LyricsWidget.refresh(context)
    }

    override fun onDisabled(context: Context) = LyricsWidget.stop(context)
}
