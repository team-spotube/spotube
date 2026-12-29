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

package org.spotube.spotube.media

import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import org.spotube.spotube.modules.settings.SettingsRepository
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.annotation.OptIn
import androidx.car.app.connection.CarConnection
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Observer
import androidx.media3.common.MediaItem as Media3MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionCommands
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.AsyncFunction
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.SettableFuture
import org.spotube.spotube.MainActivity
import org.spotube.spotube.R
import org.spotube.spotube.core.audioplayer.AudioPlayer
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.QueueEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.spotube.spotube.core.i18n.getString
import org.spotube.spotube.modules.lyrics.LyricLineFollower
import org.spotube.spotube.widget.WidgetTrace
import org.spotube.spotube.widget.NowPlayingWidget
import org.spotube.spotube.widget.LyricsWidget
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.notification_playback_channel_description
import spotube.composeapp.generated.resources.notification_playback_channel_name

@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService(), KoinComponent {
    private var placeholder: Notification? = null


    private val audioPlayer = inject<AudioPlayerInterface>().value as AudioPlayer
    private val audioPlayerQueue: AudioPlayerQueue by inject()
    private val settingsRepository: SettingsRepository by inject()
    private var lockScreenLyricsWanted = false
    private var carProjecting = false
    private val mediaBrowseHelper: MediaBrowseHelper by inject()
    private lateinit var librarySession: MediaLibrarySession

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val lyricFollower = LyricLineFollower()
    private val carConnection by lazy { CarConnection(this) }
    private var lyricJob: Job? = null
    private var lyricItemId: String? = null
    private var lyricOriginal: MediaMetadata? = null

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "onCreate")
        running = this
        WidgetTrace.log(this, "service created")

        createNotificationChannel()

        // Media3 posts the real playback notification; point it at our channel,
        // ID and monochrome icon so it replaces the placeholder below in place.
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this)
                .setChannelId(CHANNEL_ID)
                .setNotificationId(NOTIFICATION_ID)
                .build()
                .apply { setSmallIcon(R.drawable.ic_stat_spotube) }
        )

        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // Short-lived placeholder until Media3 posts the playback notification. No localized text:
        // loading it here would block the main thread (see createNotificationChannel).
        placeholder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Spotube")
            .setSmallIcon(R.drawable.ic_stat_spotube)
            .setContentIntent(sessionActivity)
            .setOngoing(true)
            .build()

        // On Android 15+ a service created from the background (e.g. by a jam
        // sync or queue restoration) hits this in startForeground instead of at
        // the startForegroundService call site. Don't crash: playback keeps
        // running in-process, just without the notification until the app is
        // foregrounded and the service can start properly.
        ensureForeground("onCreate")

        // A media app that is playing but is not a foreground service is a background service,
        // and Android kills those: the song stops on its own, usually right after the task goes
        // away, with nothing left on screen but the launcher's last widget frame. Media3
        // promotes the service when playback starts, but that promotion is refused when the
        // service was started from the background, so re-assert it on every play.
        audioPlayer.player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                WidgetTrace.log(
                    this@PlaybackService,
                    "isPlaying=$isPlaying foreground=${isServiceForeground()}",
                )
                // Media3 leaves the foreground when playback pauses, so every play has to be able
                // to promote the service again.
                if (isPlaying) ensureForeground("play")
            }
        })

        val bitmapLoader = SafeBitmapLoader(
            DataSourceBitmapLoader.Builder(this)
                .setMaximumOutputDimension(resolveMaxBitmapDimension())
                .build()
        )

        librarySession =
            MediaLibrarySession.Builder(this, audioPlayer.player, LibrarySessionCallback())
                .setSessionActivity(sessionActivity)
                .setBitmapLoader(bitmapLoader)
                .build()

        addSession(librarySession)
        carConnection.type.observeForever(carConnectionObserver)
        serviceScope.launch {
            settingsRepository.userSettings
                .map { it.lyrics.lockScreenLyrics }
                .distinctUntilChanged()
                .collect { wanted ->
                    withContext(Dispatchers.Main) {
                        lockScreenLyricsWanted = wanted
                        updateSessionLyrics()
                    }
                }
        }

        Log.i(TAG, "Library session created")
    }

    /**
     * The channel must exist before startForeground, so it's created right away under the app name
     * and renamed once the localized strings load.
     *
     * Never `runBlocking { getString(...) }` here: onCreate runs on the main thread, and Compose
     * resources share one in-flight load per strings file. If App()'s stringResource started that
     * load on the main dispatcher first, blocking main to await it deadlocks the app on its
     * splash screen.
     */
    @SuppressLint("ObsoleteSdkInt")
    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java)
        fun channel(name: String, description: String? = null) =
            NotificationChannel(CHANNEL_ID, name, NotificationManager.IMPORTANCE_LOW).apply {
                this.description = description
                setShowBadge(false)
            }

        manager.createNotificationChannel(channel("Spotube"))
        serviceScope.launch {
            // Re-creating a channel with the same ID updates its name and description.
            manager.createNotificationChannel(
                channel(
                    name = getString(Res.string.notification_playback_channel_name),
                    description = getString(Res.string.notification_playback_channel_description)))
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession =
        librarySession

    /**
     * The widget's Play button lands here.
     *
     * It used to be a media-button intent, and Media3 forwards those straight to the raw ExoPlayer
     * this session is built on: [Player.play] only sets playWhenReady and never prepares, so after
     * the app had been swiped out of recents (the queue is restored into an *idle* player) the
     * press set a flag and nothing played. Run the app's own play path instead: it waits for the
     * restored queue and prepares it.
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_PLAY_FROM_WIDGET) {
            Log.i(TAG, "Play from widget")
            WidgetTrace.log(this, "onStartCommand: ${intent?.action}")
            serviceScope.launch {
                runCatching { audioPlayer.play() }
                    .onFailure { WidgetTrace.log(this@PlaybackService, "play() threw: $it") }
            }
            return START_STICKY
        }
        WidgetTrace.log(this, "onStartCommand: ${intent?.action}")
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onDestroy() {
        Log.i(TAG, "onDestroy")
        WidgetTrace.log(this, "service destroyed")
        if (running === this) running = null
        carConnection.type.removeObserver(carConnectionObserver)
        stopSessionLyrics()
        removeSession(librarySession)
        librarySession.release()
        super.onDestroy()
    }

    /**
     * Clearing the app out of recents pauses the music — and says so.
     *
     * The job here used to be "survive the swipe": pause, stop the service and even kill the
     * process, then later never stop at all. Neither is honest. Swiping away *is* a pause for the
     * user, and the widget must show a paused song rather than the frame the launcher was left with;
     * what must keep working is Play from the widget afterwards, which starts a fresh process on its
     * own ([ACTION_PLAY_FROM_WIDGET]).
     *
     * The pause is done on the main thread, synchronously: this callback is the last thing some ROMs
     * deliver before killing the process, so anything posted to a coroutine may never run. Pausing
     * also writes the position for the next process to resume from
     * ([org.spotube.spotube.core.audioplayer.AudioPlayer.play]).
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = audioPlayer.player
        WidgetTrace.log(
            this,
            "task removed: playWhenReady=${player.playWhenReady} state=${player.playbackState} " +
                "isPlaying=${player.isPlaying} items=${player.mediaItemCount} " +
                "pos=${player.currentPosition} foreground=${isServiceForeground()}",
        )
        if (player.playWhenReady || player.isPlaying) {
            runCatching {
                player.pause()
                WidgetTrace.log(this, "task removed: paused at ${player.currentPosition}ms")
            }.onFailure { WidgetTrace.log(this, "task removed: pause failed: $it") }
        }
        // Repaint now while the process is still here: the launcher keeps the last widget frame,
        // and a spinning disc over silence is what "it plays but there is no sound" looked like.
        runCatching { NowPlayingWidget.startIfPlaced(this) }
        runCatching { LyricsWidget.startIfPlaced(this) }
            .onFailure { WidgetTrace.log(this, "task removed: widget repaint failed: $it") }
    }

    /**
     * Promote the service to the foreground if it is not already there.
     *
     * `startForeground` is idempotent, but calling it while Media3 is already showing the playback
     * notification would replace it with the placeholder, so check first and leave Media3's own
     * promotion alone.
     */
    private fun ensureForeground(reason: String) {
        // Media3 promotes the service itself when playback starts, and calling startForeground
        // again would replace its play/pause notification with this placeholder: only step in
        // when the service really is not in the foreground.
        if (isServiceForeground()) return
        val notification = placeholder ?: return
        try {
            startForeground(NOTIFICATION_ID, notification)
            WidgetTrace.log(this, "startForeground ok ($reason)")
        } catch (e: Exception) {
            Log.w(TAG, "startForeground not allowed; continuing without notification", e)
            WidgetTrace.log(this, "startForeground refused ($reason): $e")
        }
    }

    /** Whether this service is currently running in the foreground (own-process query only). */
    @Suppress("DEPRECATION")
    /**
     * The lock screen, the notification and Android Auto's Now Playing show only the title and artist the session
     * publishes, so while the user wants lyrics there (or a car is projecting) the line being sung takes the
     * artist's place. Media3 builds that metadata from the current item (the player's playlist metadata is
     * ignored), so the current item's metadata is replaced in place: ExoPlayer applies a metadata-only change
     * without restarting playback. The app's own screens and widgets read their own copy of the queue.
     */
    private val carConnectionObserver = Observer<Int> { type ->
        carProjecting = type == CarConnection.CONNECTION_TYPE_PROJECTION
        updateSessionLyrics()
    }

    /** Main thread. */
    private fun updateSessionLyrics() {
        if (lockScreenLyricsWanted || carProjecting) startSessionLyrics() else stopSessionLyrics()
    }

    private fun startSessionLyrics() {
        if (lyricJob != null) return
        lyricFollower.start()
        lyricJob = serviceScope.launch {
            launch { lyricFollower.line.collect { line -> withContext(Dispatchers.Main) { showLyric(line) } } }
            launch {
                lyricFollower.window.collect { rows ->
                    withContext(Dispatchers.Main) {
                        librarySession.notifyChildrenChanged(
                            MediaBrowseHelper.MEDIA_ID_LYRICS, rows.size.coerceAtLeast(1), null)
                    }
                }
            }
        }
    }

    private fun stopSessionLyrics() {
        lyricJob?.cancel()
        lyricJob = null
        lyricFollower.stop()
        restoreLyricItem()
    }

    /** Main thread. Shows [line] as the current item's artist, or puts the real metadata back when it is null. */
    private fun showLyric(line: String?) {
        val player = audioPlayer.player
        val current = player.currentMediaItem
        if (lyricItemId != null && (line == null || lyricItemId != current?.mediaId)) restoreLyricItem()
        if (line == null || current == null) return
        val original = lyricOriginal.takeIf { lyricItemId == current.mediaId } ?: current.mediaMetadata
        lyricItemId = current.mediaId
        lyricOriginal = original
        player.replaceMediaItem(
            player.currentMediaItemIndex,
            current.buildUpon()
                .setMediaMetadata(original.buildUpon().setArtist(line).build())
                .build())
    }

    /** Main thread. Gives the item showing a lyric its own metadata back, wherever it is in the queue now. */
    private fun restoreLyricItem() {
        val id = lyricItemId ?: return
        val original = lyricOriginal ?: return
        lyricItemId = null
        lyricOriginal = null
        val player = audioPlayer.player
        for (i in 0 until player.mediaItemCount) {
            val item = player.getMediaItemAt(i)
            if (item.mediaId != id) continue
            player.replaceMediaItem(i, item.buildUpon().setMediaMetadata(original).build())
            break
        }
    }

    private fun isServiceForeground(): Boolean = runCatching {
        getSystemService(ActivityManager::class.java)
            ?.getRunningServices(Int.MAX_VALUE)
            ?.any { it.foreground && it.service.className == PlaybackService::class.java.name }
            ?: false
    }.getOrDefault(false)

    private inner class LibrarySessionCallback : MediaLibrarySession.Callback {

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo
        ): MediaSession.ConnectionResult {
            val sessionCommands = SessionCommands.Builder()
                .add(SessionCommand.COMMAND_CODE_LIBRARY_GET_CHILDREN)
                .add(SessionCommand.COMMAND_CODE_LIBRARY_GET_ITEM)
                .add(SessionCommand.COMMAND_CODE_LIBRARY_SEARCH)
                .add(SessionCommand.COMMAND_CODE_LIBRARY_GET_SEARCH_RESULT)
                .add(SessionCommand.COMMAND_CODE_LIBRARY_GET_LIBRARY_ROOT)
                .add(SessionCommand.COMMAND_CODE_LIBRARY_SUBSCRIBE)
                .add(SessionCommand.COMMAND_CODE_LIBRARY_UNSUBSCRIBE)
                .build()

            val playerCommands = Player.Commands.Builder()
                .addAllCommands()
                .build()

            return MediaSession.ConnectionResult.accept(
                sessionCommands,
                playerCommands
            )
        }


        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<Media3MediaItem>> {
            return Futures.immediateFuture(
                LibraryResult.ofItem(mediaBrowseHelper.buildRootItem(), params)
            )
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String
        ): ListenableFuture<LibraryResult<Media3MediaItem>> {
            val future = SettableFuture.create<LibraryResult<Media3MediaItem>>()
            serviceScope.launch {
                try {
                    val items = mediaBrowseHelper.getChildren(mediaId)
                    if (items.isEmpty()) {
                        future.set(LibraryResult.ofError(SessionError.ERROR_NOT_SUPPORTED))
                    } else {
                        future.set(LibraryResult.ofItem(items.first(), null))
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "onGetItem failed for $mediaId", e)
                    future.set(LibraryResult.ofError(SessionError.ERROR_UNKNOWN))
                }
            }
            return future
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<Media3MediaItem>>> {
            val future = SettableFuture.create<LibraryResult<ImmutableList<Media3MediaItem>>>()
            serviceScope.launch {
                try {
                    Log.d(TAG, "onGetChildren: parentId=$parentId, page=$page, pageSize=$pageSize")
                    val children = if (parentId == MediaBrowseHelper.MEDIA_ID_LYRICS) {
                        mediaBrowseHelper.buildLyricItems(lyricFollower.window.value)
                    } else {
                        mediaBrowseHelper.getChildren(parentId)
                    }
                    val paged = if (pageSize in 1 until children.size) {
                        val start = page * pageSize
                        val end = minOf(start + pageSize, children.size)
                        if (start < children.size) children.subList(start, end) else emptyList()
                    } else {
                        children
                    }
                    Log.d(TAG, "onGetChildren: returning ${paged.size} items for $parentId")
                    future.set(LibraryResult.ofItemList(paged, params))
                } catch (e: Exception) {
                    Log.e(TAG, "onGetChildren failed for $parentId", e)
                    future.set(LibraryResult.ofError(SessionError.ERROR_UNKNOWN))
                }
            }
            return future
        }

        override fun onSubscribe(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<Void>> {
            return Futures.immediateFuture(LibraryResult.ofVoid(params))
        }

        override fun onUnsubscribe(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String
        ): ListenableFuture<LibraryResult<Void>> {
            return Futures.immediateFuture(LibraryResult.ofVoid(null))
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<Void>> {
            val future = SettableFuture.create<LibraryResult<Void>>()
            serviceScope.launch {
                try {
                    val results = mediaBrowseHelper.search(query)
                    Log.d(TAG, "onSearch: query=$query, got ${results.size} results")
                    session.notifySearchResultChanged(browser, query, results.size, params)
                    future.set(LibraryResult.ofVoid(params))
                } catch (e: Exception) {
                    Log.e(TAG, "onSearch failed for $query", e)
                    future.set(LibraryResult.ofError(SessionError.ERROR_UNKNOWN))
                }
            }
            return future
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<Media3MediaItem>>> {
            val future = SettableFuture.create<LibraryResult<ImmutableList<Media3MediaItem>>>()
            serviceScope.launch {
                try {
                    val results = mediaBrowseHelper.search(query)
                    val paged = if (pageSize in 1 until results.size) {
                        val start = page * pageSize
                        val end = minOf(start + pageSize, results.size)
                        if (start < results.size) results.subList(start, end) else emptyList()
                    } else {
                        results
                    }
                    Log.d(
                        TAG,
                        "onGetSearchResult: query=$query, page=$page, returning ${paged.size} items"
                    )
                    future.set(LibraryResult.ofItemList(paged, params))
                } catch (e: Exception) {
                    Log.e(TAG, "onGetSearchResult failed for $query", e)
                    future.set(LibraryResult.ofError(SessionError.ERROR_UNKNOWN))
                }
            }
            return future
        }

        override fun onSetMediaItems(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<Media3MediaItem>,
            startIndex: Int,
            startPositionMs: Long
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            serviceScope.launch {
                try {
                    val lyricId = mediaItems.singleOrNull()?.mediaId
                        ?.takeIf { it.startsWith("${MediaBrowseHelper.MEDIA_ID_LYRICS}:") }
                    if (lyricId != null) {
                        // A tap on a lyric row: keep the queue and the track, jump to that line.
                        val seekMs = lyricId.substringAfter(':').toLongOrNull()
                        val (current, index, position) = withContext(Dispatchers.Main) {
                            Triple(
                                buildCurrentMediaItemList(),
                                audioPlayer.player.currentMediaItemIndex,
                                seekMs ?: audioPlayer.player.currentPosition)
                        }
                        future.set(MediaSession.MediaItemsWithStartPosition(current, index, position))
                        return@launch
                    }
                    handlePlaybackRequest(mediaItems, startIndex, startPositionMs)
                    val currentItems = buildCurrentMediaItemList()
                    future.set(
                        MediaSession.MediaItemsWithStartPosition(
                            currentItems,
                            startIndex,
                            startPositionMs
                        )
                    )
                } catch (e: Exception) {
                    Log.e(TAG, "onSetMediaItems failed", e)
                    future.setException(e)
                }
            }
            return future
        }

        override fun onAddMediaItems(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<Media3MediaItem>
        ): ListenableFuture<List<Media3MediaItem>> {
            val future = SettableFuture.create<List<Media3MediaItem>>()
            serviceScope.launch {
                try {
                    val entries = mutableListOf<QueueEntry>()
                    for (item in mediaItems) {
                        val track = mediaBrowseHelper.resolveTrackById(
                            item.mediaId.removePrefix("${MediaBrowseHelper.MEDIA_ID_TRACK}:")
                        )
                        if (track != null) {
                            entries.add(QueueEntry.StreamingTrack(track = track, url = ""))
                        }
                    }
                    if (entries.isNotEmpty()) {
                        audioPlayerQueue.addAllToQueue(entries)
                    }
                    future.set(buildCurrentMediaItemList())
                } catch (e: Exception) {
                    Log.e(TAG, "onAddMediaItems failed", e)
                    future.setException(e)
                }
            }
            return future
        }
    }

    private suspend fun handlePlaybackRequest(
        mediaItems: List<Media3MediaItem>,
        startIndex: Int,
        startPositionMs: Long
    ) {
        val firstItem = mediaItems.firstOrNull()
        if (firstItem != null) {
            val mediaId = firstItem.mediaId
            val voiceQuery = firstItem.requestMetadata.searchQuery
            if (mediaId.isEmpty() && voiceQuery != null) {
                if (mediaBrowseHelper.playFromSearch(voiceQuery)) return
            }
            when {
                mediaId.startsWith("${MediaBrowseHelper.MEDIA_ID_PLAYLIST}:") -> {
                    val playlistId = mediaId.removePrefix("${MediaBrowseHelper.MEDIA_ID_PLAYLIST}:")
                    val helper: org.spotube.spotube.core.playback.CollectionPlaybackHelper by inject()
                    helper.playPlaylist(playlistId)
                    return
                }

                mediaId.startsWith("${MediaBrowseHelper.MEDIA_ID_ALBUM}:") -> {
                    val albumId = mediaId.removePrefix("${MediaBrowseHelper.MEDIA_ID_ALBUM}:")
                    val helper: org.spotube.spotube.core.playback.CollectionPlaybackHelper by inject()
                    helper.playAlbum(albumId)
                    return
                }

                mediaId == MediaBrowseHelper.MEDIA_ID_SAVED_TRACKS -> {
                    val helper: org.spotube.spotube.core.playback.CollectionPlaybackHelper by inject()
                    helper.playSavedTracks()
                    return
                }

                mediaId.startsWith("${MediaBrowseHelper.MEDIA_ID_ARTIST_TRACKS}:") -> {
                    mediaBrowseHelper.resolveAndPlayFromMediaId(mediaId)
                    return
                }
            }
        }

        val entries = mutableListOf<QueueEntry>()
        for (item in mediaItems) {
            val track = mediaBrowseHelper.resolveTrackById(
                item.mediaId.removePrefix("${MediaBrowseHelper.MEDIA_ID_TRACK}:")
            )
            if (track != null) {
                entries.add(QueueEntry.StreamingTrack(track = track, url = ""))
            }
        }
        if (entries.isNotEmpty()) {
            audioPlayerQueue.load(entries, autoPlay = true, startPosition = startIndex)
        }
    }

    private suspend fun buildCurrentMediaItemList(): List<Media3MediaItem> =
        withContext(Dispatchers.Main) {
            val count = audioPlayer.player.mediaItemCount
            val items = mutableListOf<Media3MediaItem>()
            for (i in 0 until count) {
                val item = audioPlayer.player.getMediaItemAt(i)
                items.add(item)
            }
            items
        }

    @SuppressLint("DiscouragedApi")
    private fun resolveMaxBitmapDimension(): Int {
        val resId = resources.getIdentifier("config_maxBitmapSizePx", "dimen", "android")
        val dimenPx = if (resId != 0) {
            runCatching { resources.getDimensionPixelSize(resId) }.getOrDefault(0)
        } else {
            0
        }
        return (if (dimenPx > 0) dimenPx else DEFAULT_MAX_BITMAP_DIM_PX)
            .coerceAtLeast(MIN_MAX_BITMAP_DIM_PX)
    }

    /**
     * Wraps a [BitmapLoader] with single-entry caching (like Media3's `CacheBitmapLoader`), but
     * hands out a fresh copy on each request and reloads if a cached [Bitmap] was recycled
     * (Android 15's MediaSession/notification pipeline can recycle bitmaps it receives, causing
     * crashes if a shared or recycled instance is handed back).
     */
    @OptIn(UnstableApi::class)
    private class SafeBitmapLoader(private val delegate: BitmapLoader) : BitmapLoader {
        private val lock = Any()
        private var lastUri: Uri? = null
        private var lastData: ByteArray? = null
        private var lastFuture: ListenableFuture<Bitmap>? = null

        override fun supportsMimeType(mimeType: String): Boolean =
            delegate.supportsMimeType(mimeType)

        override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> {
            val cached = synchronized(lock) {
                val existing = if (lastData != null && lastData.contentEquals(data)) reusable(lastFuture) else null
                existing ?: delegate.decodeBitmap(data).also { fresh ->
                    lastUri = null
                    lastData = data.copyOf()
                    lastFuture = fresh
                }
            }
            return copyOrReload(cached) {
                delegate.decodeBitmap(data).also { fresh ->
                    synchronized(lock) {
                        lastUri = null
                        lastData = data.copyOf()
                        lastFuture = fresh
                    }
                }
            }
        }

        override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
            val cached = synchronized(lock) {
                val existing = if (lastUri == uri) reusable(lastFuture) else null
                existing ?: delegate.loadBitmap(uri).also { fresh ->
                    lastUri = uri
                    lastData = null
                    lastFuture = fresh
                }
            }
            return copyOrReload(cached) {
                delegate.loadBitmap(uri).also { fresh ->
                    synchronized(lock) {
                        lastUri = uri
                        lastData = null
                        lastFuture = fresh
                    }
                }
            }
        }

        private fun reusable(existing: ListenableFuture<Bitmap>?): ListenableFuture<Bitmap>? {
            if (existing == null) return null
            if (!existing.isDone) return existing
            val bitmap = runCatching { Futures.getDone(existing) }.getOrNull()
            return if (bitmap != null && !bitmap.isRecycled) existing else null
        }

        private fun copyOrReload(
            future: ListenableFuture<Bitmap>,
            reload: () -> ListenableFuture<Bitmap>
        ): ListenableFuture<Bitmap> = Futures.transformAsync(
            future,
            AsyncFunction { bitmap ->
                val copy = bitmap?.takeUnless { it.isRecycled }?.let { safeCopy(it) }
                if (copy != null) {
                    Futures.immediateFuture(copy)
                } else {
                    Futures.transform(
                        reload(),
                        { reloaded -> reloaded?.let { safeCopy(it) ?: it } },
                        MoreExecutors.directExecutor()
                    )
                }
            },
            MoreExecutors.directExecutor()
        )

        private fun safeCopy(bitmap: Bitmap): Bitmap? {
            val config = bitmap.config ?: Bitmap.Config.ARGB_8888
            return runCatching { bitmap.copy(config, false) }.getOrNull()
        }
    }

    companion object {
        private const val TAG = "PlaybackService"
        private const val CHANNEL_ID = "spotube_playback"
        private const val NOTIFICATION_ID = 1

        /**
         * Sent by the home-screen widget's Play button. A custom action, not a media button: see
         * [onStartCommand].
         */
        const val ACTION_PLAY_FROM_WIDGET = "org.spotube.spotube.media.PLAY_FROM_WIDGET"

        /** The live service, so playback can promote it without an Intent round trip. */
        @Volatile
        private var running: PlaybackService? = null

        /**
         * Puts the running service into the foreground right now and reports whether it is there.
         *
         * Called immediately before the player is told to play. From Android 15 (API 35) up, an app
         * may only request audio focus while it is the top app *or running a foreground service*;
         * Media3 drops the foreground state every time playback pauses, so a Play from the widget in
         * a background process used to ask for focus while not a foreground service at all. The
         * request came back failed, the player still reported `isPlaying=true`, and the phone stayed
         * silent.
         *
         * Doing it here, on the calling thread, closes that window: a startService round trip would
         * land on the main looper after the player had already asked for focus.
         */
        fun promoteIfRunning(reason: String): Boolean {
            val service = running ?: return false
            return runCatching {
                service.ensureForeground(reason)
                service.isServiceForeground()
            }.getOrDefault(false)
        }
        private const val DEFAULT_MAX_BITMAP_DIM_PX = 512
        private const val MIN_MAX_BITMAP_DIM_PX = 128
    }
}
