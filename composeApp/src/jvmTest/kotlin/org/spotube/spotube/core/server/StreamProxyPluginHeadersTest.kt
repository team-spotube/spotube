package org.spotube.spotube.core.server

import co.touchlab.kermit.Logger
import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Plugin-supplied headers reach every upstream request of a proxied DASH stream. */
class StreamProxyPluginHeadersTest {
    @BeforeTest
    fun setup() {
        runCatching { stopKoin() }
        startKoin {
            modules(
                module {
                    factory { (tag: String?) -> Logger.withTag(tag ?: "test") }
                },
            )
        }
    }

    @AfterTest
    fun teardown() = stopKoin()

    private class HeadersProxyHarness(
        streams: Map<String, Pair<String, StreamProtocol>>,
        streamHeaders: Map<String, Map<String, String>>,
    ) : AutoCloseable {
        private val scope = CoroutineScope(Dispatchers.IO)
        private val client = HttpClient(OkHttp) { install(HttpTimeout) }
        private var boundPort = 0

        private fun track(id: String) =
            MetadataTrack(
                id = id,
                title = id,
                durationMs = 4_000,
                trackNumber = 1,
                discNumber = 1,
                artists = emptyList(),
                album = null,
                thumbnails = null,
                explicit = false,
                popularity = 0,
                isrcCode = null,
                externalUri = null,
            )

        private val server =
            run {
                val queue =
                    FakeStreamingAudioPlayerQueue().apply {
                        setQueue(streams.keys.map { QueueEntry.StreamingTrack(track(it), url = "") })
                    }
                val api =
                    FakeAudioAPI(
                        onGetStreamsByTrack = { track ->
                            val (url, protocol) = streams.getValue(track.id)
                            listOf(
                                AudioSource.Streamed(
                                    id = track.id,
                                    title = track.title,
                                    artist = "",
                                    album = null,
                                    thumbnails = emptyList(),
                                    externalUri = null,
                                    confidence = 1f,
                                    streams =
                                        listOf(
                                            AudioStream.Lossy(
                                                url = url,
                                                codec = "aac",
                                                container = "mp4",
                                                protocol = protocol,
                                                bitrate = 128_000,
                                                headers = streamHeaders[track.id].orEmpty(),
                                            ),
                                        ),
                                ),
                            )
                        },
                    )
                val settings = FakeUserSettingsSource(UserSettings())
                val repository =
                    StreamingUrlRepository(
                        pluginManager = FakeAudioPluginSource(FakeAudioPluginService("test", api)),
                        audioPlayerQueue = queue,
                        matchedTracksRepository = FakeTrackSourceRepository(),
                        settingsRepository = settings,
                    )
                val proxy =
                    StreamProxy(
                        httpClient = client,
                        streamingUrlRepository = repository,
                        cacheManager = CacheManager(Paths(), settings),
                        audioPlayerQueue = queue,
                        isCachingEnabled = { false },
                        activePort = { boundPort },
                        scope = scope,
                    )
                embeddedServer(CIO, host = "127.0.0.1", port = 0) {
                    routing { streamProxyRoutes(proxy) }
                }.start()
            }

        init {
            boundPort =
                runBlocking {
                    server.engine
                        .resolvedConnectors()
                        .first()
                        .port
                }
        }

        val baseUrl: String get() = "http://127.0.0.1:$boundPort"

        override fun close() {
            server.stop(0, 0)
            client.close()
            scope.cancel()
        }
    }

    /** Four seconds of silence-free 8 kHz mono WAV, in one-second DASH segments. */
    private fun wav(): ByteArray =
        ByteBuffer
            .allocate(44 + 64_000)
            .order(ByteOrder.LITTLE_ENDIAN)
            .apply {
                put("RIFF".toByteArray())
                putInt(36 + 64_000)
                put("WAVEfmt ".toByteArray())
                putInt(16)
                putShort(1)
                putShort(1)
                putInt(8_000)
                putInt(16_000)
                putShort(2)
                putShort(16)
                put("data".toByteArray())
                putInt(64_000)
                repeat(32_000) { putShort(((it % 40) * 100).toShort()) }
            }.array()

    private fun upstream(requiredHeaders: Map<String, String>): HttpServer {
        val audio = wav()
        val files =
            mapOf(
                "/v/audio/init" to audio.copyOfRange(0, 44),
            ) + (1..4).associate { "/v/audio/s$it" to audio.copyOfRange(44 + (it - 1) * 16_000, 44 + it * 16_000) }
        val template =
            """timescale="1" duration="1" initialization="init?sig=a%2Fb&amp;k=1" media="s${'$'}Number${'$'}?sig=a%2Fb&amp;k=1""""
        val mpd =
            """<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT4S"><Period>
            <AdaptationSet mimeType="audio/wav"><SegmentTemplate $template/><Representation id="1" bandwidth="1">
            <BaseURL>../audio/</BaseURL></Representation></AdaptationSet></Period></MPD>"""
        return HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                val uri = exchange.requestURI
                val headersOk = requiredHeaders.all { (name, value) -> exchange.requestHeaders.getFirst(name) == value }
                val (status, body) =
                    if (!headersOk) {
                        403 to ByteArray(0)
                    } else {
                        when {
                            uri.path == "/start.mpd" -> {
                                exchange.responseHeaders.add("Location", "/v/manifests/m.mpd")
                                302 to ByteArray(0)
                            }

                            uri.path == "/v/manifests/m.mpd" -> {
                                200 to mpd.toByteArray()
                            }

                            uri.rawQuery == "sig=a%2Fb&k=1" && uri.path in files -> {
                                200 to files.getValue(uri.path)
                            }

                            else -> {
                                404 to ByteArray(0)
                            }
                        }
                    }
                exchange.sendResponseHeaders(status, if (body.isEmpty()) -1 else body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            start()
        }
    }

    @Test
    fun `plugin headers are sent for dash manifests and their segments`() {
        val headers =
            mapOf(
                "Referer" to "https://www.bilibili.com/",
                "User-Agent" to "Spotube-Bilibili-Test/1.0",
            )
        val upstream = upstream(headers)
        val url = "http://127.0.0.1:${upstream.address.port}/start.mpd"
        HeadersProxyHarness(
            streams = mapOf("t1" to (url to StreamProtocol.DASH)),
            streamHeaders = mapOf("t1" to headers),
        ).use { proxy ->
            val engine = RustAudioEngine()
            try {
                engine.setVolume(0f)
                engine.load("${proxy.baseUrl}/stream/t1", "PROGRESSIVE", 0, true)
                var last = engine.snapshot()
                val deadline = System.currentTimeMillis() + 8_000
                while (!last.completed && last.error == null && System.currentTimeMillis() < deadline) {
                    Thread.sleep(20)
                    last = engine.snapshot()
                }
                assertNull(last.error)
                assertTrue(last.completed, "manifest or a segment was refused without the plugin headers: $last")
            } finally {
                engine.destroy()
                upstream.stop(0)
            }
        }
    }
}
