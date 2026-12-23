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

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRouting
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.LockSupport
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Snapshot of live hardware/sink latency, buffer sizing, xruns, and active route state.
 */
internal data class AudioSinkTelemetry(
    val backendName: String,
    val isLowLatency: Boolean,
    val sampleRate: Int,
    val framesPerBurst: Int,
    val bufferSizeInFrames: Int,
    val bufferCapacityInFrames: Int,
    val queuedFrames: Int,
    val measuredLatencyMs: Int,
    val xRunCount: Int,
    val playState: Int,
    val headPosition: Long,
    val isBluetoothOutput: Boolean,
    val routeName: String?,
    val ringUnderrunCount: Long = 0L,
    val lastCallbackFrames: Int = 0,
)

/**
 * Abstraction over low-latency stereo 16-bit PCM output sinks for Android LAN Audio Bridge.
 */
internal interface AudioBridgeAudioSink : AutoCloseable {
    val backendName: String
    val sampleRate: Int
    val framesPerBurst: Int
    val isLowLatency: Boolean
    val isDisconnected: Boolean
    val isBluetoothOutput: Boolean
    val routeName: String?

    fun start(): Boolean

    /**
     * Writes [count] interleaved stereo PCM-16 samples starting at [offset] in [samples].
     * Returns the number of samples written, or a negative value on fatal/disconnected error.
     */
    fun writePcm(samples: ShortArray, count: Int, offset: Int = 0): Int

    fun pause()
    fun resume()
    fun flush()
    fun telemetry(): AudioSinkTelemetry
    override fun close()
}

/**
 * JNI bridge for `libspotube_oboe.so` (Google Oboe low-latency native sink).
 */
internal object OboeNativeBridge {
    private const val TAG = "OboeNativeBridge"
    private const val LIB_NAME = "spotube_oboe"

    @Volatile
    private var loadAttempted = false

    @Volatile
    private var libraryLoaded = false

    fun ensureLoaded(): Boolean {
        if (loadAttempted) return libraryLoaded
        synchronized(this) {
            if (loadAttempted) return libraryLoaded
            loadAttempted = true
            libraryLoaded = try {
                System.loadLibrary(LIB_NAME)
                true
            } catch (e: UnsatisfiedLinkError) {
                Log.w(TAG, "Failed to load native library $LIB_NAME: ${e.message}")
                false
            } catch (e: SecurityException) {
                Log.w(TAG, "SecurityException loading $LIB_NAME: ${e.message}")
                false
            }
            return libraryLoaded
        }
    }

    @JvmStatic
    external fun nativeOpen(): Long

    @JvmStatic
    external fun nativeStart(handle: Long): Boolean

    @JvmStatic
    external fun nativeWrite(handle: Long, samples: ShortArray, offset: Int, count: Int): Int

    @JvmStatic
    external fun nativeGetQueuedFrames(handle: Long): Int

    @JvmStatic
    external fun nativeGetSampleRate(handle: Long): Int

    @JvmStatic
    external fun nativeGetFramesPerBurst(handle: Long): Int

    @JvmStatic
    external fun nativeGetBufferSizeInFrames(handle: Long): Int

    @JvmStatic
    external fun nativeGetBufferCapacityInFrames(handle: Long): Int

    @JvmStatic
    external fun nativeGetLatencyMillis(handle: Long): Double

    @JvmStatic
    external fun nativeGetXRunCount(handle: Long): Int

    @JvmStatic
    external fun nativeGetRingUnderrunCount(handle: Long): Long

    @JvmStatic
    external fun nativeGetLastCallbackFrames(handle: Long): Int

    @JvmStatic
    external fun nativeIsGameUsage(handle: Long): Boolean

    @JvmStatic
    external fun nativeIsExclusive(handle: Long): Boolean

    @JvmStatic
    external fun nativeIsAAudio(handle: Long): Boolean

    @JvmStatic
    external fun nativeIsLowLatency(handle: Long): Boolean

    @JvmStatic
    external fun nativeIsDisconnected(handle: Long): Boolean

    @JvmStatic
    external fun nativePause(handle: Long)

    @JvmStatic
    external fun nativeResume(handle: Long)

    @JvmStatic
    external fun nativeFlush(handle: Long)

    @JvmStatic
    external fun nativeClose(handle: Long)
}

/**
 * Primary Android low-latency sink powered by Google Oboe (`libspotube_oboe.so`).
 *
 * Keeps SPSC ring occupancy tightly paced (<= 2 bursts) so playback naturally tracks hardware
 * consumption without accumulating extra write-backlog latency.
 */
internal class OboeAudioSink private constructor(
    private val audioManager: AudioManager,
    private val mainHandler: Handler,
    private val onRouteOrDisconnectChanged: () -> Unit,
    nativeHandle: Long,
) : AudioBridgeAudioSink {

    private val handleRef = AtomicLong(nativeHandle)
    private val handleLock = ReentrantReadWriteLock()
    private val closed = AtomicBoolean(false)
    private val routeChangeNotified = AtomicBoolean(false)
    private val totalFramesWritten = AtomicLong(0L)
    private val initialSystemSampleRate: Int = queryNativeSampleRate(audioManager)

    @Volatile
    private var started = false

    @Volatile
    private var paused = false

    @Volatile
    private var activeBluetoothOutput = false

    @Volatile
    private var activeRouteName: String? = null

    @Volatile
    private var activeRoutedDeviceId: Int = -1

    override val sampleRate: Int = OboeNativeBridge.nativeGetSampleRate(nativeHandle)
        .takeIf { it in 8_000..192_000 } ?: DEFAULT_SAMPLE_RATE_HZ

    override val framesPerBurst: Int = OboeNativeBridge.nativeGetFramesPerBurst(nativeHandle)
        .takeIf { it in 32..4096 } ?: DEFAULT_FRAMES_PER_BURST

    override val isLowLatency: Boolean = OboeNativeBridge.nativeIsLowLatency(nativeHandle)

    private val isAAudio: Boolean = OboeNativeBridge.nativeIsAAudio(nativeHandle)
    private val isExclusive: Boolean = OboeNativeBridge.nativeIsExclusive(nativeHandle)
    private val isGameUsage: Boolean = OboeNativeBridge.nativeIsGameUsage(nativeHandle)

    override val backendName: String = buildString {
        append("Oboe/")
        append(if (isAAudio) "AAudio" else "OpenSLES")
        append("(")
        append(if (isExclusive) "Exclusive" else "Shared")
        if (isGameUsage) append(",Game")
        append(")")
    }

    override val isDisconnected: Boolean
        get() = withNativeHandle(default = true) { h ->
            OboeNativeBridge.nativeIsDisconnected(h)
        }

    override val isBluetoothOutput: Boolean
        get() = activeBluetoothOutput

    override val routeName: String?
        get() = activeRouteName

    private val packetFrames: Int = ((sampleRate * 5) / 1000).coerceAtLeast(120)
    private val burstMs: Double = (framesPerBurst * 1000.0) / sampleRate.toDouble()
    private val primeFrames: Int = if (burstMs <= 10.5) {
        max(framesPerBurst + packetFrames, packetFrames * 2)
    } else {
        min(framesPerBurst + packetFrames * 2, 8192)
    }
    private val primeSilenceBuf = ShortArray(primeFrames * CHANNELS)
    private var nextPacedWriteNs: Long = 0L
    private var lastWriteDoneNs: Long = 0L

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            refreshRouteAndCheckChange()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            refreshRouteAndCheckChange()
        }
    }

    init {
        refreshRoute(initial = true)
        runCatching {
            audioManager.registerAudioDeviceCallback(deviceCallback, mainHandler)
        }
    }

    override fun start(): Boolean {
        if (closed.get()) return false
        if (started && !paused) return true

        // Prime 1 burst of silence so the first real-time callback does not underflow.
        var ok = false
        var bufSize = 0
        var bufCap = 0
        withNativeHandle(Unit) { h ->
            primeOneBurst(h)
            ok = OboeNativeBridge.nativeStart(h)
            if (ok) {
                bufSize = OboeNativeBridge.nativeGetBufferSizeInFrames(h)
                bufCap = OboeNativeBridge.nativeGetBufferCapacityInFrames(h)
            }
        }
        if (ok) {
            started = true
            paused = false
            nextPacedWriteNs = 0L
            lastWriteDoneNs = 0L
            Log.i(
                TAG,
                "$backendName started: rate=${sampleRate}Hz, burst=$framesPerBurst, " +
                    "buf=$bufSize/$bufCap, lowLatency=$isLowLatency",
            )
        }
        return ok
    }

    override fun writePcm(samples: ShortArray, count: Int, offset: Int): Int {
        if (count <= 0) return 0
        if (closed.get()) return -1

        if (isDisconnected) {
            notifyRouteOrDisconnectOnce("Oboe stream disconnected before write")
            return -1
        }

        // Smooth frame-cadence pacing locked to the DAC ring so large callbacks never drain
        // multiple packets from the jitter buffer back-to-back.
        val writeFrames = (count / CHANNELS).coerceAtLeast(1)
        val frameDurationNs = (writeFrames.toLong() * 1_000_000_000L) / sampleRate.toLong()
        val paceDeadlineNs = System.nanoTime() + MAX_PACE_WAIT_NS
        var lastQueued = 0
        var lastUrgentFloor = packetFrames
        while (!closed.get() && !Thread.currentThread().isInterrupted) {
            var cbFrames = framesPerBurst
            val queued = withNativeHandle(default = -1) { h ->
                if (OboeNativeBridge.nativeIsDisconnected(h)) {
                    -1
                } else {
                    val lastCb = OboeNativeBridge.nativeGetLastCallbackFrames(h)
                    if (lastCb > 0) cbFrames = lastCb
                    OboeNativeBridge.nativeGetQueuedFrames(h)
                }
            }
            if (queued < 0) {
                notifyRouteOrDisconnectOnce("Oboe stream disconnected while pacing")
                return -1
            }
            lastQueued = queued
            val isSmallBurst = cbFrames <= packetFrames * 2
            val urgentFloorFrames = max(cbFrames + packetFrames, packetFrames * 2)
            lastUrgentFloor = urgentFloorFrames
            val highWaterFrames = (if (isSmallBurst) {
                max(cbFrames + packetFrames * 2, packetFrames * 3)
            } else {
                max(cbFrames + packetFrames * 3, packetFrames * 5)
            }).coerceAtMost(MAX_HIGH_WATER_FRAMES)

            val nowNs = System.nanoTime()
            if (nowNs >= paceDeadlineNs) break

            if (queued > highWaterFrames) {
                LockSupport.parkNanos(PACE_PARK_NS)
                nextPacedWriteNs = System.nanoTime()
                continue
            }

            if (nextPacedWriteNs == 0L) {
                nextPacedWriteNs = nowNs
            }
            val minSpacingNs = frameDurationNs / 2L
            val earliestBySpacingNs = if (lastWriteDoneNs > 0L) lastWriteDoneNs + minSpacingNs else nowNs
            val targetByCadenceNs = if (queued < urgentFloorFrames) {
                nextPacedWriteNs - URGENT_CATCHUP_NS
            } else {
                nextPacedWriteNs
            }
            val targetNs = max(earliestBySpacingNs, targetByCadenceNs)
            if (nowNs < targetNs) {
                LockSupport.parkNanos(min(PACE_PARK_NS, targetNs - nowNs))
                continue
            }
            break
        }

        val nowAfterPace = System.nanoTime()
        var scheduledNext = (nextPacedWriteNs + frameDurationNs)
            .coerceAtLeast(nowAfterPace - frameDurationNs * 2L)
        if (lastQueued < lastUrgentFloor) {
            scheduledNext -= URGENT_CATCHUP_NS
        }
        nextPacedWriteNs = scheduledNext

        var writtenTotal = 0
        val writeDeadlineNs = System.nanoTime() + MAX_WRITE_WAIT_NS
        while (writtenTotal < count && !closed.get() && !Thread.currentThread().isInterrupted) {
            val written = withNativeHandle(default = -1) { h ->
                if (OboeNativeBridge.nativeIsDisconnected(h)) {
                    -1
                } else {
                    OboeNativeBridge.nativeWrite(
                        h,
                        samples,
                        offset + writtenTotal,
                        count - writtenTotal,
                    )
                }
            }
            if (written < 0) {
                notifyRouteOrDisconnectOnce("Oboe stream disconnected during write")
                return if (writtenTotal > 0) writtenTotal else -1
            }
            if (written > 0) {
                writtenTotal += written
                totalFramesWritten.addAndGet((written / CHANNELS).toLong())
            } else {
                if (System.nanoTime() >= writeDeadlineNs) break
                LockSupport.parkNanos(PACE_PARK_NS)
            }
        }
        lastWriteDoneNs = System.nanoTime()
        return writtenTotal
    }

    override fun pause() {
        withNativeHandle(Unit) { h ->
            OboeNativeBridge.nativePause(h)
            paused = true
            nextPacedWriteNs = 0L
            lastWriteDoneNs = 0L
        }
    }

    override fun resume() {
        withNativeHandle(Unit) { h ->
            // Drain any stale pre-pause audio and clear pending flush before priming 1 fresh burst.
            OboeNativeBridge.nativeFlush(h)
            primeOneBurst(h)
            OboeNativeBridge.nativeResume(h)
            started = true
            paused = false
            nextPacedWriteNs = 0L
            lastWriteDoneNs = 0L
        }
    }

    override fun flush() {
        withNativeHandle(Unit) { h ->
            OboeNativeBridge.nativeFlush(h)
            nextPacedWriteNs = 0L
            lastWriteDoneNs = 0L
        }
    }

    override fun telemetry(): AudioSinkTelemetry {
        var disconnectedNow = false
        val snapshot = withNativeHandle<AudioSinkTelemetry?>(default = null) { h ->
            disconnectedNow = OboeNativeBridge.nativeIsDisconnected(h)

            val bufferSize = OboeNativeBridge.nativeGetBufferSizeInFrames(h).coerceAtLeast(0)
            val bufferCapacity = OboeNativeBridge.nativeGetBufferCapacityInFrames(h).coerceAtLeast(0)
            val queuedFrames = OboeNativeBridge.nativeGetQueuedFrames(h).coerceAtLeast(0)
            val oboeLatencyMs = OboeNativeBridge.nativeGetLatencyMillis(h)
            val queuedMs = (queuedFrames * 1000.0) / sampleRate.toDouble()
            val measuredLatencyMs = if (oboeLatencyMs >= 0.0) {
                (oboeLatencyMs + queuedMs).roundToInt().coerceAtLeast(0)
            } else {
                (((bufferSize + queuedFrames).toDouble() * 1000.0) / sampleRate.toDouble())
                    .roundToInt()
                    .coerceAtLeast(0)
            }

            val oboeXRuns = OboeNativeBridge.nativeGetXRunCount(h).coerceAtLeast(0)
            val ringUnderruns = OboeNativeBridge.nativeGetRingUnderrunCount(h).coerceAtLeast(0L)
            val lastCbFrames = OboeNativeBridge.nativeGetLastCallbackFrames(h).coerceAtLeast(0)

            val playState = when {
                !started -> AudioTrack.PLAYSTATE_STOPPED
                paused -> AudioTrack.PLAYSTATE_PAUSED
                else -> AudioTrack.PLAYSTATE_PLAYING
            }
            val headPosition = (totalFramesWritten.get() - queuedFrames.toLong()).coerceAtLeast(0L)

            AudioSinkTelemetry(
                backendName = backendName,
                isLowLatency = isLowLatency,
                sampleRate = sampleRate,
                framesPerBurst = framesPerBurst,
                bufferSizeInFrames = bufferSize,
                bufferCapacityInFrames = bufferCapacity,
                queuedFrames = queuedFrames,
                measuredLatencyMs = measuredLatencyMs,
                xRunCount = oboeXRuns,
                playState = playState,
                headPosition = headPosition,
                isBluetoothOutput = activeBluetoothOutput,
                routeName = activeRouteName,
                ringUnderrunCount = ringUnderruns,
                lastCallbackFrames = lastCbFrames,
            )
        }

        if (snapshot == null) {
            return AudioSinkTelemetry(
                backendName = backendName,
                isLowLatency = isLowLatency,
                sampleRate = sampleRate,
                framesPerBurst = framesPerBurst,
                bufferSizeInFrames = 0,
                bufferCapacityInFrames = 0,
                queuedFrames = 0,
                measuredLatencyMs = 0,
                xRunCount = 0,
                playState = AudioTrack.PLAYSTATE_STOPPED,
                headPosition = totalFramesWritten.get(),
                isBluetoothOutput = activeBluetoothOutput,
                routeName = activeRouteName,
            )
        }

        if (disconnectedNow) {
            notifyRouteOrDisconnectOnce("Oboe stream disconnected during telemetry")
        }
        return snapshot
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { audioManager.unregisterAudioDeviceCallback(deviceCallback) }
        val h: Long
        handleLock.writeLock().lock()
        try {
            h = handleRef.getAndSet(0L)
        } finally {
            handleLock.writeLock().unlock()
        }
        if (h != 0L) {
            OboeNativeBridge.nativeClose(h)
        }
        started = false
        paused = false
    }

    private inline fun <T> withNativeHandle(default: T, block: (Long) -> T): T {
        handleLock.readLock().lock()
        try {
            val h = handleRef.get()
            if (closed.get() || h == 0L) return default
            return block(h)
        } finally {
            handleLock.readLock().unlock()
        }
    }

    private fun primeOneBurst(handle: Long) {
        if (OboeNativeBridge.nativeGetQueuedFrames(handle) >= primeFrames) return
        val written = OboeNativeBridge.nativeWrite(handle, primeSilenceBuf, 0, primeSilenceBuf.size)
        if (written > 0) {
            totalFramesWritten.addAndGet((written / CHANNELS).toLong())
        }
    }

    private fun refreshRouteAndCheckChange() {
        if (closed.get()) return
        val prevDeviceId = activeRoutedDeviceId
        refreshRoute(initial = false)
        val newDeviceId = activeRoutedDeviceId
        val newNativeRate = queryNativeSampleRate(audioManager)
        val rateChanged = newNativeRate != initialSystemSampleRate && newNativeRate != sampleRate
        val deviceChanged = prevDeviceId != -1 && newDeviceId != -1 && newDeviceId != prevDeviceId
        if (deviceChanged || rateChanged) {
            notifyRouteOrDisconnectOnce(
                "Output route/rate changed: deviceId $prevDeviceId -> $newDeviceId ($activeRouteName), " +
                    "rate $sampleRate -> $newNativeRate",
            )
        }
    }

    private fun refreshRoute(initial: Boolean) {
        val device = resolveActiveOutputDevice(audioManager) ?: return
        activeBluetoothOutput = isBluetoothOutputDevice(device.type)
        activeRouteName = device.productName?.toString()?.takeIf { it.isNotBlank() }
        if (initial || activeRoutedDeviceId == -1) {
            activeRoutedDeviceId = device.id
        } else {
            activeRoutedDeviceId = device.id
        }
    }

    private fun notifyRouteOrDisconnectOnce(reason: String) {
        if (routeChangeNotified.compareAndSet(false, true)) {
            Log.i(TAG, "$backendName requesting reopen: $reason")
            onRouteOrDisconnectChanged()
        }
    }

    companion object {
        private const val TAG = "OboeAudioSink"
        private const val MAX_HIGH_WATER_FRAMES = 12_288
        private const val URGENT_CATCHUP_NS = 500_000L // 0.5 ms gentle catch-up per packet
        private const val PACE_PARK_NS = 1_000_000L // 1 ms
        private const val MAX_PACE_WAIT_NS = 50_000_000L // 50 ms guard
        private const val MAX_WRITE_WAIT_NS = 100_000_000L // 100 ms guard

        fun tryCreate(
            audioManager: AudioManager,
            mainHandler: Handler,
            onRouteOrDisconnectChanged: () -> Unit,
        ): OboeAudioSink? {
            if (!OboeNativeBridge.ensureLoaded()) return null
            val handle = OboeNativeBridge.nativeOpen()
            if (handle == 0L) {
                Log.w(TAG, "Oboe nativeOpen returned 0; falling back to AudioTrack")
                return null
            }
            val sink = OboeAudioSink(
                audioManager = audioManager,
                mainHandler = mainHandler,
                onRouteOrDisconnectChanged = onRouteOrDisconnectChanged,
                nativeHandle = handle,
            )
            if (!sink.start()) {
                Log.w(TAG, "Oboe start failed; closing and falling back to AudioTrack")
                sink.close()
                return null
            }
            return sink
        }
    }
}

/**
 * Tuned Java `AudioTrack` fallback sink (`PERFORMANCE_MODE_LOW_LATENCY`, `setBufferSizeInFrames`,
 * underrun-driven `JavaLatencyTuner`, 1-burst prime only, fixed routing listener, and
 * `AudioTrack.getTimestamp()` presentation latency).
 */
internal class AudioTrackAudioSink private constructor(
    private val audioManager: AudioManager,
    private val mainHandler: Handler,
    private val onRouteOrDisconnectChanged: () -> Unit,
    private val track: AudioTrack,
    override val sampleRate: Int,
    override val framesPerBurst: Int,
) : AudioBridgeAudioSink {

    /**
     * Underrun-driven AudioTrack buffer tuner: starts at 2 bursts and bumps by +1 burst
     * on `underrunCount` increase, capped at `min(4 * framesPerBurst, bufferCapacityInFrames)`.
     */
    private class JavaLatencyTuner(
        private val track: AudioTrack,
        private val framesPerBurst: Int,
    ) {
        private val maxBufferFrames: Int = min(
            MAX_BURSTS * framesPerBurst,
            track.bufferCapacityInFrames,
        ).coerceAtLeast(framesPerBurst)

        private var currentBursts: Int = INITIAL_BURSTS
        private var lastUnderrunCount: Int = runCatching { track.underrunCount }.getOrDefault(0)
        private var writeTicks: Int = 0

        fun applyInitialTarget() {
            val target = min(INITIAL_BURSTS * framesPerBurst, maxBufferFrames)
                .coerceAtLeast(framesPerBurst)
            val applied = runCatching { track.setBufferSizeInFrames(target) }.getOrDefault(target)
            Log.i(
                TAG,
                "AudioTrack initial setBufferSizeInFrames: requested=$target, applied=$applied, " +
                    "capacity=${track.bufferCapacityInFrames}, burst=$framesPerBurst",
            )
        }

        fun onWriteTick() {
            if (++writeTicks % TUNE_INTERVAL_WRITES != 0) return
            if (currentBursts >= MAX_BURSTS) return
            val underruns = runCatching { track.underrunCount }.getOrDefault(lastUnderrunCount)
            if (underruns > lastUnderrunCount) {
                lastUnderrunCount = underruns
                currentBursts = min(currentBursts + 1, MAX_BURSTS)
                val target = min(currentBursts * framesPerBurst, maxBufferFrames)
                val applied = runCatching { track.setBufferSizeInFrames(target) }.getOrDefault(target)
                Log.i(
                    TAG,
                    "JavaLatencyTuner bumped buffer on underrun=$underruns -> " +
                        "$currentBursts bursts (target=$target, applied=$applied)",
                )
            }
        }

        private companion object {
            const val INITIAL_BURSTS = 2
            const val MAX_BURSTS = 4
            const val TUNE_INTERVAL_WRITES = 12
        }
    }

    private val closed = AtomicBoolean(false)
    private val routeChangeNotified = AtomicBoolean(false)
    private val totalFramesWritten = AtomicLong(0L)
    private val timestampLock = Any()
    private val reusableTimestamp = AudioTimestamp()
    private val latencyTuner = JavaLatencyTuner(track, framesPerBurst)
    private val primeSilenceBuf = ShortArray(framesPerBurst * CHANNELS)

    @Volatile
    private var started = false

    @Volatile
    private var activeRoutedDeviceId: Int = -1

    @Volatile
    private var activeBluetoothOutput: Boolean = false

    @Volatile
    private var activeRouteName: String? = null

    override val isLowLatency: Boolean =
        track.performanceMode == AudioTrack.PERFORMANCE_MODE_LOW_LATENCY

    override val backendName: String =
        if (isLowLatency) "AudioTrack(LowLatency)" else "AudioTrack(Normal)"

    override val isDisconnected: Boolean
        get() = closed.get() || routeChangeNotified.get()

    override val isBluetoothOutput: Boolean
        get() = activeBluetoothOutput

    override val routeName: String?
        get() = activeRouteName

    private val routingListener = AudioRouting.OnRoutingChangedListener { router ->
        if (closed.get() || router !== track) return@OnRoutingChangedListener
        val device = router.routedDevice ?: return@OnRoutingChangedListener
        updateRouteInfo(device)

        val prevId = activeRoutedDeviceId
        activeRoutedDeviceId = device.id

        val newRate = queryNativeSampleRate(audioManager)
        val rateChanged = newRate != sampleRate
        // Ignore the initial routing callback when prevId == -1 unless sample rate changed.
        val routeSwitched = prevId != -1 && device.id != prevId
        if (routeSwitched || rateChanged) {
            notifyRouteOrDisconnectOnce(
                "AudioTrack route/rate changed: deviceId $prevId -> ${device.id} " +
                    "(${device.productName}), rate $sampleRate -> $newRate",
            )
        }
    }

    init {
        latencyTuner.applyInitialTarget()
        resolveActiveOutputDevice(audioManager)?.let { updateRouteInfo(it) }
        track.addOnRoutingChangedListener(routingListener, mainHandler)
    }

    override fun start(): Boolean {
        if (closed.get()) return false
        if (started && track.playState == AudioTrack.PLAYSTATE_PLAYING) return true
        return try {
            // Prime only 1 burst of silence (never 100% of bufferSizeInFrames).
            primeOneBurst()
            track.play()
            started = true
            track.routedDevice?.let {
                activeRoutedDeviceId = it.id
                updateRouteInfo(it)
            }
            Log.i(
                TAG,
                "$backendName started: rate=${sampleRate}Hz, burst=$framesPerBurst, " +
                    "buf=${track.bufferSizeInFrames}/${track.bufferCapacityInFrames}, " +
                    "lowLatency=$isLowLatency",
            )
            true
        } catch (e: IllegalStateException) {
            Log.e(TAG, "AudioTrack.play failed", e)
            false
        }
    }

    override fun writePcm(samples: ShortArray, count: Int, offset: Int): Int {
        if (count <= 0) return 0
        if (closed.get()) return -1

        var writtenTotal = 0
        while (writtenTotal < count && !closed.get() && !Thread.currentThread().isInterrupted) {
            val written = track.write(
                samples,
                offset + writtenTotal,
                count - writtenTotal,
                AudioTrack.WRITE_BLOCKING,
            )
            if (written < 0) {
                Log.w(TAG, "AudioTrack.write error=$written; requesting sink reopen")
                notifyRouteOrDisconnectOnce("AudioTrack.write returned error $written")
                return written
            }
            if (written == 0) {
                LockSupport.parkNanos(1_000_000L)
            } else {
                writtenTotal += written
                totalFramesWritten.addAndGet((written / CHANNELS).toLong())
            }
        }
        latencyTuner.onWriteTick()
        return writtenTotal
    }

    override fun pause() {
        if (closed.get()) return
        runCatching {
            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                track.pause()
            }
        }
    }

    override fun resume() {
        if (closed.get()) return
        runCatching {
            primeOneBurst()
            track.play()
            started = true
        }
    }

    override fun flush() {
        if (closed.get()) return
        runCatching {
            track.flush()
            totalFramesWritten.set(0L)
        }
    }

    override fun telemetry(): AudioSinkTelemetry {
        if (closed.get()) {
            return AudioSinkTelemetry(
                backendName = backendName,
                isLowLatency = isLowLatency,
                sampleRate = sampleRate,
                framesPerBurst = framesPerBurst,
                bufferSizeInFrames = 0,
                bufferCapacityInFrames = 0,
                queuedFrames = 0,
                measuredLatencyMs = 0,
                xRunCount = 0,
                playState = AudioTrack.PLAYSTATE_STOPPED,
                headPosition = 0L,
                isBluetoothOutput = activeBluetoothOutput,
                routeName = activeRouteName,
            )
        }

        val bufferSize = runCatching { track.bufferSizeInFrames }.getOrDefault(0)
        val bufferCapacity = runCatching { track.bufferCapacityInFrames }.getOrDefault(0)
        val playState = runCatching { track.playState }.getOrDefault(AudioTrack.PLAYSTATE_STOPPED)
        val underruns = runCatching { track.underrunCount }.getOrDefault(0)
        val headPos = runCatching { track.playbackHeadPosition.toLong() and 0xFFFF_FFFFL }
            .getOrDefault(0L)
        val writtenFrames = totalFramesWritten.get()
        val queuedFrames = (writtenFrames - headPos)
            .coerceIn(0L, max(bufferCapacity, bufferSize).toLong())
            .toInt()

        val measuredLatencyMs = measurePresentationLatencyMs(writtenFrames, bufferSize)

        return AudioSinkTelemetry(
            backendName = backendName,
            isLowLatency = isLowLatency,
            sampleRate = sampleRate,
            framesPerBurst = framesPerBurst,
            bufferSizeInFrames = bufferSize,
            bufferCapacityInFrames = bufferCapacity,
            queuedFrames = queuedFrames,
            measuredLatencyMs = measuredLatencyMs,
            xRunCount = underruns,
            playState = playState,
            headPosition = headPos,
            isBluetoothOutput = activeBluetoothOutput,
            routeName = activeRouteName,
        )
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { track.removeOnRoutingChangedListener(routingListener) }
        runCatching {
            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                track.pause()
                track.flush()
            }
            track.stop()
        }
        runCatching { track.release() }
        started = false
    }

    private fun primeOneBurst() {
        val written = runCatching {
            track.write(primeSilenceBuf, 0, primeSilenceBuf.size, AudioTrack.WRITE_NON_BLOCKING)
        }.getOrDefault(0)
        if (written > 0) {
            totalFramesWritten.addAndGet((written / CHANNELS).toLong())
        }
    }

    private fun measurePresentationLatencyMs(writtenFrames: Long, bufferSizeFrames: Int): Int {
        val fallbackMs = ((bufferSizeFrames.toLong() * 1000L) / sampleRate.toLong())
            .toInt()
            .coerceAtLeast(0)
        return synchronized(timestampLock) {
            val hasTs = runCatching { track.getTimestamp(reusableTimestamp) }.getOrDefault(false)
            if (!hasTs || reusableTimestamp.nanoTime <= 0L || writtenFrames < reusableTimestamp.framePosition) {
                return@synchronized fallbackMs
            }
            val nowNs = System.nanoTime()
            val queuedFrames = writtenFrames - reusableTimestamp.framePosition
            val presentationMs = ((queuedFrames * 1000L) / sampleRate.toLong()) -
                ((nowNs - reusableTimestamp.nanoTime) / 1_000_000L)
            if (presentationMs in 0L..MAX_SANE_LATENCY_MS) {
                presentationMs.toInt()
            } else {
                fallbackMs
            }
        }
    }

    private fun updateRouteInfo(device: AudioDeviceInfo) {
        activeBluetoothOutput = isBluetoothOutputDevice(device.type)
        activeRouteName = device.productName?.toString()?.takeIf { it.isNotBlank() }
    }

    private fun notifyRouteOrDisconnectOnce(reason: String) {
        if (routeChangeNotified.compareAndSet(false, true)) {
            Log.i(TAG, "$backendName requesting reopen: $reason")
            onRouteOrDisconnectChanged()
        }
    }

    companion object {
        private const val TAG = "AudioTrackAudioSink"
        private const val CAPACITY_BURST_MULTIPLIER = 4
        private const val MAX_SANE_LATENCY_MS = 2_000L

        fun create(
            audioManager: AudioManager,
            mainHandler: Handler,
            onRouteOrDisconnectChanged: () -> Unit,
        ): AudioTrackAudioSink {
            val nativeRate = queryNativeSampleRate(audioManager)
            val framesPerBurst = queryFramesPerBurst(audioManager)
            val burstBytes = framesPerBurst * BYTES_PER_FRAME
            val minBufBytes = AudioTrack.getMinBufferSize(
                nativeRate,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(burstBytes)
            val minCapacityBytes = max(minBufBytes, burstBytes * CAPACITY_BURST_MULTIPLIER)
            val alignedCapacityBytes = ((minCapacityBytes + burstBytes - 1) / burstBytes) * burstBytes

            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()

            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(nativeRate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .build()

            val track = AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(format)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(alignedCapacityBytes)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()

            val sink = AudioTrackAudioSink(
                audioManager = audioManager,
                mainHandler = mainHandler,
                onRouteOrDisconnectChanged = onRouteOrDisconnectChanged,
                track = track,
                sampleRate = nativeRate,
                framesPerBurst = framesPerBurst,
            )
            sink.start()
            return sink
        }
    }
}

/**
 * Selects the best available low-latency Android output sink:
 * tries native Google Oboe (`OboeAudioSink`) first and falls back cleanly to tuned `AudioTrackAudioSink`.
 */
internal fun createBestAudioBridgeSink(
    context: Context,
    audioManager: AudioManager,
    mainHandler: Handler,
    onRouteOrDisconnectChanged: () -> Unit,
): AudioBridgeAudioSink {
    @Suppress("UNUSED_VARIABLE")
    val appContext = context.applicationContext
    val oboeSink = OboeAudioSink.tryCreate(
        audioManager = audioManager,
        mainHandler = mainHandler,
        onRouteOrDisconnectChanged = onRouteOrDisconnectChanged,
    )
    if (oboeSink != null) {
        return oboeSink
    }
    Log.w(SINK_FACTORY_TAG, "Falling back to tuned AudioTrackAudioSink")
    return AudioTrackAudioSink.create(
        audioManager = audioManager,
        mainHandler = mainHandler,
        onRouteOrDisconnectChanged = onRouteOrDisconnectChanged,
    )
}

private const val SINK_FACTORY_TAG = "AudioBridgeSinkFactory"
private const val CHANNELS = 2
private const val BYTES_PER_FRAME = CHANNELS * 2 // Stereo 16-bit PCM = 4 bytes/frame
private const val DEFAULT_SAMPLE_RATE_HZ = 48_000
private const val DEFAULT_FRAMES_PER_BURST = 240

// API 31+/33+ BLE Audio device type constants by numeric value (minSdk 28 safe).
private const val TYPE_BLE_HEADSET = 26
private const val TYPE_BLE_SPEAKER = 27
private const val TYPE_BLE_BROADCAST = 30

private fun queryNativeSampleRate(audioManager: AudioManager): Int {
    val raw = audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull()
    return raw?.takeIf { it in 8_000..192_000 } ?: DEFAULT_SAMPLE_RATE_HZ
}

private fun queryFramesPerBurst(audioManager: AudioManager): Int {
    val raw = audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull()
    return raw?.takeIf { it in 32..4096 } ?: DEFAULT_FRAMES_PER_BURST
}

private fun isBluetoothOutputDevice(deviceType: Int): Boolean = when (deviceType) {
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
    AudioDeviceInfo.TYPE_HEARING_AID,
    TYPE_BLE_HEADSET,
    TYPE_BLE_SPEAKER,
    TYPE_BLE_BROADCAST,
    -> true
    else -> false
}

private fun resolveActiveOutputDevice(audioManager: AudioManager): AudioDeviceInfo? {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        val routed = runCatching { audioManager.getAudioDevicesForAttributes(attrs) }
            .getOrNull()
            .orEmpty()
        routed.firstOrNull()?.let { return it }
    }
    val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
    outputs.firstOrNull { isBluetoothOutputDevice(it.type) }?.let { return it }
    outputs.firstOrNull {
        it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
            it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
            it.type == AudioDeviceInfo.TYPE_USB_DEVICE
    }?.let { return it }
    return outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
}
