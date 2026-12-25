package org.spotube.spotube.core.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class HlsPlaylistTest {
    private fun parse(vararg lines: String) = parseHlsPlaylist(("#EXTM3U\n" + lines.joinToString("\n"))) { "http://h/$it" }

    @Test
    fun `segments with an init part`() {
        val plan = assertIs<HlsPlaylist.Media>(parse(
            """#EXT-X-MAP:URI="i.mp4"""", "#EXTINF:4.0105,title", "a", "#EXTINF:3.9895,", "b", "#EXT-X-ENDLIST")).plan
        assertEquals(SegmentPlan(MediaPart("http://h/i.mp4"),
            listOf(MediaPart("http://h/a", durationMs = 4010), MediaPart("http://h/b", durationMs = 3990))), plan)
    }

    @Test
    fun `byte ranges follow each other`() {
        val plan = assertIs<HlsPlaylist.Media>(parse(
            """#EXT-X-MAP:URI="a",BYTERANGE="10@0"""", "#EXTINF:1,", "#EXT-X-BYTERANGE:20@10", "a",
            "#EXTINF:1,", "#EXT-X-BYTERANGE:5", "a", "#EXT-X-ENDLIST")).plan
        assertEquals(listOf(MediaPart("http://h/a", 0, 10), MediaPart("http://h/a", 10, 20, 1000), MediaPart("http://h/a", 30, 5, 1000)), plan.parts)
    }

    @Test
    fun `separate audio renditions are told apart from the variants`() {
        val master = assertIs<HlsPlaylist.Master>(parse(
            """#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="g",URI="audio.m3u8"""", """#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="s",URI="s.m3u8"""",
            """#EXT-X-STREAM-INF:BANDWIDTH=1,AUDIO="g"""", "video.m3u8"))
        assertEquals(setOf("http://h/audio.m3u8"), master.audio)
        assertEquals("http://h/audio.m3u8", master.best)
        assertEquals("http://h/hi", assertIs<HlsPlaylist.Master>(parse(
            "#EXT-X-STREAM-INF:AVERAGE-BANDWIDTH=9,BANDWIDTH=1", "lo", "#EXT-X-STREAM-INF:BANDWIDTH=2", "hi")).best)
    }

    @Test
    fun `variants without audio are never the best`() {
        fun best(vararg lines: String) = assertIs<HlsPlaylist.Master>(parse(*lines)).best
        val sound = arrayOf("""#EXT-X-STREAM-INF:BANDWIDTH=1,CODECS="mp4a.40.2"""", "sound")
        assertEquals("http://h/sound", best(*sound, """#EXT-X-STREAM-INF:BANDWIDTH=9,CODECS="avc1.64001f"""", "video"))
        assertEquals("http://h/both", best(*sound, """#EXT-X-STREAM-INF:BANDWIDTH=9,CODECS="avc1.64001f,mp4a.40.2"""", "both"))
        assertEquals("http://h/a", best(*sound, """#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="g",URI="a"""",
            """#EXT-X-STREAM-INF:BANDWIDTH=9,CODECS="avc1.64001f",AUDIO="g"""", "video"))
        assertEquals(null, best("""#EXT-X-STREAM-INF:BANDWIDTH=9,CODECS="avc1.64001f"""", "video"))
    }

    @Test
    fun `live encrypted and discontinuous playlists are left alone`() {
        val segment = arrayOf("#EXTINF:1,", "a")
        for (playlist in listOf(
            arrayOf(*segment),
            arrayOf("#EXT-X-KEY:METHOD=AES-128,URI=\"k\"", *segment, "#EXT-X-ENDLIST"),
            arrayOf(*segment, "#EXT-X-DISCONTINUITY", *segment, "#EXT-X-ENDLIST"),
        )) assertEquals(HlsPlaylist.Unsupported, parse(*playlist))
        assertIs<HlsPlaylist.Media>(parse("#EXT-X-KEY:METHOD=NONE", *segment, "#EXT-X-ENDLIST"))
    }
}
