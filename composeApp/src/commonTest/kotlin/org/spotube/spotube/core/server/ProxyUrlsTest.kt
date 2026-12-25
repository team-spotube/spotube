package org.spotube.spotube.core.server

import org.spotube.spotube.core.audioplayer.analysis.analysisKeyForMediaUrl
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ProxyUrlsTest {
    @Test
    fun `any track id survives the round trip`() {
        for (id in listOf("abc123", "a b?c#d/e", "spotify:track:1", "100%", "a%2Fb", "x+y&z=1", "it's", "a\$b\$", "ünï-曲")) {
            for (manifest in listOf(false, true)) {
                val url = proxyTrackUrl(8080, id, manifest)
                assertEquals(id, proxiedTrackId(url), url)
                assertEquals("stream:$id", analysisKeyForMediaUrl(url))
            }
        }
        assertEquals("http://127.0.0.1:8080/stream/a%3Fb%2Fc", proxyTrackUrl(8080, "a?b/c"))
    }

    @Test
    fun `track ids are safe inside manifests`() {
        val encoded = encodeTrackId("a&b'c\$d\"e<f")
        assertEquals("a%26b%27c%24d%22e%3Cf", encoded)
    }

    @Test
    fun `only proxy urls carry a track id`() {
        assertEquals("a", proxiedTrackId("http://localhost:1/manifest/a?x=1"))
        assertEquals("50%", proxiedTrackId("http://127.0.0.1:1/stream/50%"))
        assertNull(proxiedTrackId("http://127.0.0.1:1/stream/a/b"))
        assertEquals("http://127.0.0.1:1/prefetch/a%3Fb", proxyPrefetchUrl(proxyTrackUrl(1, "a?b", manifest = true)))
        assertNull(proxyPrefetchUrl("https://cdn.example/stream/a"))
        assertNull(proxiedTrackId("https://cdn.example/stream/a"))
        assertNull(proxiedTrackId("/music/stream/a.mp3"))
    }
}
