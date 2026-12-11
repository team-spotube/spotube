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

package org.spotube.spotube.core.server

import co.touchlab.kermit.Logger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.spotube.plugin_interfaces.plugin_apis.audio.AudioSource
import org.spotube.plugin_interfaces.plugin_apis.audio.AudioStream
import org.spotube.plugin_interfaces.plugin_apis.audio.StreamProtocol
import org.spotube.plugin_interfaces.plugin_apis.metadata.artist.MetadataArtist
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.Thumbnail
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.newpipe.SearchKind
import org.spotube.spotube.core.newpipe.VideoSearchResult
import org.spotube.spotube.core.zipline.plugin_apis.newpipe_yt.ISRCProviders
import org.spotube.spotube.core.zipline.plugin_apis.newpipe_yt.RealNewPipeAudioAPI
import org.spotube.spotube.core.zipline.plugin_apis.newpipe_yt.ThumbnailDHash
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class StreamResolutionOptimizationTest {

    @BeforeTest
    fun setup() {
        startKoin {
            modules(module {
                factory { (tag: String?) -> Logger.withTag(tag ?: "test") }
            })
        }
    }

    @AfterTest
    fun teardown() {
        stopKoin()
    }

    private fun track(id: String, title: String = "Blinding Lights", artist: String = "The Weeknd") = MetadataTrack(
        id = id,
        title = title,
        durationMs = 200_000L,
        trackNumber = 1,
        discNumber = 1,
        artists = listOf(MetadataArtist.Basic(id = "a1", name = artist, thumbnails = emptyList(), externalUri = null)),
        album = null,
        thumbnails = null,
        explicit = false,
        popularity = 90,
        isrcCode = null,
        externalUri = null
    )

    // ---------- Single-flight deduplication ----------

    @Test
    fun `concurrent resolveStreamInfo calls for same track share a single upstream resolution`() = runTest {
        val queue = FakeStreamingAudioPlayerQueue()
        val matched = FakeTrackSourceRepository()
        val settings = FakeUserSettingsSource()
        val pluginSource = FakeAudioPluginSource()
        var lookupCount = 0

        val api = FakeAudioAPI().apply {
            onGetStreamsByTrack = {
                lookupCount++
                delay(100)
                listOf(
                    AudioSource.Streamed(
                        id = "yt-1",
                        title = "Blinding Lights",
                        artist = "The Weeknd",
                        album = null,
                        thumbnails = emptyList(),
                        externalUri = null,
                        confidence = 1f,
                        streams = listOf(
                            AudioStream.Lossy(
                                url = "https://cdn.example.com/audio.opus?expire=2000000000",
                                codec = "opus",
                                container = "webm",
                                protocol = StreamProtocol.PROGRESSIVE,
                                bitrate = 256_000
                            )
                        )
                    )
                )
            }
        }
        pluginSource.setPlugin(FakeAudioPluginService("yt", api))

        val repo = StreamingUrlRepository(pluginSource, queue, matched, settings)
        val t = track("t1")

        val results = (1..5).map { async { repo.resolveStreamInfo(t) } }.awaitAll()

        assertEquals(1, lookupCount, "Expected single-flight deduplication to invoke plugin exactly once")
        assertTrue(results.all { it?.url == "https://cdn.example.com/audio.opus?expire=2000000000" })
    }

    // ---------- URL expiry parsing ----------

    @Test
    fun `extractStreamUrlExpiryMs parses expire query parameter`() {
        assertEquals(
            1_735_689_600_000L,
            extractStreamUrlExpiryMs("https://rr1.googlevideo.com/videoplayback?expire=1735689600&itag=251")
        )
        assertEquals(
            1_735_689_600_000L,
            extractStreamUrlExpiryMs("https://rr1.googlevideo.com/videoplayback?itag=251&expire=1735689600")
        )
        assertNull(extractStreamUrlExpiryMs("https://cdn.example.com/audio.opus"))
    }

    // ---------- RealNewPipeAudioAPI critical-path ISRC bypass ----------

    @Test
    fun `confident YouTube text match skips slow external ISRC lookup completely`() = runTest {
        var isrcLookupCalls = 0
        val searchCalls = mutableListOf<Pair<String, SearchKind>>()

        val api = RealNewPipeAudioAPI(
            searchVideosFn = { query, kind ->
                searchCalls.add(query to kind)
                listOf(
                    VideoSearchResult(
                        id = "fHI8X4OXluQ",
                        title = "Blinding Lights",
                        url = "https://www.youtube.com/watch?v=fHI8X4OXluQ",
                        uploader = "The Weeknd - Topic",
                        durationMs = 200_000L,
                        thumbnailUrl = "https://img/thumb.jpg"
                    )
                )
            },
            lookupIsrcFn = {
                isrcLookupCalls++
                "USUG11904206"
            }
        )

        val results = api.getStreamsByTrack(track("sp-1"))
        assertEquals(0, isrcLookupCalls, "External ISRC providers must NOT run when YT text search succeeds")
        assertEquals(1, searchCalls.size, "Only 1 primary YT Music search should be needed")
        assertEquals("fHI8X4OXluQ", results.firstOrNull()?.id)
    }

    @Test
    fun `low-confidence YouTube search falls back to external ISRC lookup`() = runTest {
        var isrcLookupCalls = 0

        val api = RealNewPipeAudioAPI(
            searchVideosFn = { query, _ ->
                if (query == "USUG11904206") {
                    listOf(
                        VideoSearchResult(
                            id = "exactMatch11",
                            title = "Blinding Lights",
                            url = "https://www.youtube.com/watch?v=exactMatch11",
                            uploader = "The Weeknd - Topic",
                            durationMs = 200_000L,
                            thumbnailUrl = "https://img/thumb.jpg"
                        )
                    )
                } else {
                    emptyList()
                }
            },
            lookupIsrcFn = {
                isrcLookupCalls++
                "USUG11904206"
            }
        )

        val results = api.getStreamsByTrack(track("sp-2"))
        assertEquals(1, isrcLookupCalls)
        assertEquals("exactMatch11", results.firstOrNull()?.id)
    }

    // ---------- ISRCProviders parallel racing ----------

    @Test
    fun `raceIsrcProviders returns fastest non-null ISRC without waiting for hung providers`() = runTest {
        val isrcProviders = ISRCProviders()
        val winner = isrcProviders.raceIsrcProviders(
            providers = listOf(
                "hung" to {
                    delay(10.seconds)
                    "SLOW00000001"
                },
                "fast" to {
                    delay(20.milliseconds)
                    "USUG11904206"
                },
                "failing" to {
                    throw RuntimeException("503")
                }
            ),
            track = track("t1"),
            timeout = 2.seconds
        )

        assertNotNull(winner)
        assertEquals("USUG11904206", winner)
    }

    // ---------- Scoring guardrails, cross-script ISRC & album-art dHash ----------

    @Test
    fun `wrong song by same artist on Topic channel cannot short-circuit without title match`() = runTest {
        var isrcLookupCalls = 0
        val api = RealNewPipeAudioAPI(
            searchVideosFn = { query, _ ->
                if (query == "JPXX01900001") {
                    listOf(
                        VideoSearchResult(
                            id = "rightSong11",
                            title = "Into The Night",
                            url = "https://www.youtube.com/watch?v=rightSong11",
                            uploader = "YOASOBI - Topic",
                            durationMs = 260_000L,
                            thumbnailUrl = "https://img/right.jpg"
                        )
                    )
                } else {
                    // Completely different song by the same artist on a Topic channel with identical duration!
                    listOf(
                        VideoSearchResult(
                            id = "wrongSong11",
                            title = "Idol",
                            url = "https://www.youtube.com/watch?v=wrongSong11",
                            uploader = "YOASOBI - Topic",
                            durationMs = 260_000L,
                            thumbnailUrl = "https://img/wrong.jpg"
                        )
                    )
                }
            },
            lookupIsrcFn = {
                isrcLookupCalls++
                "JPXX01900001"
            }
        )

        val jpTrack = track(id = "jp-1", title = "夜に駆ける", artist = "YOASOBI").copy(durationMs = 260_000L)
        val results = api.getStreamsByTrack(jpTrack)

        assertEquals(1, isrcLookupCalls, "Title-less Topic candidate must NOT block ISRC fallback")
        assertEquals("rightSong11", results.firstOrNull()?.id)
    }

    @Test
    fun `version mismatch penalizes live and sped up variants below studio version`() = runTest {
        val api = RealNewPipeAudioAPI(
            searchVideosFn = { _, _ ->
                listOf(
                    VideoSearchResult(
                        id = "liveVer1111",
                        title = "Blinding Lights (Live)",
                        url = "https://www.youtube.com/watch?v=liveVer1111",
                        uploader = "The Weeknd - Topic",
                        durationMs = 200_000L,
                        thumbnailUrl = "https://img/live.jpg"
                    ),
                    VideoSearchResult(
                        id = "spedUp11111",
                        title = "Blinding Lights (Sped Up)",
                        url = "https://www.youtube.com/watch?v=spedUp11111",
                        uploader = "The Weeknd - Topic",
                        durationMs = 200_000L,
                        thumbnailUrl = "https://img/sped.jpg"
                    ),
                    VideoSearchResult(
                        id = "studio11111",
                        title = "Blinding Lights",
                        url = "https://www.youtube.com/watch?v=studio11111",
                        uploader = "The Weeknd - Topic",
                        durationMs = 200_000L,
                        thumbnailUrl = "https://img/studio.jpg"
                    )
                )
            },
            lookupIsrcFn = { null }
        )

        val results = api.getStreamsByTrack(track("sp-3"))
        assertEquals("studio11111", results.firstOrNull()?.id)
        assertTrue(results[0].confidence > results[1].confidence)
    }

    @Test
    fun `album-art dHash tiebreaker resolves cross-language track when ISRC is unavailable`() = runTest {
        val matchingCoverHash = 0x1234_5678_9ABC_DEF0L
        val unrelatedCoverHash = matchingCoverHash.inv()

        val api = RealNewPipeAudioAPI(
            searchVideosFn = { _, _ ->
                listOf(
                    VideoSearchResult(
                        id = "wrongCand11",
                        title = "Different Song",
                        url = "https://www.youtube.com/watch?v=wrongCand11",
                        uploader = "YOASOBI - Topic",
                        durationMs = 260_000L,
                        thumbnailUrl = "https://img/wrong.jpg"
                    ),
                    VideoSearchResult(
                        id = "rightCand11",
                        title = "Into The Night",
                        url = "https://www.youtube.com/watch?v=rightCand11",
                        uploader = "YOASOBI - Topic",
                        durationMs = 260_000L,
                        thumbnailUrl = "https://img/right.jpg"
                    )
                )
            },
            lookupIsrcFn = { null },
            fetchThumbnailHashFn = { url ->
                when (url) {
                    "https://spotify/cover.jpg", "https://img/right.jpg" -> matchingCoverHash
                    else -> unrelatedCoverHash
                }
            }
        )

        val jpTrack = track(id = "jp-2", title = "夜に駆ける", artist = "YOASOBI").copy(
            durationMs = 260_000L,
            thumbnails = listOf(Thumbnail("https://spotify/cover.jpg", 300, 300))
        )
        val results = api.getStreamsByTrack(jpTrack)

        assertEquals("rightCand11", results.firstOrNull()?.id)
        assertTrue(results.first().confidence >= 0.8f)
    }

    @Test
    fun `ThumbnailDHash matches 1x1 cover with 16x9 letterboxed YouTube Topic thumbnail`() {
        // 1:1 square cover (100x100) with a horizontal+vertical luminance gradient
        val squareGrid = ThumbnailDHash.centerSquareGrayscale9x8(100, 100) { x, y ->
            val v = ((x * 2 + y * 5) % 256)
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }!!

        // 16:9 letterboxed thumbnail (180x100) with black bars on left/right (40px each)
        // and the exact same 100x100 artwork in the center!
        val letterboxedGrid = ThumbnailDHash.centerSquareGrayscale9x8(180, 100) { x, y ->
            if (x < 40 || x >= 140) {
                0xFF000000.toInt()
            } else {
                val cx = x - 40
                val v = ((cx * 2 + y * 5) % 256)
                (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            }
        }!!

        val invertedGrid = ThumbnailDHash.centerSquareGrayscale9x8(100, 100) { x, y ->
            val v = 255 - ((x * 2 + y * 5) % 256)
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }!!

        val hSquare = ThumbnailDHash.compute(squareGrid)
        val hLetterbox = ThumbnailDHash.compute(letterboxedGrid)
        val hInverted = ThumbnailDHash.compute(invertedGrid)

        assertEquals(0, ThumbnailDHash.hammingDistance(hSquare, hLetterbox))
        assertTrue(ThumbnailDHash.isMatch(hSquare, hLetterbox))
        assertFalse(ThumbnailDHash.isMatch(hSquare, hInverted))
    }
}
