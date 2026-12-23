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

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.spotube.spotube.modules.settings.AudioBridgeBufferPreset
import java.io.File
import java.net.DatagramSocket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Stores the per-install LAN Audio Bridge Ed25519 identity strictly inside
 * [Context.getNoBackupFilesDir] so private keys never leak through `UserSettings`
 * or Android Auto Backup (`allowBackup="true"`).
 */
class AndroidAudioBridgeIdentityStorage(
    private val context: Context,
) : AudioBridgeIdentityStorage {
    private val identityFile: File
        get() = File(context.noBackupFilesDir, IDENTITY_FILE_NAME)

    override suspend fun readIdentity(): String? = withContext(Dispatchers.IO) {
        val file = identityFile
        if (!file.exists()) return@withContext null
        file.readText(Charsets.UTF_8)
    }

    override suspend fun writeIdentity(serialized: String) = withContext(Dispatchers.IO) {
        val dir = context.noBackupFilesDir
        if (!dir.exists()) {
            dir.mkdirs()
        }
        val target = File(dir, IDENTITY_FILE_NAME)
        val tmp = File(dir, "$IDENTITY_FILE_NAME.tmp")
        tmp.writeText(serialized, Charsets.UTF_8)
        tmp.setReadable(false, false)
        tmp.setReadable(true, true)
        tmp.setWritable(false, false)
        tmp.setWritable(true, true)
        if (!tmp.renameTo(target)) {
            target.writeText(serialized, Charsets.UTF_8)
            target.setReadable(false, false)
            target.setReadable(true, true)
            target.setWritable(false, false)
            target.setWritable(true, true)
            tmp.delete()
        }
    }

    private companion object {
        const val IDENTITY_FILE_NAME = "audio_bridge_identity.json"
    }
}

class AndroidAudioBridgeCapabilities(
    private val context: Context,
) : AudioBridgeCapabilities {
    override val canHostDesktopAudio: Boolean = false
    override val canReceiveAudio: Boolean = true
    override val supportsLinuxVirtualSink: Boolean = false
    override val supportsQrScanner: Boolean
        get() = context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
}

/**
 * Desktop hosting is unsupported on Android in Phase 1 (v1).
 */
class NoopAudioBridgeHostBridge : AudioBridgeHostBridge {
    override suspend fun listOutputDevices(): Result<List<AudioBridgeOutputDevice>> =
        Result.failure(UnsupportedOperationException("Desktop Audio Bridge hosting is not supported on Android"))

    override suspend fun startSender(config: AudioBridgeHostStartConfig): Result<Int> =
        Result.failure(UnsupportedOperationException("Desktop Audio Bridge hosting is not supported on Android"))

    override suspend fun stopSender() = Unit

    override fun senderStats(): AudioBridgeHostStats = AudioBridgeHostStats()

    override suspend fun cleanupOrphanVirtualSinks(): Boolean = false
}

/**
 * Android implementation of [AudioBridgeReceiverBridge] backed by [AudioBridgeReceiverService],
 * pre-bound UDP sockets, runtime `POST_NOTIFICATIONS` (API 33+) prompts, and CameraX+ZXing QR scan.
 */
class AndroidAudioBridgeReceiverBridge(
    private val context: Context,
) : AudioBridgeReceiverBridge {
    private val appContext = context.applicationContext
    private val socketMutex = Mutex()
    private var preBoundSocket: DatagramSocket? = null

    @Volatile
    private var notificationLabels: AudioBridgeNotificationLabels = AudioBridgeNotificationLabels()

    override val stats: StateFlow<AudioBridgeReceiverStats>
        get() = AudioBridgeReceiverService.stats

    /** Allows UI/glue code to inject localized notification strings before or during playback. */
    fun setNotificationLabels(labels: AudioBridgeNotificationLabels) {
        notificationLabels = labels
    }

    override suspend fun allocateUdpPort(): Result<Int> = withContext(Dispatchers.IO) {
        socketMutex.withLock {
            runCatching {
                runCatching { preBoundSocket?.close() }
                val socket = DatagramSocket(0)
                preBoundSocket = socket
                socket.localPort
            }
        }
    }

    override suspend fun startReceiver(config: AudioBridgeReceiverConfig): Result<Unit> {
        val heldSocket = socketMutex.withLock {
            val current = preBoundSocket
            preBoundSocket = null
            if (current != null && !current.isClosed && current.localPort == config.localUdpPort) {
                current
            } else {
                runCatching { current?.close() }
                null
            }
        }
        return AudioBridgeReceiverService.start(
            context = appContext,
            config = config,
            preBoundSocket = heldSocket,
            labels = notificationLabels,
        )
    }

    override suspend fun updateBufferPreset(preset: AudioBridgeBufferPreset) {
        AudioBridgeReceiverService.updateBufferPreset(preset)
    }

    override suspend fun updateUplinkKeepAwake(enabled: Boolean) {
        AudioBridgeReceiverService.updateUplinkKeepAwake(enabled)
    }

    override suspend fun stopReceiver() {
        socketMutex.withLock {
            runCatching { preBoundSocket?.close() }
            preBoundSocket = null
        }
        AudioBridgeReceiverService.stop(appContext)
    }

    override fun hasNotificationPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    override suspend fun requestNotificationPermission(): Boolean {
        if (hasNotificationPermission()) return true
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return AudioBridgePermissionActivity.requestPermission(
            context = appContext,
            permission = Manifest.permission.POST_NOTIFICATIONS,
        )
    }

    override fun hasCameraPermission(): Boolean = AndroidQrScanner.hasCameraPermission(appContext)

    override suspend fun scanQrCode(): String? = AndroidQrScanner.scanQrUri(appContext)
}

/**
 * Lightweight translucent Activity allowing runtime permission requests (e.g. `POST_NOTIFICATIONS`
 * on Android 13+) directly from [AndroidAudioBridgeReceiverBridge] without requiring a caller Activity.
 */
class AudioBridgePermissionActivity : ComponentActivity() {
    private val completed = AtomicBoolean(false)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        completeAndFinish(granted)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val permission = intent.getStringExtra(EXTRA_PERMISSION)
        if (permission.isNullOrBlank()) {
            completeAndFinish(false)
            return
        }
        if (ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED) {
            completeAndFinish(true)
            return
        }
        if (savedInstanceState == null) {
            permissionLauncher.launch(permission)
        }
    }

    override fun onDestroy() {
        if (!isChangingConfigurations) {
            completeAndFinish(false)
        }
        super.onDestroy()
    }

    private fun completeAndFinish(granted: Boolean) {
        if (completed.compareAndSet(false, true)) {
            pendingDeferred.getAndSet(null)?.complete(granted)
        }
        if (!isFinishing) {
            finish()
        }
    }

    companion object {
        private const val EXTRA_PERMISSION = "extra_permission"
        private val pendingDeferred = AtomicReference<CompletableDeferred<Boolean>?>(null)

        suspend fun requestPermission(context: Context, permission: String): Boolean {
            if (ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED) {
                return true
            }
            val deferred = CompletableDeferred<Boolean>()
            pendingDeferred.getAndSet(deferred)?.complete(false)
            val intent = Intent(context, AudioBridgePermissionActivity::class.java).apply {
                putExtra(EXTRA_PERMISSION, permission)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val launched = runCatching { context.startActivity(intent) }.isSuccess
            if (!launched) {
                pendingDeferred.compareAndSet(deferred, null)
                return false
            }
            return deferred.await()
        }
    }
}
