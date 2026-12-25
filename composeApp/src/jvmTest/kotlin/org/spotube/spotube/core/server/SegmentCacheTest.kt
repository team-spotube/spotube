package org.spotube.spotube.core.server

import co.touchlab.kermit.Logger
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import okio.use
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.spotube.plugin_interfaces.plugin_apis.audio.StreamProtocol
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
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
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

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
                if (!name.endsWith(".mpd") && !name.endsWith(".m3u8")) requests += name + range?.let { " ${it.removePrefix("bytes=")}" }.orEmpty()
                if (name.startsWith("slow") && !name.endsWith(".mpd")) Thread.sleep(400)
                val body = when {
                    name == "hls.m3u8" -> "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nh/lo.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=2\nh/hi.m3u8".toByteArray()
                    name == "moved.m3u8" -> "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"g\",URI=\"old/x.m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH=1,AUDIO=\"g\"\nv.m3u8".toByteArray()
                    name == "old/x.m3u8" -> {
                        exchange.responseHeaders.add("Location", "/new/dir/x.m3u8")
                        exchange.sendResponseHeaders(302, -1)
                        exchange.close()
                        return@createContext
                    }
                    name.endsWith(".m3u8") -> "#EXTM3U\n#EXT-X-MAP:URI=\"init\"\n#EXTINF:2,\ns1\n#EXTINF:2,\ns2\n#EXT-X-ENDLIST".toByteArray()
                    name == "slow.mpd" -> mpd("""<BaseURL>slow/</BaseURL>
                        <SegmentTemplate timescale="5" duration="1" initialization="init" media="s${'$'}Number${'$'}"/>""")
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
            listOf("a", "b", "whole", "slow").associateWith { "$base/$it.mpd" to StreamProtocol.DASH } +
                listOf("hls", "moved").associateWith { "$base/$it.m3u8" to StreamProtocol.HLS }, cacheFolder = folder.path)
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

    @Test
    fun `looking for an index at the end of a file does not count as playing it`() {
        open("whole")
        val path = "/dash/whole/http/127.0.0.1:${upstream.address.port}/whole"
        get(path, "290000-299999")
        get(path, "0-9999")
        open("b")
        play("b", "init")
        settle()
        assertEquals(listOf("whole 290000-299999", "whole 0-9999", "b/init"), requests.toList())
    }

    @Test
    fun `jumping to the last seconds of a single file and leaving still caches it`() {
        open("whole")
        val path = "/dash/whole/http/127.0.0.1:${upstream.address.port}/whole"
        get(path, "0-9999")
        get(path, "295000-299999")
        open("b")
        play("b", "init")
        awaitCached("whole")
        assertContentEquals(whole, get("/stream/whole"))
    }

    @Test
    fun `the next track is cached before it plays`() {
        get("/prefetch/a")
        awaitCached("a")
        assertEquals(listOf("a/init", "a/s1", "a/s2", "a/s3", "a/s4"), requests.toList())
        requests.clear()
        get("/prefetch/hls")
        awaitCached("hls")
        assertEquals(listOf("h/init", "h/s1", "h/s2"), requests.toList())
        get("/prefetch/a")
        assertEquals(3, requests.size, "cached already")
    }

    @Test
    fun `playing uses what was prefetched and closing the connection stops a prefetch`() {
        val connection = URI(proxy.baseUrl + "/prefetch/slow").toURL().openConnection() as java.net.HttpURLConnection
        connection.setRequestProperty("Connection", "close")
        val body = connection.inputStream
        repeat(2) { body.read() }
        connection.disconnect()
        settle()
        // The proxy notices after a few more writes; the track has 41 parts.
        val prefetched = requests.toList()
        settle()
        assertEquals(prefetched, requests.toList(), "went on")
        assertTrue(prefetched.size in 2..12, "stopped late: $prefetched")
        open("slow")
        play("slow", "init", "s1")
        assertEquals(prefetched, requests.toList())
    }

    @Test
    fun `segments of a redirected playlist are found where it moved to`() {
        // As a player goes: the master, its audio playlist, and what that lists.
        val urls = Regex("""http://127\.0\.0\.1:\d+(/segment/[^"\s]+)""")
        fun links(playlist: ByteArray) = urls.findAll(playlist.decodeToString()).map { it.groupValues[1] }.toList()
        links(get(links(open("moved")).first())).forEach { get(it) }
        awaitCached("moved")
        val expected = listOf("new/dir/init", "new/dir/s1", "new/dir/s2")
        assertEquals(expected, requests.toList())

        requests.clear()
        val other = ProxyHarness(
            mapOf("moved" to ("http://127.0.0.1:${upstream.address.port}/moved.m3u8" to StreamProtocol.HLS)),
            cacheFolder = File(folder, "other").path)
        other.use {
            URI("${it.baseUrl}/prefetch/moved").toURL().readBytes()
            assertEquals(expected, requests.toList())
        }
    }

    /** Four one-part tracks: registering the last ones pushes out the first. */
    private fun track(id: String) = MetadataTrack(
        id = id, title = id, durationMs = 1, trackNumber = 1, discNumber = 1, artists = emptyList(), album = null,
        thumbnails = null, explicit = false, popularity = 0, isrcCode = null, externalUri = null)
    private suspend fun SegmentCache.fetch(id: String) {
        register(track(id), listOf(SegmentPlan(null, listOf(MediaPart(id)), wholeFile = true)))
        val capture = assertIs<SegmentCache.Request.Miss>(request(id, id, null)).capture
        capture.begin(200, null, 4, null)
        capture.write(id.toByteArray().copyOf(4), 4)
        capture.finish(complete = true)
    }

    @Test
    fun `files stay until those reading them are done`() = runBlocking {
        val root = File(folder, "direct")
        val storing = CompletableDeferred<Unit>()
        val evicted = CompletableDeferred<Unit>()
        val stored = CompletableDeferred<ByteArray>()
        val cache = SegmentCache(FileSystem.SYSTEM, { root.toOkioPath() }, this, { _, _, _, _ -> }, { track, write ->
            if (track.id == "one") {
                storing.complete(Unit)
                evicted.await()
                val out = File(folder, "out")
                FileSystem.SYSTEM.openReadWrite(out.toOkioPath()).use(write)
                stored.complete(out.readBytes())
            }
        })
        cache.fetch("one")
        storing.await()
        val hit = assertIs<SegmentCache.Request.Hit>(cache.request("one", "one", null)).stored
        for (id in listOf("two", "tri", "four")) cache.fetch(id)
        assertNull(cache.request("one", "one", null), "pushed out")

        val buffer = ByteArray(4)
        assertEquals(4, hit.read(0, buffer))
        assertEquals("one\u0000", buffer.decodeToString())
        evicted.complete(Unit)
        assertEquals("one\u0000", stored.await().decodeToString())
        assertTrue(File(root, "0").exists())
        hit.release()
        withTimeout(5_000) { while (File(root, "0").exists()) delay(10) }
    }

    @Test
    fun `webm with a short unknown size is joined whole`() {
        fun element(id: Long, data: ByteArray, size: ByteArray = byteArrayOf(0x40, data.size.toByte())) =
            id.toString(16).chunked(2).map { it.toInt(16).toByte() }.toByteArray() + size + data
        val tracks = element(0x1654AE6B, element(0xBF, ByteArray(4)) + element(0xEC, ByteArray(6)) + element(0xAE, element(0xD7, byteArrayOf(3))))
        val init = element(0x1A45DFA3, ByteArray(4)) +
            element(0x18538067, element(0xEC, ByteArray(200)) + element(0x1549A966, element(0xBF, byteArrayOf(9, 8, 7, 6))) + tracks, size = byteArrayOf(-1))
        val cluster = element(0x1F43B675, element(0xE7, byteArrayOf(0)) + ByteArray(20) { 0x55 })
        fun handle(name: String, data: ByteArray = ByteArray(0)) =
            FileSystem.SYSTEM.openReadWrite(File(folder, name).apply { writeBytes(data) }.toOkioPath())
        val output = handle("joined")
        val type = joinSegments(
            StoredPart(handle("init", init), 0, init.size.toLong(), 0),
            listOf(StoredPart(handle("s1", cluster), 0, cluster.size.toLong(), 1000)), output)
        output.close()
        assertEquals("audio/webm", type)
        val joined = File(folder, "joined").readBytes().toList()
        assertTrue(joined.windowed(4).contains(listOf<Byte>(0xAE.toByte(), 0x40, 4, 0xD7.toByte())), "tracks are missing")
        assertFalse(joined.windowed(4).contains(listOf<Byte>(9, 8, 7, 6)), "stale checksum")
        assertEquals(cluster.toList(), joined.takeLast(cluster.size))
    }
}
