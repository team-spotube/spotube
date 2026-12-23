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
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.spotube.spotube.modules.settings.AudioBridgeBufferPreset
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.security.GeneralSecurityException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 256-packet sliding anti-replay bitmap window (RFC 6479 style) with split read-only check
 * ([checkOnly]) before AEAD decryption and post-authentication commit ([advance]).
 *
 * Prevents a forged high-sequence packet from advancing the window and stalling playback.
 */
internal class ReplayWindow256 {
    private var initialized: Boolean = false
    private var maxSeq: UInt = 0u
    private val bitmap = LongArray(4)

    fun reset() {
        initialized = false
        maxSeq = 0u
        bitmap.fill(0L)
    }

    fun checkOnly(seq: UInt): Boolean {
        if (!initialized) return true
        if (seq > maxSeq) return true
        val diff = maxSeq - seq
        if (diff >= WINDOW_SIZE) return false
        val word = (diff / 64u).toInt()
        val bit = (diff % 64u).toInt()
        return ((bitmap[word] ushr bit) and 1L) == 0L
    }

    fun advance(seq: UInt) {
        if (!initialized) {
            initialized = true
            maxSeq = seq
            bitmap[0] = 1L
            bitmap[1] = 0L
            bitmap[2] = 0L
            bitmap[3] = 0L
            return
        }
        if (seq > maxSeq) {
            val shift = seq - maxSeq
            shiftLeft(shift)
            bitmap[0] = bitmap[0] or 1L
            maxSeq = seq
        } else {
            val diff = maxSeq - seq
            if (diff < WINDOW_SIZE) {
                val word = (diff / 64u).toInt()
                val bit = (diff % 64u).toInt()
                bitmap[word] = bitmap[word] or (1L shl bit)
            }
        }
    }

    private fun shiftLeft(shift: UInt) {
        if (shift >= WINDOW_SIZE) {
            bitmap.fill(0L)
            return
        }
        val wordShift = (shift / 64u).toInt()
        val bitShift = (shift % 64u).toInt()
        for (idx in 3 downTo 0) {
            if (idx < wordShift) {
                bitmap[idx] = 0L
                continue
            }
            val src = idx - wordShift
            var value = bitmap[src] shl bitShift
            if (bitShift > 0 && src > 0) {
                value = value or (bitmap[src - 1] ushr (64 - bitShift))
            }
            bitmap[idx] = value
        }
    }

    private companion object {
        const val WINDOW_SIZE: UInt = 256u
    }
}

/**
 * Low-latency Android UDP PCM receiver and audio output engine for LAN Audio Bridge v1.
 *
 * Key design constraints enforced:
 * - Zero per-packet UniFFI calls and zero hot-path audio buffer allocations.
 * - Conscrypt JCA `Cipher.getInstance("ChaCha20-Poly1305")` with `IvParameterSpec(nonce12)`
 *   (API 28+ safe; never `ChaCha20ParameterSpec`), `updateAAD`, and 5-arg `doFinal`.
 * - Pre-decryption validation (`magic`, `version`, `session_id`, length) + 256-pkt
 *   verify-before-advance [ReplayWindow256].
 * - `AdaptiveJitterBuffer` -> `AdaptivePcmResampler` -> `AudioBridgeAudioSink`
 *   (Google Oboe native `LowLatency` callback primary with tuned `AudioTrackAudioSink` fallback).
 * - Never calls `AudioTrack.setPlaybackRate()` or `setPlaybackParams()`.
 * - Both UDP RX and audio output threads run at `Process.THREAD_PRIORITY_URGENT_AUDIO`.
 * - 1 Hz authenticated UDP RTT ping/echo for true measured glass-to-ear latency telemetry.
 */
internal class AudioBridgePlaybackEngine(
    context: Context,
    private val config: AudioBridgeReceiverConfig,
    preBoundSocket: DatagramSocket? = null,
    private val onStatsChanged: (AudioBridgeReceiverStats) -> Unit = {},
) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private val keyCopy = config.s2rKey.copyOf()
    private val secretKeySpec = SecretKeySpec(keyCopy, "ChaCha20")

    private val expectedFramesPerPacket = (config.sampleRate * config.frameDurationMs) / 1000
    private val expectedSamplesPerPacket = expectedFramesPerPacket * config.channels
    private val expectedPayloadBytes = expectedSamplesPerPacket * (config.bitDepth / 8)

    private val jitterLock = Any()
    private val jitterBuffer = AdaptiveJitterBuffer(
        sampleRateHz = config.sampleRate,
        channels = config.channels,
        frameDurationMs = config.frameDurationMs,
        initialPreset = config.bufferPreset,
    )
    private var inSenderSilenceMode = false

    private val running = AtomicBoolean(false)
    private val recreateTrackRequested = AtomicBoolean(false)
    private val hasReceivedFirstPacket = AtomicBoolean(false)
    private val lastValidPacketElapsedMs = AtomicLong(0L)
    @Volatile
    private var sessionStartElapsedMs: Long = 0L

    // Zero-allocation diagnostic counters
    private val rxTotalPackets = AtomicLong(0L)
    private val rxAudioPackets = AtomicLong(0L)
    private val rxSilenceKeepalives = AtomicLong(0L)
    private val rxDroppedHeader = AtomicLong(0L)
    private val rxDroppedReplay = AtomicLong(0L)
    private val rxAuthFailed = AtomicLong(0L)
    private val rxPushLate = AtomicLong(0L)
    private val rxPushDup = AtomicLong(0L)
    private val rxPushOverflow = AtomicLong(0L)
    private val rxPeakRecent = AtomicInteger(0)
    private val rxPeakMax = AtomicInteger(0)
    private val popAudioFrames = AtomicLong(0L)
    private val popPlcFrames = AtomicLong(0L)
    private val popSilenceFrames = AtomicLong(0L)
    private val popPrimingFrames = AtomicLong(0L)
    private val outPeakRecent = AtomicInteger(0)
    private val outPeakMax = AtomicInteger(0)
    private val sinkWriteCalls = AtomicLong(0L)
    private val sinkSamplesWritten = AtomicLong(0L)
    private val sinkWriteErrors = AtomicLong(0L)
    private val sinkRecreateCount = AtomicLong(0L)
    private val pingEchoesReceived = AtomicLong(0L)
    @Volatile
    private var measuredRttMs: Int = 0
    @Volatile
    private var hasMeasuredRtt: Boolean = false
    private var measuredRttMsFloat: Float = 0f
    @Volatile
    private var lastWriteErrorCode: Int = 0
    @Volatile
    private var audioFocusResult: Int = -1
    @Volatile
    private var lastDiagLogMs: Long = 0L
    @Volatile
    private var lastSinkSystemSampleRate: Int = 0

    @Volatile
    private var pausedNoisy = false

    @Volatile
    private var pausedAudioFocus = false

    @Volatile
    private var ducked = false

    @Volatile
    private var uplinkKeepAwakeEnabled = config.uplinkKeepAwakeEnabled

    @Volatile
    private var activeFastTrack = false

    @Volatile
    private var activeBluetoothOutput = false

    @Volatile
    private var activeRouteName: String? = null

    @Volatile
    private var currentStatus = ReceiverPlaybackStatus.CONNECTING

    @Volatile
    private var lastErrorMessage: String? = null

    private val socketRef = AtomicReference<DatagramSocket?>(preBoundSocket)
    private val sinkRef = AtomicReference<AudioBridgeAudioSink?>(null)

    private var rxThread: Thread? = null
    private var audioThread: Thread? = null
    private var probeThread: Thread? = null

    private val _stats = MutableStateFlow(AudioBridgeReceiverStats(status = ReceiverPlaybackStatus.CONNECTING))
    val stats: StateFlow<AudioBridgeReceiverStats> = _stats.asStateFlow()

    fun start(): Result<Unit> {
        if (!running.compareAndSet(false, true)) {
            return Result.success(Unit)
        }

        val serverHost = config.hostIp.trim().removePrefix("[").removeSuffix("]")
        val serverAddress = runCatching { InetAddress.getByName(serverHost) }.getOrElse { err ->
            running.set(false)
            return Result.failure(err)
        }

        val socket = runCatching {
            val existing = socketRef.getAndSet(null)
            val sock = if (existing != null && !existing.isClosed && existing.localPort == config.localUdpPort) {
                existing
            } else {
                runCatching { existing?.close() }
                runCatching { DatagramSocket(config.localUdpPort) }.getOrElse { DatagramSocket(0) }
            }
            sock.soTimeout = SOCKET_SO_TIMEOUT_MS
            runCatching { sock.receiveBufferSize = SOCKET_RCV_BUF_BYTES }
            runCatching { sock.trafficClass = DSCP_WMM_EF }
            sock.connect(serverAddress, config.serverUdpPort)
            sock
        }.getOrElse { err ->
            running.set(false)
            return Result.failure(err)
        }

        socketRef.set(socket)
        Log.i(TAG, "UDP socket ready on local port ${socket.localPort} -> ${config.hostIp}:${config.serverUdpPort}")
        val startNowMs = SystemClock.elapsedRealtime()
        sessionStartElapsedMs = startNowMs
        lastValidPacketElapsedMs.set(startNowMs)
        hasReceivedFirstPacket.set(false)
        hasMeasuredRtt = false
        measuredRttMs = 0
        measuredRttMsFloat = 0f
        pingEchoesReceived.set(0L)
        recreateTrackRequested.set(false)
        currentStatus = ReceiverPlaybackStatus.BUFFERING
        inspectCurrentSystemRoute()
        publishStats(force = true)

        probeThread = Thread({ runProbeAndKeepAwakeLoop(socket, serverAddress) }, "audio-bridge-probe").apply {
            isDaemon = true
            start()
        }
        rxThread = Thread({ runUdpReceiveLoop(socket) }, "audio-bridge-udp-rx").apply {
            isDaemon = true
            start()
        }
        audioThread = Thread({ runAudioOutputLoop() }, "audio-bridge-audio-out").apply {
            isDaemon = true
            start()
        }

        return Result.success(Unit)
    }

    fun updateBufferPreset(preset: AudioBridgeBufferPreset) {
        synchronized(jitterLock) {
            jitterBuffer.updatePreset(preset)
        }
    }

    fun updateUplinkKeepAwake(enabled: Boolean) {
        uplinkKeepAwakeEnabled = enabled
    }

    fun setNoisyPaused(paused: Boolean) {
        val wasPaused = pausedNoisy
        pausedNoisy = paused
        if (paused) {
            currentStatus = ReceiverPlaybackStatus.PAUSED_NOISY
        } else if (wasPaused) {
            synchronized(jitterLock) {
                jitterBuffer.reset()
                inSenderSilenceMode = false
            }
            currentStatus = if (pausedAudioFocus) {
                ReceiverPlaybackStatus.PAUSED_AUDIO_FOCUS
            } else {
                ReceiverPlaybackStatus.BUFFERING
            }
        }
        publishStats(force = true)
    }

    fun setAudioFocusPaused(paused: Boolean) {
        val wasPaused = pausedAudioFocus
        pausedAudioFocus = paused
        if (paused) {
            if (!pausedNoisy) {
                currentStatus = ReceiverPlaybackStatus.PAUSED_AUDIO_FOCUS
            }
        } else if (wasPaused && !pausedNoisy) {
            synchronized(jitterLock) {
                jitterBuffer.reset()
                inSenderSilenceMode = false
            }
            currentStatus = ReceiverPlaybackStatus.BUFFERING
        }
        publishStats(force = true)
    }

    fun setDucked(shouldDuck: Boolean) {
        ducked = shouldDuck
    }

    fun setAudioFocusGrantResult(result: Int) {
        audioFocusResult = result
    }

    /** Called by [AudioBridgeReceiverService] when `AudioDeviceCallback` signals a topology change. */
    fun onAudioDevicesChanged() {
        val sink = sinkRef.get()
        if (sink != null) {
            val newRate = queryNativeSampleRate()
            val systemRateChanged = lastSinkSystemSampleRate > 0 && newRate != lastSinkSystemSampleRate
            if (sink.isDisconnected || (systemRateChanged && newRate != sink.sampleRate)) {
                Log.i(
                    TAG,
                    "Audio device/rate change requires sink reopen " +
                        "(disconnected=${sink.isDisconnected}, rate=${sink.sampleRate}->$newRate)",
                )
                recreateTrackRequested.set(true)
            }
            syncRouteFromSink(sink)
        } else {
            inspectCurrentSystemRoute()
        }
        publishStats(force = true)
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) {
            runCatching { socketRef.getAndSet(null)?.close() }
            keyCopy.fill(0)
            return
        }

        runCatching { socketRef.getAndSet(null)?.close() }
        probeThread?.interrupt()
        rxThread?.interrupt()
        audioThread?.interrupt()

        joinQuietly(probeThread)
        joinQuietly(rxThread)
        joinQuietly(audioThread)
        probeThread = null
        rxThread = null
        audioThread = null

        closeSink(sinkRef.getAndSet(null))
        keyCopy.fill(0)
        currentStatus = ReceiverPlaybackStatus.IDLE
        publishStats(force = true)
    }

    private fun runProbeAndKeepAwakeLoop(socket: DatagramSocket, serverAddress: InetAddress) {
        val encryptCipher = runCatching { Cipher.getInstance(CIPHER_TRANSFORMATION) }.getOrElse { err ->
            Log.e(TAG, "Failed to initialize ChaCha20-Poly1305 cipher for uplink probes", err)
            lastErrorMessage = err.message
            return
        }

        val probeBuf = ByteArray(AudioBridgeConstants.PACKET_HEADER_SIZE + AudioBridgeConstants.AEAD_TAG_SIZE)
        val probeNonce = ByteArray(AEAD_NONCE_LEN)
        val probeDatagram = DatagramPacket(probeBuf, probeBuf.size, serverAddress, config.serverUdpPort)
        var r2sSeq = 0u

        // Send initial authenticated UDP Ready probe immediately so the Rust sender's
        // return-routability gate opens right away. Retry with monotonic R2S seq until
        // the first S2R audio/keepalive packet arrives (never reusing a nonce).
        var initialRetries = 0
        var lastStatsPublishMs = SystemClock.elapsedRealtime()
        while (running.get() && !hasReceivedFirstPacket.get() && initialRetries < INITIAL_READY_PROBE_RETRIES) {
            if (r2sSeq >= MAX_SAFE_SEQ) return
            val nowInitMs = SystemClock.elapsedRealtime()
            val tsMs = (nowInitMs - sessionStartElapsedMs).coerceAtLeast(0L).toUInt()
            val sent = sendAuthenticatedR2sProbe(
                socket = socket,
                cipher = encryptCipher,
                probeBuf = probeBuf,
                nonceBuf = probeNonce,
                packet = probeDatagram,
                seq = r2sSeq,
                timestampMs = tsMs,
                isPing = false,
            )
            r2sSeq += 1u
            if (!sent) {
                break
            }
            if (initialRetries == 0) {
                Log.i(TAG, "Sent initial authenticated UDP Ready probe to ${config.hostIp}:${config.serverUdpPort}")
            }
            if (nowInitMs - lastStatsPublishMs >= STATS_PUBLISH_INTERVAL_MS) {
                publishStats(force = true)
                lastStatsPublishMs = nowInitMs
            }
            initialRetries++
            if (!sleepInterruptibly(INITIAL_READY_PROBE_INTERVAL_MS)) return
        }

        // Steady-state uplink loop sharing strictly monotonic `r2sSeq`:
        // - 1 Hz authenticated RTT ping (FLAG_SILENCE | FLAG_PING) once S2R packets are flowing.
        // - Periodic 250 ms telemetry/stats publish (kept off the real-time audio thread).
        // - Optional 35 ms screen-off keep-awake probe (FLAG_SILENCE) to counteract 802.11 PSM bursts.
        var lastPingSentMs = 0L
        while (running.get()) {
            if (r2sSeq >= MAX_SAFE_SEQ) {
                Log.w(TAG, "R2S sequence ceiling reached; stopping uplink probes and pings")
                return
            }

            val nowMs = SystemClock.elapsedRealtime()
            if (nowMs - lastStatsPublishMs >= STATS_PUBLISH_INTERVAL_MS) {
                publishStats(force = true)
                lastStatsPublishMs = nowMs
            }

            var sentPingThisTick = false
            if (hasReceivedFirstPacket.get() &&
                (lastPingSentMs == 0L || nowMs - lastPingSentMs >= RTT_PING_INTERVAL_MS)
            ) {
                val tsMs = (nowMs - sessionStartElapsedMs).coerceAtLeast(0L).toUInt()
                sendAuthenticatedR2sProbe(
                    socket = socket,
                    cipher = encryptCipher,
                    probeBuf = probeBuf,
                    nonceBuf = probeNonce,
                    packet = probeDatagram,
                    seq = r2sSeq,
                    timestampMs = tsMs,
                    isPing = true,
                )
                r2sSeq += 1u
                lastPingSentMs = nowMs
                sentPingThisTick = true
            }

            if (uplinkKeepAwakeEnabled && !pausedNoisy && !pausedAudioFocus && !isScreenInteractive()) {
                if (!sentPingThisTick) {
                    if (r2sSeq >= MAX_SAFE_SEQ) {
                        Log.w(TAG, "R2S sequence ceiling reached; stopping uplink keep-awake probes")
                        return
                    }
                    val tsMs = (SystemClock.elapsedRealtime() - sessionStartElapsedMs).coerceAtLeast(0L).toUInt()
                    sendAuthenticatedR2sProbe(
                        socket = socket,
                        cipher = encryptCipher,
                        probeBuf = probeBuf,
                        nonceBuf = probeNonce,
                        packet = probeDatagram,
                        seq = r2sSeq,
                        timestampMs = tsMs,
                        isPing = false,
                    )
                    r2sSeq += 1u
                }
                if (!sleepInterruptibly(UPLINK_KEEP_AWAKE_INTERVAL_MS)) return
            } else {
                val afterMs = SystemClock.elapsedRealtime()
                val remainingToStats = STATS_PUBLISH_INTERVAL_MS - (afterMs - lastStatsPublishMs)
                val remainingToWake = if (hasReceivedFirstPacket.get() && lastPingSentMs > 0L) {
                    minOf(remainingToStats, RTT_PING_INTERVAL_MS - (afterMs - lastPingSentMs))
                } else {
                    remainingToStats
                }
                val sleepMs = remainingToWake.coerceIn(10L, KEEP_AWAKE_IDLE_POLL_MS)
                if (!sleepInterruptibly(sleepMs)) return
            }
        }
    }

    private fun sendAuthenticatedR2sProbe(
        socket: DatagramSocket,
        cipher: Cipher,
        probeBuf: ByteArray,
        nonceBuf: ByteArray,
        packet: DatagramPacket,
        seq: UInt,
        timestampMs: UInt,
        isPing: Boolean,
    ): Boolean {
        return try {
            // 16-byte big-endian header with FLAG_SILENCE (and FLAG_PING for RTT probes)
            val codecFlags = if (isPing) {
                AudioBridgeConstants.CODEC_PCM_S16LE or
                    AudioBridgeConstants.FLAG_SILENCE or
                    AudioBridgeConstants.FLAG_PING
            } else {
                AudioBridgeConstants.CODEC_PCM_S16LE or AudioBridgeConstants.FLAG_SILENCE
            }
            probeBuf[0] = AudioBridgeConstants.PACKET_MAGIC_0
            probeBuf[1] = AudioBridgeConstants.PACKET_MAGIC_1
            probeBuf[2] = AudioBridgeConstants.PROTOCOL_VERSION.toByte()
            probeBuf[3] = codecFlags.toByte()
            writeU32BE(probeBuf, 4, config.sessionId)
            writeU32BE(probeBuf, 8, seq)
            writeU32BE(probeBuf, 12, timestampMs)

            fillNonce(nonceBuf, config.sessionId, AudioBridgeConstants.DIRECTION_R2S, seq)
            cipher.init(Cipher.ENCRYPT_MODE, secretKeySpec, IvParameterSpec(nonceBuf))
            cipher.updateAAD(probeBuf, 0, AudioBridgeConstants.PACKET_HEADER_SIZE)
            cipher.doFinal(EMPTY_BYTES, 0, 0, probeBuf, AudioBridgeConstants.PACKET_HEADER_SIZE)

            packet.length = probeBuf.size
            socket.send(packet)
            true
        } catch (e: Exception) {
            if (running.get()) {
                Log.w(TAG, "Failed sending R2S UDP probe (ping=$isPing): ${e.message}")
            }
            false
        }
    }

    private fun runUdpReceiveLoop(socket: DatagramSocket) {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }

        val decryptCipher = runCatching { Cipher.getInstance(CIPHER_TRANSFORMATION) }.getOrElse { err ->
            Log.e(TAG, "ChaCha20-Poly1305 cipher unavailable", err)
            lastErrorMessage = "ChaCha20-Poly1305 unavailable: ${err.message}"
            currentStatus = ReceiverPlaybackStatus.ERROR
            publishStats(force = true)
            return
        }

        val packetBuf = ByteArray(MAX_UDP_PACKET_BYTES)
        val decryptBuf = ByteArray(MAX_UDP_PACKET_BYTES)
        val pcmShortBuf = ShortArray(expectedSamplesPerPacket)
        val nonceBuf = ByteArray(AEAD_NONCE_LEN)
        val datagram = DatagramPacket(packetBuf, packetBuf.size)
        val replayWindow = ReplayWindow256()

        var lastAuthFailLogMs = 0L
        var suppressedAuthFailures = 0L
        var rxIntervalPeak = 0
        var rxPeakResetMs = SystemClock.elapsedRealtime()
        var cachedScreenInteractive = isScreenInteractive()
        var lastScreenCheckMs = rxPeakResetMs

        while (running.get()) {
            datagram.length = packetBuf.size
            val receivedLen = try {
                socket.receive(datagram)
                datagram.length
            } catch (_: SocketTimeoutException) {
                checkRebufferingWatchdog()
                continue
            } catch (e: Exception) {
                if (running.get()) {
                    Log.w(TAG, "UDP receive interrupted: ${e.message}")
                }
                break
            }

            rxTotalPackets.incrementAndGet()

            // 1. Validate header and payload length strictly BEFORE AEAD decryption.
            if (receivedLen < AudioBridgeConstants.PACKET_HEADER_SIZE + AudioBridgeConstants.AEAD_TAG_SIZE) {
                rxDroppedHeader.incrementAndGet()
                continue
            }
            if (packetBuf[0] != AudioBridgeConstants.PACKET_MAGIC_0 ||
                packetBuf[1] != AudioBridgeConstants.PACKET_MAGIC_1
            ) {
                rxDroppedHeader.incrementAndGet()
                continue
            }
            if (packetBuf[2].toInt() != AudioBridgeConstants.PROTOCOL_VERSION) {
                rxDroppedHeader.incrementAndGet()
                continue
            }
            val codecFlags = packetBuf[3].toInt() and 0xFF
            val codec = codecFlags and 0x0F
            if (codec != AudioBridgeConstants.CODEC_PCM_S16LE) {
                rxDroppedHeader.incrementAndGet()
                continue
            }
            val isSilence = (codecFlags and AudioBridgeConstants.FLAG_SILENCE) != 0
            val isPing = (codecFlags and AudioBridgeConstants.FLAG_PING) != 0
            val sessionId = readU32BE(packetBuf, 4)
            if (sessionId != config.sessionId) {
                rxDroppedHeader.incrementAndGet()
                continue
            }
            val payloadLen = receivedLen - AudioBridgeConstants.PACKET_HEADER_SIZE - AudioBridgeConstants.AEAD_TAG_SIZE
            if (isPing) {
                if (payloadLen != 0) {
                    rxDroppedHeader.incrementAndGet()
                    continue
                }
            } else if (isSilence) {
                if (payloadLen != 0 && payloadLen != expectedPayloadBytes) {
                    rxDroppedHeader.incrementAndGet()
                    continue
                }
            } else {
                if (payloadLen != expectedPayloadBytes) {
                    rxDroppedHeader.incrementAndGet()
                    continue
                }
            }

            val seq = readU32BE(packetBuf, 8)
            val packetTimestampMs = readU32BE(packetBuf, 12)
            // 2. Read-only anti-replay check BEFORE AEAD decryption (verify-before-advance).
            if (!replayWindow.checkOnly(seq)) {
                rxDroppedReplay.incrementAndGet()
                continue
            }

            // 3. Zero-allocation Conscrypt AEAD decrypt with IvParameterSpec(nonce12) + AAD + 5-arg doFinal.
            fillNonce(nonceBuf, sessionId, AudioBridgeConstants.DIRECTION_S2R, seq)
            val plainLen = try {
                decryptCipher.init(Cipher.DECRYPT_MODE, secretKeySpec, IvParameterSpec(nonceBuf))
                decryptCipher.updateAAD(packetBuf, 0, AudioBridgeConstants.PACKET_HEADER_SIZE)
                decryptCipher.doFinal(
                    packetBuf,
                    AudioBridgeConstants.PACKET_HEADER_SIZE,
                    receivedLen - AudioBridgeConstants.PACKET_HEADER_SIZE,
                    decryptBuf,
                    0,
                )
            } catch (_: GeneralSecurityException) {
                rxAuthFailed.incrementAndGet()
                val now = SystemClock.elapsedRealtime()
                if (now - lastAuthFailLogMs >= AUTH_FAIL_LOG_INTERVAL_MS) {
                    Log.w(TAG, "Dropped UDP packet with invalid Poly1305 tag (suppressed=$suppressedAuthFailures)")
                    lastAuthFailLogMs = now
                    suppressedAuthFailures = 0L
                } else {
                    suppressedAuthFailures++
                }
                continue
            }

            // 4. Advance replay window ONLY after Poly1305 verification succeeded.
            replayWindow.advance(seq)

            val nowMs = SystemClock.elapsedRealtime()
            lastValidPacketElapsedMs.set(nowMs)
            if (hasReceivedFirstPacket.compareAndSet(false, true)) {
                Log.i(TAG, "Received first authenticated S2R packet (seq=$seq, silence=$isSilence, ping=$isPing, bytes=$plainLen)")
            }

            if (isPing) {
                val rttMs = ((nowMs - sessionStartElapsedMs).toUInt() - packetTimestampMs).toInt()
                if (rttMs in 0..MAX_SANE_RTT_MS) {
                    val updated = if (!hasMeasuredRtt) {
                        rttMs.toFloat()
                    } else {
                        measuredRttMsFloat + RTT_EWMA_ALPHA * (rttMs.toFloat() - measuredRttMsFloat)
                    }
                    measuredRttMsFloat = updated
                    measuredRttMs = updated.roundToInt().coerceAtLeast(0)
                    hasMeasuredRtt = true
                    pingEchoesReceived.incrementAndGet()
                }
                // Mark the shared S2R seq as a control packet so playout skips it without PLC/loss.
                synchronized(jitterLock) {
                    if (!inSenderSilenceMode) {
                        jitterBuffer.markControlPacket(seq)
                    }
                }
                continue
            }

            if (nowMs - lastScreenCheckMs >= SCREEN_STATE_POLL_INTERVAL_MS) {
                cachedScreenInteractive = isScreenInteractive()
                lastScreenCheckMs = nowMs
            }

            if (isSilence && plainLen == 0) {
                rxSilenceKeepalives.incrementAndGet()
                synchronized(jitterLock) {
                    if (!inSenderSilenceMode) {
                        val pushRes = jitterBuffer.push(
                            seq = seq,
                            pcm = pcmShortBuf,
                            pcmOffset = 0,
                            isSilenceKeepalive = true,
                            arrivalTimeMs = nowMs,
                            packetTimestampMs = packetTimestampMs,
                            hasPacketTimestamp = true,
                            screenInteractive = cachedScreenInteractive,
                        )
                        recordPushResult(pushRes)
                    }
                }
                continue
            }

            if (plainLen != expectedPayloadBytes) {
                rxDroppedHeader.incrementAndGet()
                continue
            }

            rxAudioPackets.incrementAndGet()

            // Convert S16LE bytes -> interleaved stereo ShortArray in place and track peak.
            var sampleIdx = 0
            var byteIdx = 0
            var framePeak = 0
            while (sampleIdx < expectedSamplesPerPacket) {
                val lo = decryptBuf[byteIdx].toInt() and 0xFF
                val hi = decryptBuf[byteIdx + 1].toInt()
                val sample = ((hi shl 8) or lo).toShort()
                pcmShortBuf[sampleIdx] = sample
                val mag = abs(sample.toInt()).coerceAtMost(32_767)
                if (mag > framePeak) framePeak = mag
                sampleIdx++
                byteIdx += 2
            }
            if (framePeak > rxIntervalPeak) rxIntervalPeak = framePeak
            if (framePeak > rxPeakMax.get()) rxPeakMax.set(framePeak)
            if (nowMs - rxPeakResetMs >= 1_000L) {
                rxPeakRecent.set(rxIntervalPeak)
                rxIntervalPeak = 0
                rxPeakResetMs = nowMs
            } else if (framePeak > rxPeakRecent.get()) {
                rxPeakRecent.set(framePeak)
            }

            synchronized(jitterLock) {
                if (inSenderSilenceMode) {
                    // Sender resumed audio after SILENCE keepalive; reset ring cleanly to resumed seq.
                    jitterBuffer.reset()
                    inSenderSilenceMode = false
                }
                val pushRes = jitterBuffer.push(
                    seq = seq,
                    pcm = pcmShortBuf,
                    pcmOffset = 0,
                    isSilenceKeepalive = false,
                    arrivalTimeMs = nowMs,
                    packetTimestampMs = packetTimestampMs,
                    hasPacketTimestamp = true,
                    screenInteractive = cachedScreenInteractive,
                )
                recordPushResult(pushRes)
            }
        }
    }

    private fun runAudioOutputLoop() {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }

        var sink: AudioBridgeAudioSink = openBestSink() ?: run {
            currentStatus = ReceiverPlaybackStatus.ERROR
            publishStats(force = true)
            return
        }
        sinkRef.set(sink)
        syncRouteFromSink(sink)

        var nativeSampleRate = sink.sampleRate
        var resampler = AdaptivePcmResampler(
            inputSampleRateHz = config.sampleRate,
            outputSampleRateHz = nativeSampleRate,
        )

        val popBuf = ShortArray(expectedSamplesPerPacket)
        val extraPopBuf = ShortArray(expectedSamplesPerPacket)
        val crossfadeBuf = ShortArray(expectedSamplesPerPacket)
        var silenceOutBuf = allocateSilenceOutBuf(nativeSampleRate)
        var resampleOutBuf = allocateResampleOutBuf(nativeSampleRate)

        var sinkPaused = false
        var lastRecreateMs = 0L
        var outIntervalPeak = 0
        var outPeakResetMs = SystemClock.elapsedRealtime()
        val elapsedSecPerFrame = config.frameDurationMs.toDouble() / 1000.0

        while (running.get()) {
            // Reopen audio sink cleanly when route/sample rate changes or stream disconnects.
            if (recreateTrackRequested.compareAndSet(true, false) || sink.isDisconnected) {
                recreateTrackRequested.set(false)
                val nowRecreateMs = SystemClock.elapsedRealtime()
                if (lastRecreateMs > 0L && nowRecreateMs - lastRecreateMs < RAPID_RECREATE_GUARD_MS) {
                    if (!sleepInterruptibly(RAPID_RECREATE_BACKOFF_MS)) break
                }
                lastRecreateMs = SystemClock.elapsedRealtime()
                sinkRecreateCount.incrementAndGet()
                closeSink(sink)
                sinkRef.set(null)
                val replacement = openBestSink()
                if (replacement == null) {
                    currentStatus = ReceiverPlaybackStatus.ERROR
                    publishStats(force = true)
                    return
                }
                sink = replacement
                sinkRef.set(sink)
                syncRouteFromSink(sink)
                sinkPaused = false
                val newSampleRate = sink.sampleRate
                if (newSampleRate != nativeSampleRate) {
                    nativeSampleRate = newSampleRate
                    resampler = AdaptivePcmResampler(
                        inputSampleRateHz = config.sampleRate,
                        outputSampleRateHz = nativeSampleRate,
                    )
                    resampleOutBuf = allocateResampleOutBuf(nativeSampleRate)
                    silenceOutBuf = allocateSilenceOutBuf(nativeSampleRate)
                } else {
                    resampler.reset()
                }
            }

            // Handle local pause (headphones unplugged or transient Audio Focus loss).
            if (pausedNoisy || pausedAudioFocus) {
                if (!sinkPaused) {
                    runCatching {
                        sink.pause()
                        sink.flush()
                    }
                    sinkPaused = true
                }
                currentStatus = if (pausedNoisy) {
                    ReceiverPlaybackStatus.PAUSED_NOISY
                } else {
                    ReceiverPlaybackStatus.PAUSED_AUDIO_FOCUS
                }
                if (!sleepInterruptibly(PAUSED_POLL_MS)) break
                continue
            } else if (sinkPaused) {
                runCatching { sink.resume() }
                resampler.reset()
                sinkPaused = false
            }

            // Check 3-second no-packet Rebuffering watchdog.
            val nowMs = SystemClock.elapsedRealtime()
            val noPacketMs = nowMs - lastValidPacketElapsedMs.get()
            if (noPacketMs >= REBUFFERING_WATCHDOG_MS) {
                currentStatus = ReceiverPlaybackStatus.BUFFERING
                synchronized(jitterLock) {
                    if (!jitterBuffer.isPriming()) {
                        jitterBuffer.reset()
                        inSenderSilenceMode = false
                    }
                }
                writePcmToSink(sink, silenceOutBuf, silenceOutBuf.size)
                continue
            }

            // Pop next frame (or emit silence when sender is in SILENCE keepalive idle mode).
            var popResult: AdaptiveJitterBuffer.PopResult
            var measuredDepthMs: Int
            var targetDepthMs: Int
            var idleSilence: Boolean

            synchronized(jitterLock) {
                if (inSenderSilenceMode) {
                    idleSilence = true
                    popResult = AdaptiveJitterBuffer.PopResult.SILENCE_FRAME
                    measuredDepthMs = 0
                    targetDepthMs = jitterBuffer.effectiveTargetMs()
                } else {
                    idleSilence = false
                    popResult = jitterBuffer.pop(popBuf, 0)
                    measuredDepthMs = jitterBuffer.currentBufferDepthMs()
                    targetDepthMs = jitterBuffer.effectiveTargetMs()
                    if (popResult == AdaptiveJitterBuffer.PopResult.SILENCE_FRAME && measuredDepthMs == 0) {
                        inSenderSilenceMode = true
                    }
                }
            }

            if (idleSilence) {
                currentStatus = ReceiverPlaybackStatus.STREAMING
                writePcmToSink(sink, silenceOutBuf, silenceOutBuf.size)
                continue
            }

            currentStatus = when (popResult) {
                AdaptiveJitterBuffer.PopResult.PRIMING_SILENCE -> ReceiverPlaybackStatus.BUFFERING
                else -> ReceiverPlaybackStatus.STREAMING
            }
            when (popResult) {
                AdaptiveJitterBuffer.PopResult.AUDIO_FRAME -> popAudioFrames.incrementAndGet()
                AdaptiveJitterBuffer.PopResult.PLC_CONCEALED,
                AdaptiveJitterBuffer.PopResult.PLC_DECAY_SILENCE -> popPlcFrames.incrementAndGet()
                AdaptiveJitterBuffer.PopResult.SILENCE_FRAME -> popSilenceFrames.incrementAndGet()
                AdaptiveJitterBuffer.PopResult.PRIMING_SILENCE -> popPrimingFrames.incrementAndGet()
            }

            var frameToResample = popBuf
            var insertExtraFrame = false

            // Drive continuous PI clock-drift control only during active audio playout.
            if (popResult == AdaptiveJitterBuffer.PopResult.AUDIO_FRAME) {
                when (resampler.updateClockControl(measuredDepthMs.toDouble(), targetDepthMs.toDouble(), elapsedSecPerFrame)) {
                    AdaptivePcmResampler.DiscreteAdjustment.NONE -> Unit
                    AdaptivePcmResampler.DiscreteAdjustment.DROP_FRAME -> {
                        val droppedOk = synchronized(jitterLock) {
                            jitterBuffer.pop(extraPopBuf, 0) == AdaptiveJitterBuffer.PopResult.AUDIO_FRAME
                        }
                        if (droppedOk) {
                            resampler.crossfadeTransition(
                                prevFrame = popBuf,
                                nextFrame = extraPopBuf,
                                outPcm = crossfadeBuf,
                                totalFrames = expectedFramesPerPacket,
                            )
                            frameToResample = crossfadeBuf
                        }
                    }
                    AdaptivePcmResampler.DiscreteAdjustment.INSERT_FRAME -> {
                        insertExtraFrame = true
                    }
                }
            }

            val outFrames = resampler.process(
                inputPcm = frameToResample,
                inputFrames = expectedFramesPerPacket,
                outputPcm = resampleOutBuf,
            )
            if (outFrames > 0) {
                val outSamples = outFrames * 2
                if (ducked) {
                    applySoftwareGainInPlace(resampleOutBuf, outSamples, DUCK_GAIN)
                }
                var frameOutPeak = 0
                for (i in 0 until outSamples) {
                    val mag = abs(resampleOutBuf[i].toInt()).coerceAtMost(32_767)
                    if (mag > frameOutPeak) frameOutPeak = mag
                }
                if (frameOutPeak > outIntervalPeak) outIntervalPeak = frameOutPeak
                if (frameOutPeak > outPeakMax.get()) outPeakMax.set(frameOutPeak)
                if (nowMs - outPeakResetMs >= 1_000L) {
                    outPeakRecent.set(outIntervalPeak)
                    outIntervalPeak = 0
                    outPeakResetMs = nowMs
                } else if (frameOutPeak > outPeakRecent.get()) {
                    outPeakRecent.set(frameOutPeak)
                }
                writePcmToSink(sink, resampleOutBuf, outSamples)
            }

            if (insertExtraFrame) {
                val repeatFrames = resampler.process(
                    inputPcm = frameToResample,
                    inputFrames = expectedFramesPerPacket,
                    outputPcm = resampleOutBuf,
                )
                if (repeatFrames > 0) {
                    val repeatSamples = repeatFrames * 2
                    if (ducked) {
                        applySoftwareGainInPlace(resampleOutBuf, repeatSamples, DUCK_GAIN)
                    }
                    writePcmToSink(sink, resampleOutBuf, repeatSamples)
                }
            }
        }

        closeSink(sinkRef.getAndSet(null))
    }

    private fun openBestSink(): AudioBridgeAudioSink? {
        return try {
            lastSinkSystemSampleRate = queryNativeSampleRate()
            createBestAudioBridgeSink(appContext, audioManager, mainHandler) {
                recreateTrackRequested.set(true)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize AudioBridgeAudioSink", e)
            lastErrorMessage = "Audio sink init failed: ${e.message}"
            null
        }
    }

    private fun closeSink(sink: AudioBridgeAudioSink?) {
        if (sink == null) return
        runCatching { sink.close() }
    }

    private fun writePcmToSink(sink: AudioBridgeAudioSink, samples: ShortArray, count: Int) {
        if (count <= 0 || !running.get()) return
        sinkWriteCalls.incrementAndGet()
        val written = sink.writePcm(samples, count, 0)
        if (written < 0) {
            sinkWriteErrors.incrementAndGet()
            lastWriteErrorCode = written
            Log.w(TAG, "${sink.backendName} writePcm returned error $written; scheduling sink reopen")
            recreateTrackRequested.set(true)
        } else if (written > 0) {
            sinkSamplesWritten.addAndGet(written.toLong())
        }
    }

    private fun syncRouteFromSink(sink: AudioBridgeAudioSink) {
        activeFastTrack = sink.isLowLatency
        activeBluetoothOutput = sink.isBluetoothOutput
        val sinkRoute = sink.routeName
        if (!sinkRoute.isNullOrBlank()) {
            activeRouteName = sinkRoute
        } else {
            inspectCurrentSystemRoute()
        }
    }

    private fun recordPushResult(result: AdaptiveJitterBuffer.PushResult) {
        when (result) {
            AdaptiveJitterBuffer.PushResult.LATE_DROPPED -> rxPushLate.incrementAndGet()
            AdaptiveJitterBuffer.PushResult.DUPLICATE -> rxPushDup.incrementAndGet()
            AdaptiveJitterBuffer.PushResult.OVERFLOW_TRIMMED -> rxPushOverflow.incrementAndGet()
            AdaptiveJitterBuffer.PushResult.ACCEPTED -> Unit
        }
    }

    private fun allocateResampleOutBuf(nativeSampleRate: Int): ShortArray {
        val ratio = nativeSampleRate.toDouble() / config.sampleRate.toDouble()
        val maxFrames = (expectedFramesPerPacket * ratio).roundToInt() + 64
        return ShortArray(maxFrames * 2)
    }

    private fun allocateSilenceOutBuf(nativeSampleRate: Int): ShortArray {
        return ShortArray(max(256, (nativeSampleRate * config.frameDurationMs / 1000) * 2))
    }

    private fun queryNativeSampleRate(): Int {
        val raw = audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull()
        return raw?.takeIf { it in 8_000..192_000 } ?: AudioBridgeConstants.SAMPLE_RATE_HZ
    }

    private fun checkRebufferingWatchdog() {
        val nowMs = SystemClock.elapsedRealtime()
        if (nowMs - lastValidPacketElapsedMs.get() >= REBUFFERING_WATCHDOG_MS &&
            !pausedNoisy &&
            !pausedAudioFocus
        ) {
            currentStatus = ReceiverPlaybackStatus.BUFFERING
            publishStats(force = false)
        }
    }

    private fun inspectCurrentSystemRoute() {
        val sink = sinkRef.get()
        if (sink != null) {
            activeFastTrack = sink.isLowLatency
            activeBluetoothOutput = sink.isBluetoothOutput
            val sinkRoute = sink.routeName
            if (!sinkRoute.isNullOrBlank()) {
                activeRouteName = sinkRoute
                return
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            val routed = runCatching { audioManager.getAudioDevicesForAttributes(attrs) }.getOrNull().orEmpty()
            routed.firstOrNull()?.let {
                updateRouteInfo(it)
                return
            }
        }
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val bluetooth = outputs.firstOrNull { isBluetoothLipSyncDevice(it.type) }
        if (bluetooth != null) {
            updateRouteInfo(bluetooth)
        } else {
            val wired = outputs.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_USB_DEVICE
            }
            updateRouteInfo(wired ?: outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER })
        }
    }

    private fun updateRouteInfo(device: AudioDeviceInfo?) {
        if (device == null) return
        activeBluetoothOutput = isBluetoothLipSyncDevice(device.type)
        activeRouteName = device.productName?.toString()?.takeIf { it.isNotBlank() }
    }

    private fun publishStats(force: Boolean) {
        val depthMs: Int
        val jitterMs: Float
        val lossPct: Float
        val tgtMs: Int
        val prim: Boolean
        val silMode: Boolean
        val psmExp: Long
        synchronized(jitterLock) {
            depthMs = jitterBuffer.currentBufferDepthMs()
            jitterMs = jitterBuffer.jitterMs()
            lossPct = jitterBuffer.packetLossPct()
            tgtMs = jitterBuffer.effectiveTargetMs()
            prim = jitterBuffer.isPriming()
            silMode = inSenderSilenceMode
            psmExp = jitterBuffer.psmExpansionCount()
        }

        val sink = sinkRef.get()
        val sinkTel = sink?.telemetry() ?: AudioSinkTelemetry(
            backendName = "none",
            isLowLatency = activeFastTrack,
            sampleRate = 0,
            framesPerBurst = 0,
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
        if (sink != null) {
            activeFastTrack = sinkTel.isLowLatency
            activeBluetoothOutput = sinkTel.isBluetoothOutput
            if (!sinkTel.routeName.isNullOrBlank()) {
                activeRouteName = sinkTel.routeName
            }
        }

        val oneWayNetMs = if (hasMeasuredRtt) (measuredRttMs / 2f).roundToInt() else 3
        val sinkLatMs = sinkTel.measuredLatencyMs.coerceAtLeast(0)
        val btExtraMs = if (activeBluetoothOutput) 180 else 0
        val estimatedLatency = 10 + oneWayNetMs + depthMs + sinkLatMs + btExtraMs

        val vol = runCatching { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(-1)
        val maxVol = runCatching { audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(-1)
        val muted = runCatching { audioManager.isStreamMute(AudioManager.STREAM_MUSIC) }.getOrDefault(false)

        val diag = "rx=${rxTotalPackets.get()}(aud=${rxAudioPackets.get()},ka=${rxSilenceKeepalives.get()},dHdr=${rxDroppedHeader.get()},dRep=${rxDroppedReplay.get()},authErr=${rxAuthFailed.get()},late=${rxPushLate.get()},ovf=${rxPushOverflow.get()}) " +
            "rtt=${measuredRttMs}ms(n=${pingEchoesReceived.get()}) " +
            "rxPk=${rxPeakRecent.get()}/32767(max=${rxPeakMax.get()}) " +
            "outPk=${outPeakRecent.get()}/32767(max=${outPeakMax.get()}) " +
            "pop(aud=${popAudioFrames.get()},plc=${popPlcFrames.get()},sil=${popSilenceFrames.get()},pri=${popPrimingFrames.get()}) " +
            "jb(tgt=${tgtMs}ms,prim=${prim},silMode=${silMode},psm=${psmExp}) " +
            "sink=${sinkTel.backendName}(low=${sinkTel.isLowLatency},rate=${sinkTel.sampleRate},burst=${sinkTel.framesPerBurst},buf=${sinkTel.bufferSizeInFrames}/${sinkTel.bufferCapacityInFrames},q=${sinkTel.queuedFrames},lat=${sinkTel.measuredLatencyMs}ms,xrun=${sinkTel.xRunCount},rUr=${sinkTel.ringUnderrunCount},cb=${sinkTel.lastCallbackFrames},head=${sinkTel.headPosition},rec=${sinkRecreateCount.get()},err=${sinkWriteErrors.get()}) " +
            "vol=${vol}/${maxVol}(mute=${muted}) focus=${audioFocusResult} duck=${ducked} pNoisy=${pausedNoisy} pFocus=${pausedAudioFocus} route='${activeRouteName ?: "none"}'"

        val nowMs = SystemClock.elapsedRealtime()
        if (nowMs - lastDiagLogMs >= 3_000L) {
            lastDiagLogMs = nowMs
            Log.i(TAG, "DIAG $diag")
        }

        val snapshot = AudioBridgeReceiverStats(
            status = currentStatus,
            packetLossPct = lossPct,
            jitterMs = jitterMs,
            bufferDepthMs = depthMs,
            estimatedLatencyMs = estimatedLatency,
            isFastTrack = activeFastTrack,
            isBluetoothOutput = activeBluetoothOutput,
            activeRouteName = activeRouteName,
            lastError = lastErrorMessage,
            diagnostics = diag,
        )
        if (force || _stats.value != snapshot) {
            _stats.value = snapshot
            onStatsChanged(snapshot)
        }
    }

    private fun isScreenInteractive(): Boolean =
        runCatching { powerManager.isInteractive }.getOrDefault(true)

    private fun sleepInterruptibly(millis: Long): Boolean {
        return try {
            Thread.sleep(millis)
            true
        } catch (_: InterruptedException) {
            false
        }
    }

    private fun joinQuietly(thread: Thread?) {
        if (thread == null) return
        runCatching { thread.join(1_500L) }
    }

    companion object {
        private const val TAG = "AudioBridgePlaybackEng"
        private const val CIPHER_TRANSFORMATION = "ChaCha20-Poly1305"
        private const val AEAD_NONCE_LEN = 12
        private const val DSCP_WMM_EF = 0xB8
        private const val MAX_UDP_PACKET_BYTES = 2048
        private const val SOCKET_RCV_BUF_BYTES = 64 * 1024
        private const val SOCKET_SO_TIMEOUT_MS = 200
        private const val REBUFFERING_WATCHDOG_MS = 3_000L
        private const val STATS_PUBLISH_INTERVAL_MS = 250L
        private const val PAUSED_POLL_MS = 25L
        private const val AUTH_FAIL_LOG_INTERVAL_MS = 5_000L
        private const val INITIAL_READY_PROBE_RETRIES = 30
        private const val INITIAL_READY_PROBE_INTERVAL_MS = 150L
        private const val RTT_PING_INTERVAL_MS = 1_000L
        private const val RTT_EWMA_ALPHA = 0.25f
        private const val MAX_SANE_RTT_MS = 5_000
        private const val SCREEN_STATE_POLL_INTERVAL_MS = 250L
        private const val RAPID_RECREATE_GUARD_MS = 250L
        private const val RAPID_RECREATE_BACKOFF_MS = 100L
        private const val UPLINK_KEEP_AWAKE_INTERVAL_MS = 35L
        private const val KEEP_AWAKE_IDLE_POLL_MS = 150L
        private const val DUCK_GAIN = 0.25f
        private const val MAX_SAFE_SEQ: UInt = 0xFFFF_FFFEu

        // API 31+/33+ BLE Audio device type constants by numeric value (safe on minSdk 28).
        private const val TYPE_BLE_HEADSET = 26
        private const val TYPE_BLE_SPEAKER = 27
        private const val TYPE_BLE_BROADCAST = 30

        private val EMPTY_BYTES = ByteArray(0)

        internal fun isBluetoothLipSyncDevice(deviceType: Int): Boolean = when (deviceType) {
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_HEARING_AID,
            TYPE_BLE_HEADSET,
            TYPE_BLE_SPEAKER,
            TYPE_BLE_BROADCAST,
            -> true
            else -> false
        }

        private fun applySoftwareGainInPlace(samples: ShortArray, count: Int, gain: Float) {
            for (i in 0 until count) {
                val scaled = (samples[i] * gain).roundToInt()
                samples[i] = when {
                    scaled > Short.MAX_VALUE -> Short.MAX_VALUE
                    scaled < Short.MIN_VALUE -> Short.MIN_VALUE
                    else -> scaled.toShort()
                }
            }
        }

        private fun fillNonce(out: ByteArray, sessionId: UInt, direction: Byte, seq: UInt) {
            writeU32BE(out, 0, sessionId)
            out[4] = direction
            out[5] = 0
            out[6] = 0
            out[7] = 0
            writeU32BE(out, 8, seq)
        }

        private fun writeU32BE(buf: ByteArray, offset: Int, value: UInt) {
            buf[offset] = ((value shr 24) and 0xFFu).toByte()
            buf[offset + 1] = ((value shr 16) and 0xFFu).toByte()
            buf[offset + 2] = ((value shr 8) and 0xFFu).toByte()
            buf[offset + 3] = (value and 0xFFu).toByte()
        }

        private fun readU32BE(buf: ByteArray, offset: Int): UInt {
            return ((buf[offset].toUInt() and 0xFFu) shl 24) or
                ((buf[offset + 1].toUInt() and 0xFFu) shl 16) or
                ((buf[offset + 2].toUInt() and 0xFFu) shl 8) or
                (buf[offset + 3].toUInt() and 0xFFu)
        }
    }
}
