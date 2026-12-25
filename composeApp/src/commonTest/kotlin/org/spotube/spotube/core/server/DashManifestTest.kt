package org.spotube.spotube.core.server

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class DashManifestTest {
    private val root = "http://127.0.0.1:8080/dash/t1"

    private fun rewrite(body: String, url: String = "https://cdn.example/a/b/m.mpd?sig=x/y") =
        rewriteDashManifest("""<?xml version="1.0"?><MPD type="static">$body</MPD>""", url, root)

    @Test
    fun `a manifest without base urls resolves against its own directory`() {
        val template = """<Period><SegmentTemplate media="s-${'$'}Number%05d${'$'}.m4s" initialization="i.mp4"/></Period>"""
        assertEquals(
            """<?xml version="1.0"?><MPD type="static"><BaseURL>$root/https/cdn.example/a/b/</BaseURL>$template</MPD>""",
            rewrite(template))
    }

    @Test
    fun `absolute base urls keep their escaped query`() {
        val out = rewrite("""<Period><BaseURL serviceLocation="a/b">https://h.example/v?x=1&amp;y=2</BaseURL></Period>""")
        assertContains(out, """<BaseURL serviceLocation="a/b">$root/https/h.example/v?x=1&amp;y=2</BaseURL>""")
    }

    @Test
    fun `nested relative base urls stay relative to the proxied one`() {
        val out = rewrite("<BaseURL>audio/</BaseURL><Period><BaseURL>../hq/</BaseURL></Period>")
        assertContains(out, "<BaseURL>$root/https/cdn.example/a/b/audio/</BaseURL>")
        assertContains(out, "<BaseURL>../hq/</BaseURL>")
        assertEquals(2, Regex("<BaseURL").findAll(out).count())
    }

    @Test
    fun `absolute and root relative segment attributes are proxied`() {
        val out = rewrite(
            """<Period><SegmentTemplate media="https://h/s?t=${'$'}Time${'$'}&amp;k=1" initialization='/i.mp4'/>""" +
                """<Initialization sourceURL="//o/i.mp4" range="0-9"/><SegmentURL media="s1" mediaRange="1-2"/></Period>""")
        assertContains(out, """media="$root/https/h/s?t=${'$'}Time${'$'}&amp;k=1"""")
        assertContains(out, "initialization='$root/https/cdn.example/i.mp4'")
        assertContains(out, """sourceURL="$root/https/o/i.mp4" range="0-9"""")
        assertContains(out, """media="s1" mediaRange="1-2"""")
    }

    @Test
    fun `root relative urls belong to the host of the enclosing base url`() {
        val init = """<SegmentTemplate initialization="/i.mp4" media="//m/s"/>"""
        val out = rewrite(
            """<Period><BaseURL>http://one.example/x/</BaseURL><BaseURL>http://backup.example/</BaseURL>""" +
                """<AdaptationSet a=">"><BaseURL>/audio/</BaseURL>$init</AdaptationSet>""" +
                """<AdaptationSet><BaseURL>https://two.example/</BaseURL><Role/>$init</AdaptationSet></Period>""" +
                """<Period>$init</Period>""")
        assertContains(out, "<BaseURL>$root/http/one.example/audio/</BaseURL>")
        assertEquals(
            listOf("$root/http/one.example/i.mp4", "$root/https/two.example/i.mp4", "$root/https/cdn.example/i.mp4"),
            Regex("""initialization="([^"]*)"""").findAll(out).map { it.groupValues[1] }.toList())
        assertEquals(
            listOf("$root/http/m/s", "$root/https/m/s", "$root/https/m/s"),
            Regex("""media="([^"]*)"""").findAll(out).map { it.groupValues[1] }.toList())
    }

    @Test
    fun `an ampersand in the manifest path stays valid xml`() {
        val url = "https://cdn.example/r&b/m.mpd"
        assertContains(rewrite("<BaseURL>audio/</BaseURL><Period/>", url), "/https/cdn.example/r&amp;b/audio/</BaseURL>")
        assertContains(rewrite("<Period/>", url), "/https/cdn.example/r&amp;b/</BaseURL>")
    }

    @Test
    fun `namespaces and descriptors are left alone and comments are dropped`() {
        val out = rewriteDashManifest(
            """<m:MPD xmlns:m="urn:x"><!-- <BaseURL>http://old/</BaseURL> --><m:Period><m:Role schemeIdUri="http://dashif.org/x"/></m:Period></m:MPD>""",
            "http://h", root)
        assertContains(out, "<m:BaseURL>$root/http/h/</m:BaseURL>")
        assertContains(out, """schemeIdUri="http://dashif.org/x"""")
        assertFalse("old" in out)
    }

    @Test
    fun `proxy uris map back to the upstream url untouched`() {
        assertEquals(
            "https://h:8443/a%2Fb/s,1.m4s?u=c%20d&e=/f",
            parseDashProxyUri("/dash/t%3A1/https/h:8443/a%2Fb/s,1.m4s?u=c%20d&e=/f"))
        assertNull(parseDashProxyUri("/dash/t1/file/etc/passwd"))
        assertNull(parseDashProxyUri("/dash/t1/https/"))
        assertNull(parseDashProxyUri("/dash/t1"))
    }
}
