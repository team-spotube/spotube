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

package org.spotube.spotube.core.audioplayer

import co.touchlab.kermit.Logger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.spotube.spotube.core.audioplayer.crossfade.CrossfadeService
import org.spotube.spotube.modules.settings.UserSettings
import org.spotube.spotube.modules.settings.UserSettingsSource
import java.io.File
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.time.Duration.Companion.seconds

/**
 * PulseAudio restores a new stream's volume from the last VLC stream unless libVLC set one while no
 * stream existed; a streamed next track (opening a second or two after the jump) used to come up at
 * the tail's ~90 % and spike before the fade-in caught it. Reads the real sink-input volumes with
 * `pactl`, with silent audio at full volume. Opt-in: CROSSFADE_PULSE_TEST=1 (needs PulseAudio/PipeWire).
 */
class CrossfadePulseVolumeTest {
    private fun wav(file: File, seconds: Int, hz: Double, rate: Int) {
        val n = rate * seconds
        val data = java.io.ByteArrayOutputStream()
        for (i in 0 until n) { val v = 0; data.write(v and 0xff); data.write((v shr 8) and 0xff) }
        val pcm = data.toByteArray(); val out = java.io.DataOutputStream(file.outputStream())
        fun le32(x: Int) { out.write(x and 0xff); out.write((x shr 8) and 0xff); out.write((x shr 16) and 0xff); out.write((x shr 24) and 0xff) }
        fun le16(x: Int) { out.write(x and 0xff); out.write((x shr 8) and 0xff) }
        out.writeBytes("RIFF"); le32(36 + pcm.size); out.writeBytes("WAVEfmt "); le32(16); le16(1); le16(1)
        le32(rate); le32(rate * 2); le16(2); le16(16); out.writeBytes("data"); le32(pcm.size); out.write(pcm); out.close()
    }

    @Test
    fun aStreamedNextTrackOpensSilent() { runBlocking {
        if (System.getenv("CROSSFADE_PULSE_TEST") == null) return@runBlocking
        runCatching { stopKoin() }
        startKoin { modules(module { factory { (tag: String?) -> Logger.withTag(tag ?: "test") } }) }
        val dir = File(System.getProperty("java.io.tmpdir"), "spotube-crossfade-test").apply { mkdirs() }
        // Different sample rates force libVLC to rebuild its audio output for B.
        val a = File(dir, "pulse-a.wav").also { wav(it, 20, 440.0, 44100) }
        val b = File(dir, "pulse-b.wav").also { wav(it, 20, 660.0, 48000) }
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/b") { ex ->
            val range = ex.requestHeaders.getFirst("Range")
            val bytes = b.readBytes()
            val from = range?.removePrefix("bytes=")?.substringBefore('-')?.toInt() ?: 0
            if (from == 0) Thread.sleep(2000)
            ex.responseHeaders.add("Content-Type", "audio/wav"); ex.responseHeaders.add("Accept-Ranges", "bytes")
            if (range != null) { ex.responseHeaders.add("Content-Range", "bytes $from-${bytes.size - 1}/${bytes.size}"); ex.sendResponseHeaders(206, (bytes.size - from).toLong()) }
            else ex.sendResponseHeaders(200, bytes.size.toLong())
            runCatching { ex.responseBody.use { it.write(bytes, from, bytes.size - from) } }
        }
        server.executor = java.util.concurrent.Executors.newCachedThreadPool(); server.start()
        val bUrl = "http://127.0.0.1:${server.address.port}/b"
        val player = AudioPlayer(Any())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        CrossfadeService(player, object : UserSettingsSource {
            override val userSettings: StateFlow<UserSettings> = MutableStateFlow(UserSettings(crossfadeSeconds = 4))
        }, MutableStateFlow(false), scope = scope)
        player.setVolume(1f)
        player.load(listOf(MediaItem("A", "", "", 20.seconds, "", a.absolutePath), MediaItem("B", "", "", 20.seconds, "", bUrl)), autoPlay = true, startPosition = 0)
        val pid = ProcessHandle.current().pid().toString()
        // Sink inputs of this process: index -> first volume (%) seen.
        val firstVolume = mutableMapOf<Long, Int>()
        val seenBeforeJump = mutableSetOf<Long>()
        val t0 = System.currentTimeMillis()
        while (System.currentTimeMillis() - t0 < 20_000) {
            delay(30)
            val json = ProcessBuilder("pactl", "-f", "json", "list", "sink-inputs").start().inputStream.bufferedReader().readText()
            val inputs = Json.parseToJsonElement(json).jsonArray.map { it.jsonObject }
                .filter { it["properties"]?.jsonObject?.get("application.process.id")?.jsonPrimitive?.content == pid }
            for (input in inputs) {
                val index = input["index"]!!.jsonPrimitive.long
                val percent = input["volume"]!!.jsonObject.values.first().jsonObject["value_percent"]!!.jsonPrimitive.content.trimEnd('%').toInt()
                if (player.currentMediaItemFlow.value?.title != "B") seenBeforeJump += index
                firstVolume.getOrPut(index) { percent }
            }
        }
        scope.cancel(); player.dispose(); server.stop(0); runCatching { stopKoin() }
        val opened = firstVolume.filterKeys { it !in seenBeforeJump }
        assertTrue(opened.isNotEmpty(), "B never opened an audio stream")
        opened.forEach { (index, percent) -> assertTrue(percent <= 5, "stream $index opened at $percent % during the fade") }
    } }
}
