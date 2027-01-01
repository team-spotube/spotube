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

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.PowerManager
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import androidx.core.graphics.ColorUtils
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.size.Size
import coil3.toBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import org.spotube.plugin_interfaces.plugin_apis.lyrics.LyricsLine
import org.spotube.spotube.R
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.i18n.getString
import org.spotube.spotube.modules.lyrics.LyricLineFollower
import org.spotube.spotube.modules.lyrics.LYRIC_GAP_TEXT
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.widget_lyrics_none
import spotube.composeapp.generated.resources.widget_next
import spotube.composeapp.generated.resources.widget_nothing_playing
import spotube.composeapp.generated.resources.widget_open_to_play
import spotube.composeapp.generated.resources.widget_pause
import spotube.composeapp.generated.resources.widget_play
import spotube.composeapp.generated.resources.widget_previous

/**
 * The home screen "Lyrics" widget, which changes with the size it is given.
 *
 * Small (under [LYRICS_MIN_HEIGHT_DP] tall) it is the Now Playing player, drawn by [NowPlayingWidget]: disc, song,
 * previous / play-pause / next, and no lyrics. Made taller it keeps the buttons and shows the song with its lyrics
 * in fixed rows: the line being sung is always in the same row, enlarged with an accent bar, and every line change
 * glides the lines up by one row (a [android.widget.ViewFlipper] playing a slide, res/anim/widget_lyric_*). A tap
 * on a row jumps playback to that line.
 *
 * Lines are one picture in the theme's font (a widget can't load one). A line change is a partial update: one
 * picture, the flip and the row taps, never the whole layout.
 *
 * It costs nothing until one is placed. It follows the lyrics only (never the playback position), and draws
 * nothing while the screen is off; turning the screen on draws the current line at once.
 */
object LyricsWidget : KoinComponent {
    private const val TAG = "LyricsWidget"

    /** A widget this tall (dp) or more shows lyrics; shorter ones are the plain player. */
    const val LYRICS_MIN_HEIGHT_DP = 200
    const val EXTRA_SEEK_MS = "org.spotube.spotube.widget.SEEK_MS"
    private const val COVER_PX = 128
    private const val COVER_RADIUS_PX = 28f
    private const val HEADER_DP = 76 // cover row and its divider, above the lyrics
    private const val CONTROLS_DP = 64 // the button row, below the lyrics
    private const val SLOT_DP = 48 // one lyric row; res/layout/widget_lyrics.xml has the same height per tap zone
    private const val MAX_SLOTS = 9
    private const val PLAYER_BUTTON_DP = 46
    private const val SEEK_REQUEST_CODE = 30
    private const val AREA_MAX_SIDE_PX = 900f // the system refuses updates whose bitmaps add up to about four screens
    private const val CARD_MAX_SIDE_PX = 700f
    private const val HEADER_MAX_WIDTH_PX = 640f
    /** A bit longer than the glide (res/anim/widget_lyric_*, 520 ms). */
    private const val SETTLE_MS = 800L

    private val zoneIds = intArrayOf(
        R.id.lw_zone0, R.id.lw_zone1, R.id.lw_zone2, R.id.lw_zone3, R.id.lw_zone4,
        R.id.lw_zone5, R.id.lw_zone6, R.id.lw_zone7, R.id.lw_zone8)

    private var job: Job? = null
    private var follower: LyricLineFollower? = null
    private var screenReceiver: BroadcastReceiver? = null
    private var last: State? = null
    private var cachedCover: Pair<Any, Cover>? = null

    // Per widget: what its layout was last built from, what the lyrics picture showed, and which flipper page is up.
    private val builtFor = HashMap<Int, Any>()
    private val shownFor = HashMap<Int, Any>()
    private val shownChild = HashMap<Int, Int>()
    /** Whether each widget's button shows pause; a change of it alone only redraws the button, not the lyrics. */
    private val playingFor = HashMap<Int, Boolean>()
    /** Widgets whose glide has finished and that are owed an update without its flip, see [settleLater]. */
    private val settlePending = HashSet<Int>()
    private val settleJobs = HashMap<Int, Job>()

    fun startIfPlaced(context: Context) {
        if (allIds(context).isNotEmpty()) start(context)
    }

    internal fun allIds(context: Context): IntArray =
        AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, LyricsWidgetProvider::class.java))

    /** The placed widgets that are small, which [NowPlayingWidget] draws as its player. */
    internal fun smallIds(context: Context): IntArray {
        val manager = AppWidgetManager.getInstance(context)
        return allIds(context).filter { widgetSizeDp(context, manager, it).second < LYRICS_MIN_HEIGHT_DP }.toIntArray()
    }

    fun start(context: Context) {
        val app = context.applicationContext
        NowPlayingWidget.start(app) // draws this widget while it is small
        if (job?.isActive == true) return
        val player = get<AudioPlayerInterface>()
        get<AudioPlayerQueue>() // restores the last queue, so the lyrics of the last song show from a cold start
        val lyrics = LyricLineFollower().also { it.start() }
        follower = lyrics
        job = NowPlayingWidget.scope.launch {
            combine(
                player.currentMediaItemFlow,
                combine(lyrics.lines, lyrics.index) { lines, index -> lines to index },
                player.playerStateFlow,
                NowPlayingWidget.skinFlow(app),
            ) { item, (lines, index), playerState, skin ->
                State(
                    title = item?.title,
                    artist = item?.artist,
                    cover = item?.coverBytes?.takeIf { it.isNotEmpty() } ?: item?.coverURL?.takeIf { it.isNotBlank() },
                    lines = lines,
                    index = index,
                    playing = playerState == PlayerState.PLAYING,
                    skin = skin)
            }.distinctUntilChanged().collectLatest { state ->
                last = state
                try {
                    render(app, state)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Render failed", e)
                }
            }
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                builtFor.clear() // the screen was off, so draw it all again
                refresh(app)
            }
        }
        screenReceiver = receiver
        app.registerReceiver(receiver, IntentFilter(Intent.ACTION_SCREEN_ON))
    }

    fun stop(context: Context) {
        job?.cancel()
        job = null
        follower?.stop()
        follower = null
        screenReceiver?.let { runCatching { context.applicationContext.unregisterReceiver(it) } }
        screenReceiver = null
        last = null
        cachedCover = null
        builtFor.clear()
        shownFor.clear()
        shownChild.clear()
        playingFor.clear()
        settlePending.clear()
        settleJobs.values.forEach { it.cancel() }
        settleJobs.clear()
        NowPlayingWidget.stopIfUnused(context)
    }

    /** Draws the latest state again (the widget was resized, or the screen came on). */
    fun refresh(context: Context) {
        val state = last ?: return
        val app = context.applicationContext
        NowPlayingWidget.scope.launch {
            try {
                render(app, state)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Refresh failed", e)
            }
        }
    }

    private suspend fun render(context: Context, state: State) {
        val manager = AppWidgetManager.getInstance(context)
        val all = allIds(context)
        if (all.isEmpty()) {
            stop(context)
            return
        }
        if (!context.getSystemService(PowerManager::class.java).isInteractive) return // redrawn at screen on
        val large = all.filter { widgetSizeDp(context, manager, it).second >= LYRICS_MIN_HEIGHT_DP }
        if (large.isEmpty()) return
        val texts = Texts(
            title = state.title ?: getString(Res.string.widget_nothing_playing),
            artist = state.artist ?: getString(Res.string.widget_open_to_play),
            noLyrics = getString(Res.string.widget_lyrics_none),
            play = getString(Res.string.widget_play),
            pause = getString(Res.string.widget_pause),
            next = getString(Res.string.widget_next),
            previous = getString(Res.string.widget_previous))
        val cached = cachedCover?.takeIf { it.first == state.cover }?.second
        draw(context, manager, large, state, texts, cached)
        if (state.cover != null && cached == null) {
            val loaded = loadCover(context, state.cover) ?: return
            cachedCover = state.cover to loaded
            draw(context, manager, large, state, texts, loaded)
        }
    }

    private fun draw(context: Context, manager: AppWidgetManager, ids: List<Int>, state: State, texts: Texts, cover: Cover?) {
        val accent = cover?.accent ?: PlayOrb.DEFAULT_ACCENT
        val look = state.skin ?: plainSkin(PlayOrb.pair(accent).first)
        ids.forEach { id ->
            val (widthDp, heightDp) = widgetSizeDp(context, manager, id)
            val areaDp = heightDp - HEADER_DP - CONTROLS_DP
            val slots = (areaDp / SLOT_DP).coerceIn(1, MAX_SLOTS)
            val structure = listOf(
                state.title, state.artist, state.cover, state.skin, cover?.accent, widthDp, heightDp)
            val settle = settlePending.remove(id)
            val fullUpdate = settle || builtFor[id] != structure
            if (fullUpdate) builtFor[id] = structure

            // What the rows show, and whether that moved: a moved picture is flipped to, so the lines glide up.
            val shows = listOf(state.title, state.index, state.lines.size, state.skin, slots, widthDp, areaDp)
            val moved = shownFor[id] != shows
            if (moved) Log.d(TAG, "rows change: title=${state.title} index=${state.index} lines=${state.lines.size} slots=$slots")
            val playingChanged = playingFor[id] != state.playing
            playingFor[id] = state.playing
            if (!moved && !fullUpdate) {
                // Play/pause (or a pause from elsewhere) touches only the button: redrawing the rows would flash them.
                if (playingChanged) {
                    val button = RemoteViews(context.packageName, R.layout.widget_lyrics)
                    button.applyPlayButton(context, state, texts)
                    manager.partiallyUpdateAppWidget(id, button)
                }
                return@forEach
            }
            shownFor[id] = shows
            val glide = moved && shownChild.containsKey(id)
            val page = if (glide) 1 - (shownChild[id] ?: 1) else shownChild[id] ?: 0
            shownChild[id] = page

            val lyrics = drawLyrics(context, look, state, texts, widthDp, areaDp, slots)
            val views = if (fullUpdate) {
                buildViews(context, state, texts, cover, look, widthDp, heightDp)
            } else {
                RemoteViews(context.packageName, R.layout.widget_lyrics)
            }
            if (glide) {
                views.setImageViewBitmap(if (page == 0) R.id.lw_frame_a else R.id.lw_frame_b, lyrics)
                views.setDisplayedChild(R.id.lw_flipper, page)
                settleLater(context, id)
            } else {
                // No flip: the flipper stays on the page it shows, and both pages hold the same rows.
                views.setImageViewBitmap(R.id.lw_frame_a, lyrics)
                views.setImageViewBitmap(R.id.lw_frame_b, lyrics)
            }
            applyZones(context, views, state, slots)
            if (fullUpdate) manager.updateAppWidget(id, views) else manager.partiallyUpdateAppWidget(id, views)
        }
    }

    /**
     * The system keeps its own copy of the widget and the launcher re-applies all of it on every update, so the
     * "show the other page" of a glide would slide the lyrics in again at the next play/pause tap. Once the glide
     * has run, one update that leaves the flip out replaces that copy.
     */
    private fun settleLater(context: Context, id: Int) {
        settleJobs.remove(id)?.cancel()
        settleJobs[id] = NowPlayingWidget.scope.launch {
            delay(SETTLE_MS)
            settlePending.add(id)
            refresh(context)
        }
    }

    /** The row of the sung line: second from the top, third on big widgets, so a few lines before it stay in view. */
    private fun sungSlot(slots: Int): Int = if (slots >= 6) 2 else if (slots >= 3) 1 else 0

    /** The line shown in [slot] when [index] is sung, or -1 when there is none (past either end). */
    private fun lineAt(state: State, slots: Int, slot: Int): Int {
        val i = state.index.coerceAtLeast(-1) - sungSlot(slots) + slot
        return if (i in state.lines.indices) i else -1
    }

    /** A tap on a row seeks to its line; rows without one, and the rest of the card, open the app. */
    private fun applyZones(context: Context, views: RemoteViews, state: State, slots: Int) {
        val open = NowPlayingWidget.openApp(context)
        zoneIds.forEachIndexed { slot, zone ->
            views.setViewVisibility(zone, if (slot < slots) View.VISIBLE else View.GONE)
            val line = if (slot < slots) lineAt(state, slots, slot) else -1
            views.setOnClickPendingIntent(
                zone,
                if (line < 0) open
                else PendingIntent.getBroadcast(
                    context,
                    SEEK_REQUEST_CODE + slot,
                    Intent(context, NowPlayingWidgetActionReceiver::class.java)
                        .setAction(NowPlayingWidget.ACTION_SEEK)
                        .putExtra(EXTRA_SEEK_MS, state.lines[line].time),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        }
    }

    private fun buildViews(
        context: Context,
        state: State,
        texts: Texts,
        cover: Cover?,
        look: WidgetSkin,
        widthDp: Int,
        heightDp: Int,
    ): RemoteViews = RemoteViews(context.packageName, R.layout.widget_lyrics).apply {
        val d = context.resources.displayMetrics.density
        val skin = state.skin
        val accent = cover?.accent ?: PlayOrb.DEFAULT_ACCENT

        // The card is its own static layer; the header and lyrics draw over it.
        if (skin != null) {
            setViewVisibility(R.id.lw_glass, View.GONE)
            setViewVisibility(R.id.lw_shade, View.GONE)
            setViewVisibility(R.id.lw_skin_card, View.VISIBLE)
            val cardScale = d * minOf(1f, CARD_MAX_SIDE_PX / (maxOf(widthDp, heightDp) * d))
            setImageViewBitmap(R.id.lw_skin_card, skin.cardBitmap(widthDp, heightDp, cardScale))
        } else {
            setViewVisibility(R.id.lw_glass, View.VISIBLE)
            setViewVisibility(R.id.lw_shade, View.VISIBLE)
            setViewVisibility(R.id.lw_skin_card, View.GONE)
            setInt(R.id.lw_glass, "setColorFilter", NowPlayingWidget.glassTint(accent))
        }
        setImageViewBitmap(R.id.lw_header, drawHeader(context, look, texts, cover, widthDp))

        // Buttons: the player's own, in the theme's button.
        setImageViewBitmap(R.id.lw_play_bg, skin?.buttonBitmap(PLAYER_BUTTON_DP, d) ?: PlayOrb.draw(accent))
        setInt(R.id.lw_play_pause, "setColorFilter", skin?.buttonGlyph ?: Color.WHITE)
        setInt(R.id.lw_previous, "setColorFilter", look.text)
        setInt(R.id.lw_next, "setColorFilter", look.text)
        applyPlayButton(context, state, texts)
        setContentDescription(R.id.lw_next, texts.next)
        setContentDescription(R.id.lw_previous, texts.previous)
        val open = NowPlayingWidget.openApp(context)
        setOnClickPendingIntent(R.id.lw_frame, open)
        setOnClickPendingIntent(R.id.lw_header, open)
        setOnClickPendingIntent(R.id.lw_next, NowPlayingWidget.broadcast(context, NowPlayingWidget.ACTION_NEXT, 2))
        setOnClickPendingIntent(R.id.lw_previous, NowPlayingWidget.broadcast(context, NowPlayingWidget.ACTION_PREVIOUS, 3))
    }

    /** The play/pause glyph, its description and what a tap does: the only part of the widget that follows playing. */
    private fun RemoteViews.applyPlayButton(context: Context, state: State, texts: Texts) {
        setImageViewResource(R.id.lw_play_pause, if (state.playing) R.drawable.ic_widget_pause else R.drawable.ic_widget_play)
        setContentDescription(R.id.lw_play_pause, if (state.playing) texts.pause else texts.play)
        setOnClickPendingIntent(
            R.id.lw_play_pause,
            when {
                state.playing -> NowPlayingWidget.broadcast(context, NowPlayingWidget.ACTION_PAUSE, 4)
                state.title != null -> NowPlayingWidget.broadcast(context, NowPlayingWidget.ACTION_PLAY, NowPlayingWidget.PLAY_REQUEST_CODE)
                else -> NowPlayingWidget.openApp(context) // nothing loaded: playing would not start the service
            })
    }

    /** The cover, title and artist with a hairline under them, as a see-through picture [HEADER_DP] tall. */
    private fun drawHeader(context: Context, look: WidgetSkin, texts: Texts, cover: Cover?, widthDp: Int): Bitmap {
        val metrics = context.resources.displayMetrics
        val fontScale = context.resources.configuration.fontScale
        val d = metrics.density * minOf(1f, HEADER_MAX_WIDTH_PX / (widthDp * metrics.density))
        val w = (widthDp * d).toInt().coerceAtLeast(1)
        val h = (HEADER_DP * d).toInt()
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val pad = 18 * d
        val coverSize = 40 * d
        var textLeft = pad
        if (cover != null) {
            canvas.drawBitmap(cover.rounded, null, RectF(pad, pad, pad + coverSize, pad + coverSize), Paint(Paint.FILTER_BITMAP_FLAG))
            textLeft += coverSize + 12 * d
        }
        val headerWidth = (w - textLeft - pad).toInt()
        val top = look.layout(texts.title, 14f * d * fontScale, look.text, headerWidth, 1, bold = true)
        val sub = look.layout(texts.artist, 12f * d * fontScale, look.muted, headerWidth, 1)
        val textTop = pad + (coverSize - top.height - sub.height) / 2f
        canvas.drawLayout(top, textLeft, textTop)
        canvas.drawLayout(sub, textLeft, textTop + top.height)
        val line = Paint().apply { color = ColorUtils.setAlphaComponent(look.border, 160) }
        val y = pad + coverSize + 10 * d
        canvas.drawRect(pad, y, w - pad, y + maxOf(1f, d), line)
        return out
    }

    /**
     * The lyric rows as one see-through picture [areaDp] tall, [SLOT_DP] per row from the top. The sung line is
     * always in [sungSlot], enlarged and marked with an accent bar; the others get smaller and fainter the
     * further they are. Without lyrics one muted line says so.
     */
    private fun drawLyrics(context: Context, look: WidgetSkin, state: State, texts: Texts, widthDp: Int, areaDp: Int, slots: Int): Bitmap {
        val metrics = context.resources.displayMetrics
        val fontScale = context.resources.configuration.fontScale
        val d = metrics.density * minOf(1f, AREA_MAX_SIDE_PX / (maxOf(widthDp, areaDp) * metrics.density))
        val w = (widthDp * d).toInt().coerceAtLeast(1)
        val out = Bitmap.createBitmap(w, (areaDp * d).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val left = 30 * d // room for the accent bar marking the sung line
        val textWidth = (w - left - 18 * d).toInt()
        val sung = sungSlot(slots)
        // The theme's primary colour marks the sung line; the plain look keeps white, its accent is the cover's.
        val highlight = if (state.skin != null) look.accent else look.text
        if (state.lines.isEmpty()) {
            val none = look.layout(texts.noLyrics, 15f * d * fontScale, ColorUtils.setAlphaComponent(look.muted, 200), textWidth, 2)
            canvas.drawLayout(none, left, sung * SLOT_DP * d + (SLOT_DP * d - none.height) / 2f)
            return out
        }
        for (slot in 0 until slots) {
            val line = lineAt(state, slots, slot)
            if (line < 0) continue
            val current = slot == sung
            val distance = kotlin.math.abs(slot - sung)
            val alpha = if (current) 255 else (215 - 55 * (distance - 1)).coerceIn(70, 215)
            val text = state.lines[line].text.trim().ifEmpty { LYRIC_GAP_TEXT }
            val laidOut = look.layout(
                text,
                (if (current) 20f else 14f) * d * fontScale,
                ColorUtils.setAlphaComponent(if (current) highlight else look.muted, alpha),
                textWidth,
                2,
                bold = current)
            val top = slot * SLOT_DP * d + (SLOT_DP * d - laidOut.height) / 2f
            if (current) {
                val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = highlight }
                canvas.drawRoundRect(RectF(18 * d, top + 2 * d, 21 * d, top + laidOut.height - 2 * d), 2 * d, 2 * d, bar)
            }
            canvas.drawLayout(laidOut, left, top)
        }
        return out
    }

    private suspend fun loadCover(context: Context, model: Any): Cover? = withContext(Dispatchers.IO) {
        runCatching {
            val request = ImageRequest.Builder(context)
                .data(model)
                .size(Size(COVER_PX, COVER_PX))
                .allowHardware(false) // RemoteViews can't carry hardware bitmaps
                .build()
            SingletonImageLoader.get(context).execute(request).image?.toBitmap()?.let { raw ->
                val side = minOf(raw.width, raw.height)
                val square = Bitmap.createBitmap(raw, (raw.width - side) / 2, (raw.height - side) / 2, side, side)
                Cover(
                    rounded = roundedSquare(Bitmap.createScaledBitmap(square, COVER_PX, COVER_PX, true)),
                    accent = android.app.WallpaperColors.fromBitmap(raw).primaryColor.toArgb())
            }
        }.onFailure { Log.w(TAG, "Failed to load cover", it) }.getOrNull()
    }

    private fun roundedSquare(source: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = android.graphics.BitmapShader(source, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP)
        }
        Canvas(out).drawRoundRect(RectF(0f, 0f, out.width.toFloat(), out.height.toFloat()), COVER_RADIUS_PX, COVER_RADIUS_PX, paint)
        return out
    }

    private class Cover(val rounded: Bitmap, val accent: Int)

    private class Texts(
        val title: String,
        val artist: String,
        val noLyrics: String,
        val play: String,
        val pause: String,
        val next: String,
        val previous: String,
    )

    private data class State(
        val title: String?,
        val artist: String?,
        val cover: Any?,
        val lines: List<LyricsLine>,
        /** The sung line, -1 before the first one. */
        val index: Int,
        val playing: Boolean,
        /** The selected theme's look, or null for the plain Millennium look (the cover-tinted glass card). */
        val skin: WidgetSkin?,
    )
}
