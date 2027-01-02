@file:Suppress("PackageNaming")

package org.spotube.plugin_interfaces.plugin_apis.audio

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class AudioStreamHeadersTest {
    private val headers =
        mapOf(
            "Referer" to "https://www.bilibili.com/",
            "User-Agent" to "Mozilla/5.0",
        )

    @Test
    fun `stream headers survive serialization for every stream kind`() {
        val streams =
            listOf<AudioStream>(
                AudioStream.Lossy(
                    url = "https://cdn.example/audio.m4a",
                    codec = "aac",
                    container = "m4a",
                    bitrate = 192_000,
                    headers = headers,
                ),
                AudioStream.Lossless(
                    url = "https://cdn.example/audio.flac",
                    codec = "flac",
                    container = "flac",
                    sampleRate = 48_000,
                    channels = 2,
                    headers = headers,
                ),
            )

        val encoded = Json.encodeToString(streams)
        val decoded = Json.decodeFromString<List<AudioStream>>(encoded)

        assertEquals(streams, decoded)
        assertEquals(headers, decoded[0].headers)
        assertEquals(headers, decoded[1].headers)
    }

    @Test
    fun `streams serialized before headers existed still decode`() {
        val legacyJson =
            """
            {
              "type": "lossy",
              "url": "https://cdn.example/audio.m4a",
              "codec": "aac",
              "container": "m4a",
              "protocol": "PROGRESSIVE",
              "bitrate": 128000
            }
            """.trimIndent()

        val decoded = assertIs<AudioStream.Lossy>(Json.decodeFromString<AudioStream>(legacyJson))

        assertEquals("https://cdn.example/audio.m4a", decoded.url)
        assertTrue(decoded.headers.isEmpty(), "older plugins don't send headers")
    }
}
