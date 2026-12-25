package org.spotube.spotube.core.server

import co.touchlab.kermit.Logger
import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import io.ktor.server.cio.CIO
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.spotube.plugin_interfaces.plugin_apis.audio.AudioSource
import org.spotube.plugin_interfaces.plugin_apis.audio.AudioStream
import org.spotube.plugin_interfaces.plugin_apis.audio.StreamProtocol
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.paths.Paths
import org.spotube.spotube.modules.settings.UserSettings
import uniffi.compose_app.RustAudioEngine
import java.net.InetSocketAddress
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The proxy in front of [streams] (track id to upstream URL and protocol), as players see it. */
internal class ProxyHarness(
    streams: Map<String, Pair<String, StreamProtocol>>,
    port: Int = 0,
    /** Turns on the music cache, kept in this folder. */
    cacheFolder: String? = null) : AutoCloseable {
    private val scope = CoroutineScope(Dispatchers.IO)
    private val client = HttpClient(OkHttp) { install(HttpTimeout) }
    private var boundPort = 0
    private val settings = FakeUserSettingsSource(UserSettings(cacheFolder = cacheFolder))
    val cacheManager = CacheManager(Paths(), settings)

    private fun track(id: String) = MetadataTrack(
        id = id, title = id, durationMs = 4_000, trackNumber = 1, discNumber = 1, artists = emptyList(),
        album = null, thumbnails = null, explicit = false, popularity = 0, isrcCode = null, externalUri = null)

    private val server = run {
        val queue = FakeStreamingAudioPlayerQueue().apply {
            // As the app queues them: the protocol isn't known yet.
            setQueue(streams.keys.map { QueueEntry.StreamingTrack(track(it), url = "") })
        }
        val api = FakeAudioAPI(onGetStreamsByTrack = { track ->
            val (url, protocol) = streams.getValue(track.id)
            listOf(AudioSource.Streamed(
                id = track.id, title = track.title, artist = "", album = null, thumbnails = emptyList(),
                externalUri = null, confidence = 1f,
                streams = listOf(AudioStream.Lossy(
                    url = url, codec = "aac", container = "mp4", protocol = protocol, bitrate = 128_000))))
        })
        val repository = StreamingUrlRepository(
            FakeAudioPluginSource(FakeAudioPluginService("test", api)), queue, FakeTrackSourceRepository(), settings)
        val proxy = StreamProxy(
            httpClient = client, streamingUrlRepository = repository, cacheManager = cacheManager,
            audioPlayerQueue = queue, isCachingEnabled = { cacheFolder != null }, activePort = { boundPort }, scope = scope)
        embeddedServer(CIO, host = "127.0.0.1", port = port) { routing { streamProxyRoutes(proxy) } }.start()
    }

    init {
        boundPort = runBlocking { server.engine.resolvedConnectors().first().port }
    }

    val baseUrl get() = "http://127.0.0.1:$boundPort"

    override fun close() {
        server.stop(0, 0)
        client.close()
        scope.cancel()
    }
}

/** DASH from the upstream host through the real proxy to the real desktop engine. */
class ManifestPlaybackTest {
    @BeforeTest
    fun setup() {
        runCatching { stopKoin() }
        startKoin { modules(module { factory { (tag: String?) -> Logger.withTag(tag ?: "test") } }) }
    }

    @AfterTest
    fun teardown() = stopKoin()

    /** Four seconds of silence-free 8 kHz mono WAV: a 44-byte header, then 16 000 bytes per second. */
    private fun wav(): ByteArray = ByteBuffer.allocate(44 + 64_000).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()); putInt(36 + 64_000); put("WAVEfmt ".toByteArray())
        putInt(16); putShort(1); putShort(1); putInt(8_000); putInt(16_000); putShort(2); putShort(16)
        put("data".toByteArray()); putInt(64_000)
        repeat(32_000) { putShort(((it % 40) * 100).toShort()) }
    }.array()

    /** Serves one-second segments; the signed query must arrive exactly as the manifest has it. */
    private fun upstream(): HttpServer {
        val audio = wav()
        val files = mapOf(
            "/v/audio/init" to audio.copyOfRange(0, 44),
        ) + (1..4).associate { "/v/audio/s$it" to audio.copyOfRange(44 + (it - 1) * 16_000, 44 + it * 16_000) }
        val template = """timescale="1" duration="1" initialization="init?sig=a%2Fb&amp;k=1" media="s${'$'}Number${'$'}?sig=a%2Fb&amp;k=1""""
        val mpd = """<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT4S"><Period>
            <AdaptationSet mimeType="audio/wav"><SegmentTemplate $template/><Representation id="1" bandwidth="1">
            <BaseURL>../audio/</BaseURL></Representation></AdaptationSet></Period></MPD>"""
        return HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                val uri = exchange.requestURI
                val (status, body) = when {
                    uri.path == "/start.mpd" -> {
                        exchange.responseHeaders.add("Location", "/v/manifests/m.mpd")
                        302 to ByteArray(0)
                    }
                    uri.path == "/v/manifests/m.mpd" -> 200 to mpd.toByteArray()
                    uri.rawQuery == "sig=a%2Fb&k=1" && uri.path in files -> 200 to files.getValue(uri.path)
                    else -> 404 to ByteArray(0)
                }
                exchange.sendResponseHeaders(status, if (body.isEmpty()) -1 else body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            start()
        }
    }

    @Test
    fun `dash plays and seeks through the proxy although the queue says progressive`() {
        val upstream = upstream()
        val url = "http://127.0.0.1:${upstream.address.port}/start.mpd"
        ProxyHarness(mapOf("t1" to (url to StreamProtocol.DASH))).use { proxy ->
            assertEquals("DASH", URI("${proxy.baseUrl}/protocol/t1").toURL().readText())
            val engine = RustAudioEngine()
            try {
                engine.setVolume(0f)
                engine.load("${proxy.baseUrl}/stream/t1", "PROGRESSIVE", 2_500, true)
                var last = engine.snapshot()
                var first: Long? = null
                val deadline = System.currentTimeMillis() + 8_000
                while (!last.completed && last.error == null && System.currentTimeMillis() < deadline) {
                    Thread.sleep(20)
                    last = engine.snapshot()
                    if (first == null && last.playing && last.positionMs > 2_500) first = last.positionMs
                }
                assertNull(last.error)
                assertTrue(last.completed, "stopped at $last")
                assertEquals(4_000, last.durationMs)
                assertTrue(first != null && first < 3_000, "started at $first")
                assertTrue(last.positionMs in 3_900..4_100, "ended at $last")
            } finally {
                engine.destroy()
                upstream.stop(0)
            }
        }
    }

    @Test
    fun `a failed manifest whose track now resolves to a plain file redirects there`() {
        val id = "a b?c#d/e"
        val path = "a%20b%3Fc%23d%2Fe"
        val audio = wav()
        val streams = mutableMapOf<String, Pair<String, StreamProtocol>>()
        val upstream = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            val base = "http://127.0.0.1:${address.port}"
            streams[id] = "$base/expired.mpd" to StreamProtocol.DASH
            createContext("/expired.mpd") { exchange ->
                streams[id] = "$base/a.wav" to StreamProtocol.PROGRESSIVE
                exchange.sendResponseHeaders(403, -1)
                exchange.close()
            }
            createContext("/a.wav") { exchange ->
                exchange.sendResponseHeaders(200, audio.size.toLong())
                exchange.responseBody.use { it.write(audio) }
            }
            start()
        }
        ProxyHarness(streams).use { proxy ->
            // Both redirects (stream to manifest, manifest to stream) must keep the id intact.
            assertEquals(audio.size, URI("${proxy.baseUrl}/stream/$path").toURL().readBytes().size)
        }
        upstream.stop(0)
    }

    @Test
    fun `a track id with xml and template characters plays`() {
        // Root-relative and single-quoted: the proxy url, and so the id, lands in the template itself.
        val audio = wav()
        val upstream = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                val body = when (val name = exchange.requestURI.path.removePrefix("/")) {
                    "m.mpd" -> """<MPD mediaPresentationDuration="PT4S"><Period><AdaptationSet mimeType="audio/wav">
                        <SegmentTemplate duration="1" initialization='/init' media='/s${'$'}Number${'$'}'/><Representation id="1"/>
                        </AdaptationSet></Period></MPD>""".toByteArray()
                    "init" -> audio.copyOfRange(0, 44)
                    else -> name.last().digitToInt().let { audio.copyOfRange(44 + (it - 1) * 16_000, 44 + it * 16_000) }
                }
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            start()
        }
        val id = "x+y&z='1'\$2"
        ProxyHarness(mapOf(id to ("http://127.0.0.1:${upstream.address.port}/m.mpd" to StreamProtocol.DASH))).use { proxy ->
            val engine = RustAudioEngine()
            try {
                engine.setVolume(0f)
                engine.load("${proxy.baseUrl}/stream/${encodeTrackId(id)}", "PROGRESSIVE", 0, true)
                val end = System.currentTimeMillis() + 5_000
                while (engine.snapshot().positionMs < 300 && System.currentTimeMillis() < end) Thread.sleep(20)
                assertTrue(engine.snapshot().positionMs >= 300, "did not play: ${engine.snapshot()}")
            } finally {
                engine.destroy()
            }
        }
        upstream.stop(0)
    }

    @Test
    fun `a manifest url of a track that became a plain file still plays`() {
        val upstream = upstream()
        ProxyHarness(mapOf("t1" to ("http://127.0.0.1:${upstream.address.port}/v/audio/s1?sig=a%2Fb&k=1" to StreamProtocol.PROGRESSIVE)))
            .use { proxy ->
                assertEquals(16_000, URI("${proxy.baseUrl}/manifest/t1").toURL().readBytes().size)
            }
        upstream.stop(0)
    }
}
