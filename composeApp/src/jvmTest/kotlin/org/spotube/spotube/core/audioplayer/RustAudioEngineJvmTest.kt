package org.spotube.spotube.core.audioplayer

import co.touchlab.kermit.Logger
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.spotube.plugin_interfaces.plugin_apis.audio.StreamProtocol
import uniffi.compose_app.RustAudioEngine
import java.io.File
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Exercises the desktop Rust audio engine through its generated UniFFI bindings. */
class RustAudioEngineJvmTest {
    private fun wavBytes(
        seconds: Int,
        hz: Double,
        sampleRate: Int = 44_100,
    ): ByteArray {
        val frames = sampleRate * seconds
        val data = ByteBuffer.allocate(44 + frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        data.put("RIFF".toByteArray())
        data.putInt(36 + frames * 4)
        data.put("WAVEfmt ".toByteArray())
        data.putInt(16)
        data.putShort(1)
        data.putShort(2)
        data.putInt(sampleRate)
        data.putInt(sampleRate * 4)
        data.putShort(4)
        data.putShort(16)
        data.put("data".toByteArray())
        data.putInt(frames * 4)
        val amp = Short.MAX_VALUE * 0.25
        for (i in 0 until frames) {
            val v = (Math.sin(2.0 * Math.PI * hz * i / sampleRate) * amp).toInt().toShort()
            data.putShort(v)
            data.putShort(v)
        }
        return data.array()
    }

    private fun writeWav(
        file: File,
        seconds: Int,
        hz: Double,
    ) {
        file.writeBytes(wavBytes(seconds, hz))
    }

    @Test
    fun playsWavFromStartToCompletion() {
        val file = File.createTempFile("spotube-engine-", ".wav")
        try {
            writeWav(file, seconds = 1, hz = 440.0)
            val engine = RustAudioEngine()
            try {
                engine.setVolume(0f)
                val devices = engine.outputDevices()
                println("Audio output devices: ${devices.map { it.name }}")
                engine.load(file.absolutePath, "PROGRESSIVE", 0L, true)
                val start = TimeSource.Monotonic.markNow()
                var completed = false
                var maxPosition = 0L
                while (start.elapsedNow() < 5.seconds) {
                    val snap = engine.snapshot()
                    maxPosition = maxOf(maxPosition, snap.positionMs)
                    if (snap.completed) {
                        completed = true
                        break
                    }
                    Thread.sleep(25)
                }
                assertTrue(completed, "Engine did not complete 1s WAV (last position $maxPosition ms)")
                assertTrue(maxPosition in 800..1500, "Unexpected final position $maxPosition ms")

                // Tail deck can start at an offset and report progress, then release cleanly.
                engine.tailStart(file.absolutePath, "PROGRESSIVE", 500L, 1f, 1f)
                Thread.sleep(150)
                assertTrue(engine.tailIsPlaying(), "Tail deck should be playing")
                assertTrue(engine.tailPositionMs() >= 500, "Tail position should start at 500 ms")
                engine.tailRelease()
                assertTrue(engine.tailIsFinished(), "Released tail should be finished")
                assertFalse(engine.tailIsPlaying())
            } finally {
                engine.destroy()
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun audioPlayerWrapperPlaysAndPauses() =
        runBlocking {
            runCatching { stopKoin() }
            startKoin {
                modules(module { factory { (tag: String?) -> Logger.withTag(tag ?: "test") } })
            }
            val file = File.createTempFile("spotube-player-", ".wav")
            val player = AudioPlayer(Any())
            try {
                writeWav(file, seconds = 2, hz = 440.0)
                player.setVolume(0f)
                val item =
                    MediaItem(
                        title = "Test",
                        artist = "Artist",
                        album = "Album",
                        duration = 2.seconds,
                        coverURL = "",
                        url = file.absolutePath,
                        protocol = StreamProtocol.PROGRESSIVE,
                    )
                val states = mutableListOf<PlayerState>()
                player.load(listOf(item), autoPlay = true, startPosition = 0)

                val deadline = System.currentTimeMillis() + 3000
                while (System.currentTimeMillis() < deadline) {
                    val state = player.playerStateFlow.value
                    if (states.lastOrNull() != state) states.add(state)
                    if (state == PlayerState.PLAYING && player.positionFlow.value > 200.milliseconds) break
                    delay(25)
                }
                println("Player states: $states")
                assertTrue(PlayerState.PLAYING in states, "Expected PLAYING, saw $states")
                assertEquals(PlayerState.PLAYING, player.playerStateFlow.value, "Expected PLAYING, saw $states")
                assertTrue(player.positionFlow.value > 200.milliseconds, "Position did not advance: ${player.positionFlow.value}")

                player.pause()
                delay(350)
                assertEquals(PlayerState.PAUSED, player.playerStateFlow.value)
                val pausedAt = player.positionFlow.value
                delay(300)
                assertEquals(pausedAt, player.positionFlow.value, "Position moved while paused")

                player.seekTo(1000.milliseconds)
                player.play()
                delay(500)
                assertEquals(PlayerState.PLAYING, player.playerStateFlow.value)
                assertTrue(player.positionFlow.value >= 900.milliseconds, "Seek did not work: ${player.positionFlow.value}")

                player.load(listOf(item), autoPlay = false, startPosition = 0, startAt = 1000.milliseconds)
                delay(500)
                assertEquals(1000.milliseconds, player.positionFlow.value, "Paused load lost its start")
                player.play()
                delay(500)
                assertEquals(PlayerState.PLAYING, player.playerStateFlow.value)
                assertTrue(player.positionFlow.value >= 1000.milliseconds, "Load ignored its start: ${player.positionFlow.value}")
            } finally {
                player.dispose()
                runCatching { stopKoin() }
                file.delete()
            }
        }

    @Test
    fun streamsWavOverHttp() =
        runBlocking {
            val wav = wavBytes(seconds = 1, hz = 440.0)
            val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            var ranged = false
            server.createContext("/stream/1") { exchange ->
                val range = exchange.requestHeaders.getFirst("Range")
                if (range != null && range.startsWith("bytes=")) {
                    ranged = true
                    val start = range.removePrefix("bytes=").substringBefore('-').toIntOrNull() ?: 0
                    val end = wav.size - 1
                    exchange.responseHeaders.add("Content-Range", "bytes $start-$end/${wav.size}")
                    exchange.responseHeaders.add("Accept-Ranges", "bytes")
                    exchange.responseHeaders.add("Content-Length", "${wav.size - start}")
                    exchange.sendResponseHeaders(206, (wav.size - start).toLong())
                    exchange.responseBody.use { it.write(wav, start, wav.size - start) }
                } else {
                    exchange.responseHeaders.add("Content-Length", "${wav.size}")
                    exchange.sendResponseHeaders(200, wav.size.toLong())
                    exchange.responseBody.use { it.write(wav) }
                }
            }
            server.start()
            val engine = RustAudioEngine()
            try {
                engine.setVolume(0f)
                val port = server.address.port
                engine.load("http://127.0.0.1:$port/stream/1", "PROGRESSIVE", 0L, true)
                val start = TimeSource.Monotonic.markNow()
                var snap = engine.snapshot()
                while (!snap.completed && start.elapsedNow() < 6.seconds) {
                    Thread.sleep(25)
                    snap = engine.snapshot()
                }
                assertTrue(ranged, "Engine should request the stream with a Range header")
                assertTrue(snap.completed, "HTTP stream did not complete (pos=${snap.positionMs}, err=${snap.error})")
                assertTrue(snap.error == null, "Unexpected error: ${snap.error}")

                // A ranged seek on a fresh load should also work.
                engine.load("http://127.0.0.1:$port/stream/1", "PROGRESSIVE", 0L, true)
                Thread.sleep(100)
                engine.seekMs(500L)
                val seekDeadline = TimeSource.Monotonic.markNow()
                var seekPosition = 0L
                while (seekDeadline.elapsedNow() < 2.seconds) {
                    val s = engine.snapshot()
                    seekPosition = s.positionMs
                    if (s.completed || seekPosition > 600) break
                    Thread.sleep(25)
                }
                assertTrue(seekPosition >= 500, "Seek over HTTP failed, position=$seekPosition")
            } finally {
                engine.destroy()
                server.stop(0)
            }
        }
}
