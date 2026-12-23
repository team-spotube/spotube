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

package org.spotube.spotube.core.audiobridge

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.spotube.spotube.MainActivity
import org.spotube.spotube.R
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.modules.settings.AudioBridgeBufferPreset
import java.net.DatagramSocket
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Optional localized labels passed into [AudioBridgeReceiverService] via start handoff or Intent extras.
 * Keeps `androidMain` decoupled from unreleased `Res.string.*` keys while allowing UI callers to
 * supply fully localized strings.
 */
data class AudioBridgeNotificationLabels(
    val channelName: String = DEFAULT_TITLE,
    val channelDescription: String = DEFAULT_CHANNEL_DESC,
    val title: String = DEFAULT_TITLE,
    val disconnectAction: String = DEFAULT_DISCONNECT,
    val resumeAction: String = DEFAULT_RESUME,
    val connectingText: String = DEFAULT_CONNECTING,
    val bufferingText: String = DEFAULT_BUFFERING,
    val pausedNoisyText: String = DEFAULT_PAUSED_NOISY,
    val pausedFocusText: String = DEFAULT_PAUSED_FOCUS,
) {
    companion object {
        const val DEFAULT_TITLE = "Spotube Audio Bridge"
        const val DEFAULT_CHANNEL_DESC = "Low-latency LAN audio receiver playback"
        const val DEFAULT_DISCONNECT = "Disconnect"
        const val DEFAULT_RESUME = "Resume"
        const val DEFAULT_CONNECTING = "Connecting..."
        const val DEFAULT_BUFFERING = "Buffering..."
        const val DEFAULT_PAUSED_NOISY = "Paused (output disconnected)"
        const val DEFAULT_PAUSED_FOCUS = "Paused (audio focus)"
    }
}

/**
 * Dedicated `mediaPlayback` Foreground Service for LAN Audio Bridge v1 audio reception.
 *
 * Kept separate from [org.spotube.spotube.media.PlaybackService] (`MediaLibraryService`) with its
 * own channel (`spotube_audio_bridge`) and notification ID (`2002`) so Media3 lifecycle and
 * `onTaskRemoved` never interfere with pocket audio streaming.
 */
class AudioBridgeReceiverService : Service(), KoinComponent {
    private val audioPlayer: AudioPlayerInterface by inject()

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var audioManager: AudioManager
    private lateinit var notificationManager: NotificationManager

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var audioFocusRequest: AudioFocusRequest? = null

    private var engine: AudioBridgePlaybackEngine? = null
    private var activeConfig: AudioBridgeReceiverConfig? = null
    private var labels: AudioBridgeNotificationLabels = AudioBridgeNotificationLabels()
    private val sessionGeneration = AtomicLong(0L)

    private var noisyReceiverRegistered = false
    private var deviceCallbackRegistered = false
    private var noisyAutoDisconnectJob: Job? = null
    private var lastNotificationStatus: ReceiverPlaybackStatus? = null
    private var lastNotificationUpdateMs: Long = 0L
    @Volatile
    private var lastAudioFocusResult: Int = AudioManager.AUDIOFOCUS_REQUEST_FAILED

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                Log.i(TAG, "Audio focus lost transiently; pausing local output")
                engine?.setAudioFocusPaused(true)
                updateNotification(force = true)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                Log.i(TAG, "Audio focus duck requested; applying software ducking")
                engine?.setDucked(true)
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                Log.i(TAG, "Audio focus regained")
                engine?.setDucked(false)
                engine?.setAudioFocusPaused(false)
                updateNotification(force = true)
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                Log.i(TAG, "Permanent audio focus loss; disconnecting Audio Bridge session")
                triggerFullDisconnect("audio_focus_lost")
            }
        }
    }

    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != AudioManager.ACTION_AUDIO_BECOMING_NOISY) return
            Log.i(TAG, "ACTION_AUDIO_BECOMING_NOISY received; continuing playback on fallback speaker output")
            cancelNoisyAutoDisconnect()
            engine?.onAudioDevicesChanged()
            updateNotification(force = true)
        }
    }

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            engine?.onAudioDevicesChanged()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            engine?.onAudioDevicesChanged()
        }
    }

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "onCreate")
        audioManager = getSystemService(AudioManager::class.java)
        notificationManager = getSystemService(NotificationManager::class.java)
        activeServiceRef.set(this)

        // Create channel synchronously with non-blocking fallback text; NEVER runBlocking here.
        ensureNotificationChannel(labels.channelName, labels.channelDescription)
        startForegroundSafe(buildNotification(_stats.value))
        registerReceivers()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_START
        applyLabelsFromIntent(intent)

        when (action) {
            ACTION_START -> {
                val handoff = pendingStartHandoff.getAndSet(null)
                if (handoff == null) {
                    Log.w(TAG, "ACTION_START without pending config; stopping service")
                    stopSelfSafely()
                    return START_NOT_STICKY
                }
                labels = handoff.labels
                serviceScope.launch {
                    ensureNotificationChannel(labels.channelName, labels.channelDescription)
                }
                startSession(handoff.config, handoff.preBoundSocket)
            }
            ACTION_RESUME -> {
                Log.i(TAG, "Resuming Audio Bridge output from notification action")
                cancelNoisyAutoDisconnect()
                requestAudioFocus()
                engine?.setAudioFocusGrantResult(lastAudioFocusResult)
                engine?.setNoisyPaused(false)
                updateNotification(force = true)
            }
            ACTION_DISCONNECT -> {
                Log.i(TAG, "Disconnect tapped in notification")
                triggerFullDisconnect("notification_disconnect")
            }
            ACTION_STOP -> {
                Log.i(TAG, "Stopping AudioBridgeReceiverService")
                stopSelfSafely()
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * Intentionally a no-op: swiping Spotube out of Android recents must keep pocket audio alive.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        Log.i(TAG, "onTaskRemoved ignored while Audio Bridge receiver is active")
    }

    override fun onDestroy() {
        Log.i(TAG, "onDestroy")
        cancelNoisyAutoDisconnect()
        stopEngineAndClearConfig()
        abandonAudioFocus()
        unregisterReceivers()
        releaseLocks()
        sessionGeneration.incrementAndGet()
        _isActive.value = false
        if (_stats.value.status != ReceiverPlaybackStatus.ERROR) {
            _stats.value = AudioBridgeReceiverStats(status = ReceiverPlaybackStatus.IDLE)
        }
        activeServiceRef.compareAndSet(this, null)
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startSession(config: AudioBridgeReceiverConfig, preBoundSocket: DatagramSocket?) {
        val gen = sessionGeneration.incrementAndGet()
        cancelNoisyAutoDisconnect()
        stopEngineAndClearConfig()

        activeConfig = config
        _isActive.value = true
        _stats.value = AudioBridgeReceiverStats(status = ReceiverPlaybackStatus.CONNECTING)
        acquireLocks()

        // Defensively pause local Spotube playback before acquiring Audio Focus.
        serviceScope.launch {
            runCatching { audioPlayer.pause() }
                .onFailure { Log.w(TAG, "Defensive audioPlayer.pause() failed: ${it.message}") }
        }
        requestAudioFocus()

        lateinit var newEngine: AudioBridgePlaybackEngine
        newEngine = AudioBridgePlaybackEngine(
            context = this,
            config = config,
            preBoundSocket = preBoundSocket,
            onStatsChanged = { updated ->
                if (sessionGeneration.get() == gen && engine === newEngine) {
                    _stats.value = updated
                    updateNotification(force = false)
                }
            },
        )
        engine = newEngine
        newEngine.setAudioFocusGrantResult(lastAudioFocusResult)

        startForegroundSafe(buildNotification(_stats.value))

        // Start network/UDP socket setup off the Android Main Thread (avoids NetworkOnMainThreadException).
        serviceScope.launch(Dispatchers.IO) {
            val result = newEngine.start()
            if (sessionGeneration.get() != gen) {
                newEngine.stop()
                return@launch
            }
            if (result.isFailure) {
                val err = result.exceptionOrNull()
                val errMsg = err?.message?.takeIf { it.isNotBlank() }
                    ?: err?.let { it::class.simpleName }
                    ?: "Failed to start audio engine"
                Log.e(TAG, "AudioBridgePlaybackEngine start failed: $errMsg", err)
                if (engine === newEngine) {
                    engine = null
                }
                newEngine.stop()
                _stats.value = AudioBridgeReceiverStats(
                    status = ReceiverPlaybackStatus.ERROR,
                    lastError = errMsg,
                )
                mainHandler.post {
                    if (sessionGeneration.get() == gen) {
                        stopSelfSafely(preserveError = true)
                    }
                }
            }
        }
    }

    internal fun applyBufferPreset(preset: AudioBridgeBufferPreset) {
        engine?.updateBufferPreset(preset)
    }

    internal fun applyUplinkKeepAwake(enabled: Boolean) {
        engine?.updateUplinkKeepAwake(enabled)
    }

    private fun triggerFullDisconnect(reason: String) {
        cancelNoisyAutoDisconnect()
        // Notify AudioBridgeSessionManager (if bound in Koin) so WebSocket Stop is sent cleanly.
        serviceScope.launch {
            val sessionManager = runCatching { getKoin().getOrNull<AudioBridgeSessionManager>() }.getOrNull()
            if (sessionManager != null) {
                runCatching { sessionManager.disconnectReceiver(reason) }
            }
        }
        stopSelfSafely()
    }

    private fun stopSelfSafely(preserveError: Boolean = false) {
        sessionGeneration.incrementAndGet()
        cancelNoisyAutoDisconnect()
        stopEngineAndClearConfig()
        abandonAudioFocus()
        releaseLocks()
        _isActive.value = false
        if (!preserveError) {
            _stats.value = AudioBridgeReceiverStats(status = ReceiverPlaybackStatus.IDLE)
        }
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun stopEngineAndClearConfig() {
        engine?.stop()
        engine = null
        activeConfig?.s2rKey?.fill(0)
        activeConfig = null
    }

    private fun scheduleNoisyAutoDisconnect() {
        cancelNoisyAutoDisconnect()
        noisyAutoDisconnectJob = serviceScope.launch {
            delay(NOISY_AUTO_DISCONNECT_MS)
            if (_stats.value.status == ReceiverPlaybackStatus.PAUSED_NOISY) {
                Log.i(TAG, "Auto-disconnecting Audio Bridge after 60s paused (becoming noisy)")
                triggerFullDisconnect("noisy_pause_timeout")
            }
        }
    }

    private fun cancelNoisyAutoDisconnect() {
        noisyAutoDisconnectJob?.cancel()
        noisyAutoDisconnectJob = null
    }

    private fun requestAudioFocus() {
        abandonAudioFocus()
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setAcceptsDelayedFocusGain(false)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener(focusChangeListener, mainHandler)
            .build()
        audioFocusRequest = request
        val result = audioManager.requestAudioFocus(request)
        lastAudioFocusResult = result
        Log.i(TAG, "requestAudioFocus result=$result")
        if (result != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            Log.w(TAG, "Audio focus not immediately granted (result=$result)")
        }
    }

    private fun abandonAudioFocus() {
        val request = audioFocusRequest ?: return
        audioFocusRequest = null
        runCatching { audioManager.abandonAudioFocusRequest(request) }
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireLocks() {
        runCatching {
            if (wakeLock == null) {
                val pm = getSystemService(PowerManager::class.java)
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
                    setReferenceCounted(false)
                }
            }
            if (wakeLock?.isHeld == false) {
                wakeLock?.acquire()
            }
        }.onFailure { Log.w(TAG, "Failed to acquire PARTIAL_WAKE_LOCK: ${it.message}") }

        runCatching {
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(WifiManager::class.java)
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm.createWifiLock(mode, WIFI_LOCK_TAG).apply {
                    setReferenceCounted(false)
                }
            }
            if (wifiLock?.isHeld == false) {
                wifiLock?.acquire()
            }
        }.onFailure { Log.w(TAG, "Failed to acquire WifiLock: ${it.message}") }
    }

    private fun releaseLocks() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
        runCatching {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        }
        wifiLock = null
    }

    private fun registerReceivers() {
        if (!noisyReceiverRegistered) {
            ContextCompat.registerReceiver(
                this,
                becomingNoisyReceiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            noisyReceiverRegistered = true
        }
        if (!deviceCallbackRegistered) {
            audioManager.registerAudioDeviceCallback(audioDeviceCallback, mainHandler)
            deviceCallbackRegistered = true
        }
    }

    private fun unregisterReceivers() {
        if (noisyReceiverRegistered) {
            runCatching { unregisterReceiver(becomingNoisyReceiver) }
            noisyReceiverRegistered = false
        }
        if (deviceCallbackRegistered) {
            runCatching { audioManager.unregisterAudioDeviceCallback(audioDeviceCallback) }
            deviceCallbackRegistered = false
        }
    }

    private fun ensureNotificationChannel(name: String, description: String) {
        val channel = NotificationChannel(
            CHANNEL_ID,
            name,
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            this.description = description
            setShowBadge(false)
        }
        notificationManager.createNotificationChannel(channel)
    }

    private fun startForegroundSafe(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            // Android 15+ safety: never crash on ForegroundServiceStartNotAllowedException.
            Log.w(TAG, "startForeground not allowed; continuing in-process without foreground notification", e)
        }
    }

    private fun updateNotification(force: Boolean) {
        val currentStats = _stats.value
        val now = SystemClock.elapsedRealtime()
        val statusChanged = currentStats.status != lastNotificationStatus
        if (!force && !statusChanged && now - lastNotificationUpdateMs < NOTIFICATION_THROTTLE_MS) {
            return
        }
        lastNotificationStatus = currentStats.status
        lastNotificationUpdateMs = now
        runCatching {
            notificationManager.notify(NOTIFICATION_ID, buildNotification(currentStats))
        }
    }

    private fun buildNotification(stats: AudioBridgeReceiverStats): Notification {
        val hostName = activeConfig?.hostName?.takeIf { it.isNotBlank() } ?: labels.title
        val contentIntent = PendingIntent.getActivity(
            this,
            REQ_OPEN_APP,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val disconnectIntent = PendingIntent.getService(
            this,
            REQ_DISCONNECT,
            Intent(this, AudioBridgeReceiverService::class.java).apply {
                action = ACTION_DISCONNECT
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val contentText = when (stats.status) {
            ReceiverPlaybackStatus.CONNECTING -> labels.connectingText
            ReceiverPlaybackStatus.BUFFERING -> "$hostName • ${labels.bufferingText}"
            ReceiverPlaybackStatus.STREAMING -> "$hostName • ~${stats.estimatedLatencyMs} ms"
            ReceiverPlaybackStatus.PAUSED_NOISY -> labels.pausedNoisyText
            ReceiverPlaybackStatus.PAUSED_AUDIO_FOCUS -> labels.pausedFocusText
            ReceiverPlaybackStatus.RECONNECTING -> "$hostName • ${labels.connectingText}"
            ReceiverPlaybackStatus.ERROR -> stats.lastError ?: labels.title
            ReceiverPlaybackStatus.IDLE -> labels.title
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_spotube)
            .setContentTitle(labels.title)
            .setContentText(contentText)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

        if (stats.status == ReceiverPlaybackStatus.PAUSED_NOISY) {
            val resumeIntent = PendingIntent.getService(
                this,
                REQ_RESUME,
                Intent(this, AudioBridgeReceiverService::class.java).apply {
                    action = ACTION_RESUME
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(0, labels.resumeAction, resumeIntent)
        }

        builder.addAction(0, labels.disconnectAction, disconnectIntent)
        return builder.build()
    }

    private fun applyLabelsFromIntent(intent: Intent?) {
        if (intent == null) return
        val title = intent.getStringExtra(EXTRA_LABEL_TITLE)
        val disconnect = intent.getStringExtra(EXTRA_LABEL_DISCONNECT)
        val resume = intent.getStringExtra(EXTRA_LABEL_RESUME)
        val channelName = intent.getStringExtra(EXTRA_LABEL_CHANNEL_NAME)
        val channelDesc = intent.getStringExtra(EXTRA_LABEL_CHANNEL_DESC)
        if (title != null || disconnect != null || resume != null || channelName != null || channelDesc != null) {
            labels = labels.copy(
                title = title ?: labels.title,
                disconnectAction = disconnect ?: labels.disconnectAction,
                resumeAction = resume ?: labels.resumeAction,
                channelName = channelName ?: labels.channelName,
                channelDescription = channelDesc ?: labels.channelDescription,
            )
        }
    }

    private data class StartHandoff(
        val config: AudioBridgeReceiverConfig,
        val preBoundSocket: DatagramSocket?,
        val labels: AudioBridgeNotificationLabels,
    )

    companion object {
        private const val TAG = "AudioBridgeReceiverSvc"
        const val CHANNEL_ID = "spotube_audio_bridge"
        const val NOTIFICATION_ID = 2002

        const val ACTION_START = "org.spotube.spotube.audiobridge.START"
        const val ACTION_STOP = "org.spotube.spotube.audiobridge.STOP"
        const val ACTION_RESUME = "org.spotube.spotube.audiobridge.RESUME"
        const val ACTION_DISCONNECT = "org.spotube.spotube.audiobridge.DISCONNECT"

        const val EXTRA_LABEL_TITLE = "extra_label_title"
        const val EXTRA_LABEL_DISCONNECT = "extra_label_disconnect"
        const val EXTRA_LABEL_RESUME = "extra_label_resume"
        const val EXTRA_LABEL_CHANNEL_NAME = "extra_label_channel_name"
        const val EXTRA_LABEL_CHANNEL_DESC = "extra_label_channel_desc"

        private const val WAKE_LOCK_TAG = "spotube:AudioBridgeWakeLock"
        private const val WIFI_LOCK_TAG = "spotube:AudioBridgeWifiLock"
        private const val NOISY_AUTO_DISCONNECT_MS = 60_000L
        private const val NOTIFICATION_THROTTLE_MS = 2_000L

        private const val REQ_OPEN_APP = 20020
        private const val REQ_DISCONNECT = 20021
        private const val REQ_RESUME = 20022

        private val _isActive = MutableStateFlow(false)
        val isActive: StateFlow<Boolean> = _isActive.asStateFlow()

        private val _stats = MutableStateFlow(AudioBridgeReceiverStats())
        val stats: StateFlow<AudioBridgeReceiverStats> = _stats.asStateFlow()

        private val activeServiceRef = AtomicReference<AudioBridgeReceiverService?>(null)
        private val pendingStartHandoff = AtomicReference<StartHandoff?>(null)

        fun start(
            context: Context,
            config: AudioBridgeReceiverConfig,
            preBoundSocket: DatagramSocket? = null,
            labels: AudioBridgeNotificationLabels = AudioBridgeNotificationLabels(),
        ): Result<Unit> {
            // Set synchronously to true BEFORE dispatching service start so PlaybackService.onDestroy
            // never races and kills the process while Audio Bridge is starting.
            _isActive.value = true
            _stats.value = AudioBridgeReceiverStats(status = ReceiverPlaybackStatus.CONNECTING)

            val previous = pendingStartHandoff.getAndSet(StartHandoff(config, preBoundSocket, labels))
            runCatching { previous?.preBoundSocket?.close() }
            previous?.config?.s2rKey?.fill(0)

            val intent = Intent(context, AudioBridgeReceiverService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_LABEL_TITLE, labels.title)
                putExtra(EXTRA_LABEL_DISCONNECT, labels.disconnectAction)
                putExtra(EXTRA_LABEL_RESUME, labels.resumeAction)
                putExtra(EXTRA_LABEL_CHANNEL_NAME, labels.channelName)
                putExtra(EXTRA_LABEL_CHANNEL_DESC, labels.channelDescription)
            }

            return runCatching {
                ContextCompat.startForegroundService(context, intent)
            }.recoverCatching { err ->
                Log.w(TAG, "startForegroundService failed (${err.message}); falling back to startService")
                context.startService(intent)
                Unit
            }.onFailure { err ->
                Log.e(TAG, "Unable to start AudioBridgeReceiverService", err)
                val dropped = pendingStartHandoff.getAndSet(null)
                runCatching { dropped?.preBoundSocket?.close() }
                dropped?.config?.s2rKey?.fill(0)
                _isActive.value = false
                _stats.value = AudioBridgeReceiverStats(
                    status = ReceiverPlaybackStatus.ERROR,
                    lastError = err.message ?: "Failed to start receiver service",
                )
            }
        }

        fun updateBufferPreset(preset: AudioBridgeBufferPreset) {
            activeServiceRef.get()?.applyBufferPreset(preset)
        }

        fun updateUplinkKeepAwake(enabled: Boolean) {
            activeServiceRef.get()?.applyUplinkKeepAwake(enabled)
        }

        fun stop(context: Context) {
            val dropped = pendingStartHandoff.getAndSet(null)
            runCatching { dropped?.preBoundSocket?.close() }
            dropped?.config?.s2rKey?.fill(0)

            val runningService = activeServiceRef.get()
            if (runningService != null) {
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    runningService.stopSelfSafely()
                } else {
                    runningService.mainHandler.post { runningService.stopSelfSafely() }
                }
            } else {
                runCatching { context.stopService(Intent(context, AudioBridgeReceiverService::class.java)) }
                _isActive.value = false
                _stats.value = AudioBridgeReceiverStats(status = ReceiverPlaybackStatus.IDLE)
            }
        }
    }
}
