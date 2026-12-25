package org.spotube.spotube.core.server

import co.touchlab.kermit.Logger
import com.sun.net.httpserver.HttpServer
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.spotube.plugin_interfaces.plugin_apis.audio.StreamProtocol
import java.io.File
import java.net.InetSocketAddress
import java.net.URI
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** What the proxy downloads and stores while a "player" (this test) reads segmented tracks from it. */
class SegmentCacheTest {
    private val requests = CopyOnWriteArrayList<String>()
    private val folder: File = createTempDirectory("spotube-segments").toFile()
    private lateinit var upstream: HttpServer
    private lateinit var proxy: ProxyHarness

    private fun box(type: String, vararg content: ByteArray): ByteArray {
        val size = 8 + content.sumOf { it.size }
        return ByteBuffer.allocate(size).putInt(size).put(type.toByteArray()).apply { content.forEach(::put) }.array()
    }
    private fun ints(vararg values: Int): ByteArray =
        ByteBuffer.allocate(values.size * 4).apply { values.forEach(::putInt) }.array()

    private val init = box("ftyp", ints(1, 2)) + box("moov", box("trak",
        box("tkhd", ints(0, 0, 0, 1)), box("mdia", box("mdhd", ints(0, 0, 0, 50)))))
    private fun fragment(time: Int, number: Int) =
        box("moof", box("traf", box("tfhd", ints(0, 1)), box("tfdt", ints(0, time)))) + box("mdat", ByteArray(50) { number.toByte() })
    private fun segment(number: Int) = box("styp", ints(1)) + box("sidx", ByteArray(32)) + fragment(9_000 + number * 100, number)
    private val whole = ByteArray(300_000) { (it / 1000).toByte() }

    @BeforeTest
    fun setup() {
        runCatching { stopKoin() }
        startKoin { modules(module { factory { (tag: String?) -> Logger.withTag(tag ?: "test") } }) }
        fun mpd(body: String) = """<MPD mediaPresentationDuration="PT8S"><Period><AdaptationSet mimeType="audio/mp4">
            <Representation id="1">$body</Representation></AdaptationSet></Period></MPD>""".toByteArray()
        upstream = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                val name = exchange.requestURI.path.removePrefix("/")
                val range = exchange.requestHeaders.getFirst("Range")
                if (!name.endsWith(".mpd")) requests += name + range?.let { " ${it.removePrefix("bytes=")}" }.orEmpty()
                val body = when {
                    name == "whole.mpd" -> mpd("<BaseURL>whole</BaseURL>")
                    name.endsWith(".mpd") -> mpd("""<BaseURL>${name.first()}/</BaseURL>
                        <SegmentTemplate duration="2" initialization="init" media="s${'$'}Number${'$'}"/>""")
                    name == "whole" -> whole
                    name.endsWith("init") -> init
                    else -> segment(name.last().digitToInt())
                }
                val (from, to) = range?.removePrefix("bytes=")?.split('-')
                    ?.let { (a, b) -> a.toInt() to (b.toIntOrNull() ?: (body.size - 1)) } ?: (0 to body.size - 1)
                if (range != null) exchange.responseHeaders.add("Content-Range", "bytes $from-$to/${body.size}")
                exchange.sendResponseHeaders(if (range != null) 206 else 200, to - from + 1L)
                exchange.responseBody.use { it.write(body, from, to - from + 1) }
            }
            start()
        }
        val base = "http://127.0.0.1:${upstream.address.port}"
        proxy = ProxyHarness(
            listOf("a", "b", "whole").associateWith { "$base/$it.mpd" to StreamProtocol.DASH }, cacheFolder = folder.path)
    }

    @AfterTest
    fun teardown() {
        proxy.close()
        upstream.stop(0)
        folder.deleteRecursively()
        stopKoin()
    }

    private fun open(id: String) = get("/manifest/$id")
    private fun play(id: String, vararg names: String) = names.forEach { get("/dash/$id/http/127.0.0.1:${upstream.address.port}/$id/$it") }
    private fun get(path: String, range: String? = null): ByteArray = URI(proxy.baseUrl + path).toURL().openConnection()
        .apply { range?.let { setRequestProperty("Range", "bytes=$it") } }.getInputStream().use { it.readBytes() }

    private fun cached(id: String) = proxy.cacheManager.findCachedEntry(id)
    private fun awaitCached(id: String) {
        val end = System.currentTimeMillis() + 10_000
        while (cached(id) == null && System.currentTimeMillis() < end) Thread.sleep(20)
        assertNotNull(cached(id), "$id was not cached; upstream saw $requests")
    }

    /** Longer than the cache waits before it fetches anything. */
    private fun settle() = Thread.sleep(3_000)

    @Test
    fun `playing through caches the track without extra downloads`() {
        open("a")
        play("a", "init", "s1", "s2", "s3", "s4")
        awaitCached("a")
        assertEquals(listOf("a/init", "a/s1", "a/s2", "a/s3", "a/s4"), requests.toList())

        // One index in place of those of the segments, and times that start at 0.
        val sizes = (1..4).map { fragment(0, it).size }
        val index = box("sidx", ints(1 shl 24, 1, 50, 0, 0, 0, 0, 4),
            *sizes.map { ints(it, 100, 0x90000000.toInt()) }.toTypedArray())
        val expected = init + index + (1..4).map { fragment((it - 1) * 100, it) }.reduce(ByteArray::plus)
        assertContentEquals(expected, get("/stream/a"))
        assertEquals("audio/mp4", cached("a")!!.second.contentType)
        assertEquals("PROGRESSIVE", get("/protocol/a").decodeToString())
        // The player may still be on the manifest: its rewinds don't go upstream again.
        play("a", "s2")
        assertEquals(5, requests.size)
    }

    @Test
    fun `only what a seek skipped is fetched in the background`() {
        open("a")
        play("a", "init", "s1")
        settle()
        assertEquals(listOf("a/init", "a/s1"), requests.toList(), "nothing ahead of the player")

        play("a", "s3")
        settle()
        assertEquals(listOf("a/init", "a/s1", "a/s3", "a/s2"), requests.toList(), "the gap, but not s4")
        assertNull(cached("a"))

        play("a", "s2", "s4")
        awaitCached("a")
        assertEquals(5, requests.size, "s2 was here already: $requests")
    }

    @Test
    fun `a track left before its end is not downloaded`() {
        open("a")
        play("a", "init", "s1", "s3")
        open("b")
        play("b", "init")
        settle()
        assertEquals(listOf("a/init", "a/s1", "a/s3", "b/init"), requests.toList())
    }

    @Test
    fun `a track whose end has arrived is completed after leaving it`() {
        open("a")
        play("a", "init", "s1", "s3", "s4")
        open("b")
        play("b", "init")
        awaitCached("a")
        assertEquals(listOf("a/init", "a/s1", "a/s2", "a/s3", "a/s4", "b/init"), requests.sorted())
    }

    @Test
    fun `gaps of a single file are fetched by range`() {
        open("whole")
        val path = "/dash/whole/http/127.0.0.1:${upstream.address.port}/whole"
        get(path, "0-99999")
        get(path, "200000-299989")
        awaitCached("whole")
        assertEquals(listOf("whole 0-99999", "whole 200000-299989", "whole 100000-199999", "whole 299990-299999"), requests.toList())
        assertContentEquals(whole, get("/stream/whole"))
        assertContentEquals(whole.copyOfRange(5, 11), get(path, "5-10"))
        assertEquals(4, requests.size)
    }
}
