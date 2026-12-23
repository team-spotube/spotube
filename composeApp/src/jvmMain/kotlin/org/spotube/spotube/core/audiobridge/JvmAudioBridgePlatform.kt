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

import co.touchlab.kermit.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.spotube.spotube.PlatformType
import org.spotube.spotube.core.paths.Paths
import org.spotube.spotube.getPlatform
import org.spotube.spotube.modules.settings.AudioBridgeBufferPreset
import uniffi.compose_app.AudioBridgeSenderConfig
import uniffi.compose_app.audioBridgeCleanupOrphanVirtualSinks
import uniffi.compose_app.audioBridgeListOutputDevices
import uniffi.compose_app.audioBridgeSenderStats
import uniffi.compose_app.audioBridgeStartSender
import uniffi.compose_app.audioBridgeStopSender
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.atomic.AtomicBoolean

private const val IDENTITY_FILENAME = "audio_bridge_identity.json"
private const val VIRTUAL_SINK_STATE_FILENAME = "audio_bridge_virtual_sink.json"

class JvmAudioBridgeCapabilities(
    platformType: PlatformType = getPlatform().type,
) : AudioBridgeCapabilities {
    override val canHostDesktopAudio: Boolean =
        platformType == PlatformType.Windows || platformType == PlatformType.Linux
    override val canReceiveAudio: Boolean = false
    override val supportsLinuxVirtualSink: Boolean = platformType == PlatformType.Linux
    override val supportsQrScanner: Boolean = false
}

class JvmAudioBridgeIdentityStorage(
    private val paths: Paths,
) : AudioBridgeIdentityStorage {
    private val identityFile: File
        get() = File(paths.getApplicationDataDirPath(), IDENTITY_FILENAME)

    override suspend fun readIdentity(): String? = withContext(Dispatchers.IO) {
        val file = identityFile
        if (!file.isFile) return@withContext null
        runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
    }

    override suspend fun writeIdentity(serialized: String): Unit = withContext(Dispatchers.IO) {
        val file = identityFile
        file.parentFile?.mkdirs()
        val tempFile = File(file.parentFile, "$IDENTITY_FILENAME.tmp")
        tempFile.writeText(serialized, Charsets.UTF_8)
        setOwnerOnlyPermissions(tempFile)
        if (!tempFile.renameTo(file)) {
            file.writeText(serialized, Charsets.UTF_8)
            setOwnerOnlyPermissions(file)
            tempFile.delete()
        } else {
            setOwnerOnlyPermissions(file)
        }
    }

    private fun setOwnerOnlyPermissions(target: File) {
        runCatching {
            Files.setPosixFilePermissions(
                target.toPath(),
                PosixFilePermissions.fromString("rw-------"),
            )
        }
    }
}

class JvmAudioBridgeHostBridge(
    private val paths: Paths,
) : AudioBridgeHostBridge {
    private val logger = Logger.withTag("JvmAudioBridgeHostBridge")
    private val shutdownHookRegistered = AtomicBoolean(false)
    private val cleanedUpOnExit = AtomicBoolean(false)

    private val virtualSinkStatePath: String
        get() = File(paths.getApplicationDataDirPath(), VIRTUAL_SINK_STATE_FILENAME).absolutePath

    init {
        registerShutdownHook()
        if (getPlatform().type == PlatformType.Linux) {
            cleanupOrphanVirtualSinksBlocking()
        }
    }

    override suspend fun listOutputDevices(): Result<List<AudioBridgeOutputDevice>> =
        withContext(Dispatchers.IO) {
            runCatching {
                audioBridgeListOutputDevices().map { endpoint ->
                    AudioBridgeOutputDevice(
                        id = endpoint.id,
                        name = endpoint.name,
                        isDefault = endpoint.isDefault,
                        isVirtualCable = endpoint.isVirtualCable,
                    )
                }
            }.onFailure { err ->
                logger.w(err) { "Failed to list audio output devices" }
            }
        }

    override suspend fun startSender(config: AudioBridgeHostStartConfig): Result<Int> =
        withContext(Dispatchers.IO) {
            cleanedUpOnExit.set(false)
            runCatching {
                val rustConfig = AudioBridgeSenderConfig(
                    targetIp = config.targetIp,
                    targetPort = config.targetPort.toUShort(),
                    udpPortRangeStart = config.udpPortRangeStart.toUShort(),
                    udpPortRangeEnd = config.udpPortRangeEnd.toUShort(),
                    sessionId = config.sessionId,
                    s2rKey = config.s2rKey,
                    frameDurationMs = config.frameDurationMs.toUByte(),
                    outputDeviceId = config.outputDeviceId,
                    useVirtualSink = config.useVirtualSink,
                    virtualSinkStatePath = if (getPlatform().type == PlatformType.Linux) {
                        virtualSinkStatePath
                    } else {
                        null
                    },
                )
                audioBridgeStartSender(rustConfig).toInt()
            }.onFailure { err ->
                logger.w(err) { "Failed to start Audio Bridge sender" }
            }
        }

    override suspend fun stopSender() {
        withContext(Dispatchers.IO) {
            runCatching { audioBridgeStopSender() }
                .onFailure { err -> logger.w(err) { "Error stopping Audio Bridge sender" } }
        }
    }

    override fun senderStats(): AudioBridgeHostStats = runCatching {
        val raw = audioBridgeSenderStats()
        AudioBridgeHostStats(
            isRunning = raw.isRunning,
            packetsSent = raw.packetsSent.toLong(),
            keepalivesSent = raw.keepalivesSent.toLong(),
            activeDeviceName = raw.activeDeviceName,
            boundUdpPort = raw.boundUdpPort.toInt(),
            lastError = raw.lastError,
            diagnostics = raw.diagnostics,
        )
    }.getOrElse { err ->
        AudioBridgeHostStats(isRunning = false, lastError = err.message)
    }

    override suspend fun cleanupOrphanVirtualSinks(): Boolean = withContext(Dispatchers.IO) {
        cleanupOrphanVirtualSinksBlocking()
    }

    /** Safe synchronous teardown for app exit and JVM shutdown hook. */
    fun shutdownSync() {
        if (!cleanedUpOnExit.compareAndSet(false, true)) return
        runCatching { audioBridgeStopSender() }
        if (getPlatform().type == PlatformType.Linux) {
            cleanupOrphanVirtualSinksBlocking()
        }
    }

    private fun cleanupOrphanVirtualSinksBlocking(): Boolean {
        return runCatching {
            val stateFile = File(virtualSinkStatePath)
            stateFile.parentFile?.mkdirs()
            audioBridgeCleanupOrphanVirtualSinks(stateFile.absolutePath)
        }.onFailure { err ->
            logger.w(err) { "Orphan virtual sink cleanup failed" }
        }.getOrDefault(false)
    }

    private fun registerShutdownHook() {
        if (!shutdownHookRegistered.compareAndSet(false, true)) return
        runCatching {
            Runtime.getRuntime().addShutdownHook(
                Thread({ shutdownSync() }, "spotube-audiobridge-cleanup")
            )
        }.onFailure { err ->
            logger.w(err) { "Failed to register Audio Bridge shutdown hook" }
        }
    }
}

class NoopAudioBridgeReceiverBridge : AudioBridgeReceiverBridge {
    private val _stats = MutableStateFlow(AudioBridgeReceiverStats())
    override val stats: StateFlow<AudioBridgeReceiverStats> = _stats.asStateFlow()

    override suspend fun allocateUdpPort(): Result<Int> =
        Result.failure(UnsupportedOperationException("Audio Bridge receiver is not supported on desktop"))

    override suspend fun startReceiver(config: AudioBridgeReceiverConfig): Result<Unit> =
        Result.failure(UnsupportedOperationException("Audio Bridge receiver is not supported on desktop"))

    override suspend fun updateBufferPreset(preset: AudioBridgeBufferPreset) = Unit
    override suspend fun updateUplinkKeepAwake(enabled: Boolean) = Unit
    override suspend fun stopReceiver() = Unit
    override fun hasNotificationPermission(): Boolean = true
    override suspend fun requestNotificationPermission(): Boolean = true
}
