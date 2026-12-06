package org.spotube.spotube.widget

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.palette.graphics.Palette
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.koin.core.context.GlobalContext
import org.spotube.spotube.media.PlaybackService
import org.spotube.spotube.modules.settings.SettingsProvider
import org.spotube.spotube.modules.settings.SettingsRepository
import org.spotube.spotube.modules.settings.SettingsViewModel

internal data class WidgetQueueEntry(
    val index: Int,
    val title: String,
    val artist: String
)

internal object WidgetPlaybackSync {

    private const val TAG = "SpotubeWidget"
    private const val ART_SIZE_PX = 360
    private const val ART_CORNER_PX = 72f
    private val CROSSFADE_STEPS = listOf(0, 3, 5, 8, 10, 12)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val publishLock = Mutex()

    private var appContext: Context? = null
    private var controller: MediaController? = null
    private var refreshJob: Job? = null
    private var artJob: Job? = null
    private var requestedArtKey: String? = null
    private var currentArtPath: String? = null
    private var lastBg: Int = DEFAULT_WIDGET_BG

    private data class Snapshot(
        val hasItem: Boolean,
        val title: String,
        val artist: String,
        val isPlaying: Boolean,
        val shuffleEnabled: Boolean,
        val repeatMode: Int,
        val crossfadeSeconds: Int,
        val queueEntries: List<WidgetQueueEntry>,
        val bg: Int,
        val artPath: String?
    )

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(
                    Player.EVENT_PLAYBACK_STATE_CHANGED,
                    Player.EVENT_IS_PLAYING_CHANGED,
                    Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_MEDIA_METADATA_CHANGED,
                    Player.EVENT_TIMELINE_CHANGED,
                    Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                    Player.EVENT_REPEAT_MODE_CHANGED
                )
            ) {
                scheduleRefresh()
            }
        }
    }

    fun ensureConnected(context: Context) {
        scope.launch {
            runCatching { ensureController(context) }
                .onSuccess { scheduleRefresh() }
                .onFailure { Log.w(TAG, "No se pudo conectar al servicio de reproducción", it) }
        }
    }

    fun release() {
        scope.launch {
            refreshJob?.cancel()
            artJob?.cancel()
            controller?.removeListener(listener)
            controller?.release()
            controller = null
            requestedArtKey = null
            lastBg = DEFAULT_WIDGET_BG
            clearArt()
        }
    }

    suspend fun togglePlayPause(context: Context) {
        withContext(Dispatchers.Main) {
            val c = ensureController(context)
            val nowPlaying = !c.isPlaying
            if (nowPlaying) c.play() else c.pause()
            publish(context.applicationContext, currentSnapshot(nowPlaying))
        }
        scheduleRefresh()
    }

    suspend fun skipNext(context: Context) {
        withContext(Dispatchers.Main) { ensureController(context).seekToNext() }
        scheduleRefresh()
    }

    suspend fun skipPrevious(context: Context) {
        withContext(Dispatchers.Main) { ensureController(context).seekToPrevious() }
        scheduleRefresh()
    }

    suspend fun jumpToQueueIndex(context: Context, index: Int) {
        withContext(Dispatchers.Main) {
            val c = ensureController(context)
            if (index in 0 until c.mediaItemCount) {
                c.seekToDefaultPosition(index)
                if (!c.isPlaying) c.play()
            }
        }
        scheduleRefresh()
    }

    suspend fun toggleShuffle(context: Context) {
        withContext(Dispatchers.Main) {
            val c = ensureController(context)
            c.shuffleModeEnabled = !c.shuffleModeEnabled
            publish(context.applicationContext, currentSnapshot(null))
        }
        scheduleRefresh()
    }

    suspend fun cycleRepeatMode(context: Context) {
        withContext(Dispatchers.Main) {
            val c = ensureController(context)
            c.repeatMode = when (c.repeatMode) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
            publish(context.applicationContext, currentSnapshot(null))
        }
        scheduleRefresh()
    }

    suspend fun cycleCrossfade(context: Context) {
        withContext(Dispatchers.Main) {
            val app = context.applicationContext
            appContext = app
            val current = readCrossfadeSeconds(app)
            val idx = CROSSFADE_STEPS.indexOfFirst { it >= current }
            val next = if (idx == -1 || idx + 1 >= CROSSFADE_STEPS.size) {
                CROSSFADE_STEPS.first()
            } else {
                CROSSFADE_STEPS[idx + 1]
            }

            WidgetStore.prefs(app).edit().putInt(WidgetStore.CROSSFADE_SECONDS, next).apply()

            runCatching {
                val koin = GlobalContext.getOrNull()
                val vm = koin?.getOrNull<SettingsViewModel>()
                if (vm != null) {
                    vm.updateSettings { copy(crossfadeSeconds = next) }
                } else {
                    val repo = koin?.getOrNull<SettingsRepository>()
                    val curSettings = repo?.userSettings?.value
                    if (repo != null && curSettings != null) {
                        repo.updateSettings(curSettings.copy(crossfadeSeconds = next))
                    }
                }
            }

            publish(app, currentSnapshot(null))
        }
    }

    private fun readCrossfadeSeconds(context: Context): Int {
        val fromKoin = runCatching {
            GlobalContext.getOrNull()?.getOrNull<SettingsProvider>()?.settingsState?.value?.crossfadeSeconds
        }.getOrNull()
        if (fromKoin != null) {
            WidgetStore.prefs(context).edit().putInt(WidgetStore.CROSSFADE_SECONDS, fromKoin).apply()
            return fromKoin
        }
        return WidgetStore.prefs(context).getInt(WidgetStore.CROSSFADE_SECONDS, 0)
    }

    private suspend fun ensureController(context: Context): MediaController =
        withContext(Dispatchers.Main) {
            val app = context.applicationContext
            appContext = app
            controller?.takeIf { it.isConnected }?.let { return@withContext it }
            controller?.removeListener(listener)
            controller?.release()
            controller = null

            val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
            suspendCancellableCoroutine<MediaController> { cont ->
                val future = MediaController.Builder(app, token).buildAsync()
                future.addListener({
                    try {
                        val c = future.get()
                        c.addListener(listener)
                        controller = c
                        cont.resume(c)
                    } catch (e: Exception) {
                        cont.resumeWithException(e)
                    }
                }, ContextCompat.getMainExecutor(app))
                cont.invokeOnCancellation { future.cancel(true) }
            }
        }

    private fun scheduleRefresh() {
        refreshJob?.cancel()
        refreshJob = scope.launch {
            delay(50)
            refresh()
        }
    }

    private suspend fun refresh() {
        val app = appContext ?: return
        val c = controller?.takeIf { it.isConnected }
        val item = c?.currentMediaItem

        if (c == null || item == null) {
            artJob?.cancel()
            requestedArtKey = null
            lastBg = DEFAULT_WIDGET_BG
            clearArt()
            publish(app, currentSnapshot(null))
            return
        }

        val metadata = c.mediaMetadata
        val key = "${item.mediaId}|${metadata.artworkData?.size}|${metadata.artworkUri}"
        if (key != requestedArtKey) {
            requestedArtKey = key
            artJob?.cancel()
            artJob = scope.launch { loadArt(app, metadata) }
        }
        publish(app, currentSnapshot(null))
    }

    private suspend fun loadArt(app: Context, metadata: MediaMetadata) {
        val (bg, bitmap) = withContext(Dispatchers.IO) { buildArtwork(metadata) }
        val newPath = withContext(Dispatchers.IO) { writeArtwork(app, bitmap) }
        val oldPath = currentArtPath
        lastBg = bg
        currentArtPath = newPath
        publish(app, currentSnapshot(null))
        if (oldPath != null && oldPath != newPath) {
            withContext(Dispatchers.IO) { File(oldPath).delete() }
        }
    }

    private fun currentSnapshot(playingOverride: Boolean?): Snapshot {
        val app = appContext
        val c = controller?.takeIf { it.isConnected }
        val md = c?.mediaMetadata

        val queue = mutableListOf<WidgetQueueEntry>()
        if (c != null && c.mediaItemCount > 0) {
            val curIdx = c.currentMediaItemIndex.coerceAtLeast(0)
            val maxItems = minOf(6, c.mediaItemCount - (curIdx + 1))
            for (offset in 1..maxItems) {
                val idx = curIdx + offset
                val item = c.getMediaItemAt(idx)
                val qTitle = item.mediaMetadata.title?.toString().orEmpty().ifBlank { "Pista ${idx + 1}" }
                val qArtist = item.mediaMetadata.artist?.toString().orEmpty()
                queue.add(WidgetQueueEntry(index = idx, title = qTitle, artist = qArtist))
            }
        }

        val cf = if (app != null) readCrossfadeSeconds(app) else 0

        return Snapshot(
            hasItem = c?.currentMediaItem != null,
            title = md?.title?.toString().orEmpty(),
            artist = md?.artist?.toString().orEmpty(),
            isPlaying = playingOverride ?: (c?.isPlaying == true),
            shuffleEnabled = c?.shuffleModeEnabled == true,
            repeatMode = c?.repeatMode ?: Player.REPEAT_MODE_OFF,
            crossfadeSeconds = cf,
            queueEntries = queue,
            bg = lastBg,
            artPath = currentArtPath
        )
    }

    private fun clearArt() {
        currentArtPath?.let { File(it).delete() }
        currentArtPath = null
    }

    private suspend fun publish(app: Context, snapshot: Snapshot) {
        publishLock.withLock {
            val sp = WidgetStore.prefs(app)
            val nextSeq = sp.getLong(WidgetStore.UPDATE_SEQ, 0L) + 1L
            val serializedQueue = snapshot.queueEntries.joinToString("\n") { entry ->
                "${entry.index}\t${entry.title.replace("\t", " ").replace("\n", " ")}\t${entry.artist.replace("\t", " ").replace("\n", " ")}"
            }
            sp.edit()
                .putBoolean(WidgetStore.HAS_ITEM, snapshot.hasItem)
                .putBoolean(WidgetStore.IS_PLAYING, snapshot.isPlaying)
                .putString(WidgetStore.TITLE, snapshot.title)
                .putString(WidgetStore.ARTIST, snapshot.artist)
                .putBoolean(WidgetStore.SHUFFLE_ENABLED, snapshot.shuffleEnabled)
                .putInt(WidgetStore.REPEAT_MODE, snapshot.repeatMode)
                .putInt(WidgetStore.CROSSFADE_SECONDS, snapshot.crossfadeSeconds)
                .putString(WidgetStore.QUEUE_DATA, serializedQueue)
                .putInt(WidgetStore.BG_COLOR, snapshot.bg)
                .putString(WidgetStore.ART_PATH, snapshot.artPath)
                .putLong(WidgetStore.UPDATE_SEQ, nextSeq)
                .commit()
            WidgetStore.revision = nextSeq

            val widget = SpotubeWidget()
            GlanceAppWidgetManager(app).getGlanceIds(SpotubeWidget::class.java).forEach { glanceId ->
                runCatching { widget.update(app, glanceId) }
                    .onFailure { Log.w(TAG, "Fallo al actualizar el widget", it) }
            }
        }
    }

    private fun buildArtwork(metadata: MediaMetadata): Pair<Int, Bitmap?> {
        val source = loadArtwork(metadata) ?: return DEFAULT_WIDGET_BG to null
        val square = squareCrop(source, ART_SIZE_PX)
        return darkMutedColor(square) to roundAllCorners(square, ART_CORNER_PX)
    }

    private fun writeArtwork(app: Context, bitmap: Bitmap?): String? {
        if (bitmap == null) return null
        val target = File(app.cacheDir, "widget_art_${System.nanoTime()}.png")
        val temp = File(app.cacheDir, target.name + ".tmp")
        val ok = runCatching {
            temp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            temp.renameTo(target)
        }.getOrDefault(false)
        temp.delete()
        return if (ok && target.exists()) target.absolutePath else null
    }

    private fun loadArtwork(metadata: MediaMetadata): Bitmap? {
        metadata.artworkData?.let { bytes ->
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { return it }
        }
        val url = metadata.artworkUri?.toString()
            ?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
            ?: return null
        return runCatching {
            val connection = URL(url).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 5_000
                connection.readTimeout = 5_000
                connection.inputStream.use { BitmapFactory.decodeStream(it) }
            } finally {
                connection.disconnect()
            }
        }.getOrNull()
    }

    private fun squareCrop(src: Bitmap, size: Int): Bitmap {
        val side = minOf(src.width, src.height)
        val x = (src.width - side) / 2
        val y = (src.height - side) / 2
        val cropped = Bitmap.createBitmap(src, x, y, side, side)
        return Bitmap.createScaledBitmap(cropped, size, size, true)
    }

    private fun darkMutedColor(bitmap: Bitmap): Int {
        val palette = Palette.from(bitmap).maximumColorCount(16).generate()
        val swatch = palette.darkMutedSwatch
            ?: palette.mutedSwatch
            ?: palette.darkVibrantSwatch
            ?: palette.dominantSwatch
        var color = swatch?.rgb ?: return DEFAULT_WIDGET_BG
        if (ColorUtils.calculateLuminance(color) > 0.15) {
            color = ColorUtils.blendARGB(color, AndroidColor.BLACK, 0.45f)
        }
        return color or 0xFF000000.toInt()
    }

    private fun roundAllCorners(src: Bitmap, radius: Float): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val path = Path().apply {
            addRoundRect(
                RectF(0f, 0f, src.width.toFloat(), src.height.toFloat()),
                radius,
                radius,
                Path.Direction.CW
            )
        }
        canvas.clipPath(path)
        canvas.drawBitmap(src, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG))
        return out
    }
}
