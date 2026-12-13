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

package org.spotube.spotube.core.zipline.plugin_apis.newpipe_yt

import io.ktor.client.request.get
import io.ktor.client.statement.readRawBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.spotube.plugin_interfaces.plugin_apis.audio.AudioAPI
import org.spotube.plugin_interfaces.plugin_apis.audio.AudioFormat
import org.spotube.plugin_interfaces.plugin_apis.audio.AudioQuality
import org.spotube.plugin_interfaces.plugin_apis.audio.AudioSource
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.Thumbnail
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.di.injectLogger
import org.spotube.spotube.core.network.HttpClientFactory
import org.spotube.spotube.core.newpipe.NewPipeService
import org.spotube.spotube.core.newpipe.SearchKind
import org.spotube.spotube.core.newpipe.VideoInfo
import org.spotube.spotube.core.newpipe.VideoSearchResult
import kotlin.time.Duration.Companion.milliseconds

class RealNewPipeAudioAPI(
    private val searchVideosFn: (suspend (String, SearchKind) -> List<VideoSearchResult>)? = null,
    private val getVideoInfoFn: (suspend (String) -> VideoInfo)? = null,
    private val lookupIsrcFn: (suspend (MetadataTrack) -> String?)? = null,
    private val fetchThumbnailHashFn: (suspend (String) -> Long?)? = null,
) : AudioAPI, KoinComponent {
    private val logger by injectLogger<RealNewPipeAudioAPI>()
    private val httpClientFactory: HttpClientFactory by inject()
    private val newPipeService by lazy { NewPipeService() }

    companion object {
        private val youtubeIDRegex = Regex("^[a-zA-Z0-9_-]{11}$")
        private val isrcRegex = Regex("^[A-Z]{2}[A-Z0-9]{3}\\d{7}$")
        private const val minConfidence = 0.3f
        private const val confidentMatch = 0.6f
        private const val maxConfidenceWithoutTitleMatch = 0.5f
        private const val versionMismatchPenalty = 0.25f
        private const val coverMatchBoost = 0.35f
        private val thumbnailTiebreakerTimeout = 1_200.milliseconds

        private val versionQualifiers = listOf(
            "live", "remix", "cover", "karaoke", "instrumental",
            "sped up", "slowed", "nightcore", "acoustic", "8d",
            "reverb", "mashup", "radio edit", "extended"
        )

        internal fun hasNonLatinScript(text: String): Boolean =
            text.any { ch -> ch.isLetter() && ch.code > 0x024F }

        internal fun extractVersionQualifiers(normalizedText: String): Set<String> {
            if (normalizedText.isBlank()) return emptySet()
            val padded = " $normalizedText "
            return versionQualifiers.filterTo(mutableSetOf()) { q -> " $q " in padded }
        }
    }

    private val isrcProvider by lazy { ISRCProviders() }

    private suspend fun searchVideos(query: String, kind: SearchKind): List<VideoSearchResult> =
        searchVideosFn?.invoke(query, kind) ?: newPipeService.searchVideos(query, kind)

    private suspend fun getVideoInfo(id: String): VideoInfo =
        getVideoInfoFn?.invoke(id) ?: newPipeService.getVideoInfo(id)

    private suspend fun lookupIsrc(track: MetadataTrack): String? =
        lookupIsrcFn?.invoke(track) ?: isrcProvider.auto(track)

    private suspend fun fetchThumbnailHash(url: String): Long? {
        if (url.isBlank()) return null
        if (fetchThumbnailHashFn != null) return fetchThumbnailHashFn.invoke(url)
        return runCatching {
            val bytes = httpClientFactory.default.get(url).readRawBytes()
            val grid = decodeThumbnailGrayscale9x8(bytes) ?: return@runCatching null
            ThumbnailDHash.compute(grid)
        }.getOrNull()
    }

    private fun normalize(value: String): String =
        value.lowercase()
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()

    /** Drops "(feat. X)", "[Remastered]" style suffixes so the core title can be matched. */
    private fun coreTitle(title: String): String =
        normalize(title.replace(Regex("[(\\[].*?[)\\]]"), " "))

    private fun transformVideo(
        track: MetadataTrack,
        video: VideoSearchResult,
        fromIsrcSearch: Boolean = false
    ): AudioSource.Basic {
        var confidence = 0f

        val fullTrackTitle = normalize(track.title)
        val videoTitle = normalize(video.title)
        val isTopicChannel = video.uploader.trim().endsWith("- Topic", ignoreCase = true)
        val uploader = normalize(video.uploader.replace(Regex("(?i)\\s*-\\s*topic$"), ""))
        val artistNames = track.artists.map { normalize(it.name) }.filter { it.isNotEmpty() }
        val title = coreTitle(track.title)

        val videoTokens = videoTitle.split(' ').toSet()
        val isTitleMatch = title.isNotEmpty() &&
            (title in videoTitle || title.split(' ').all { it in videoTokens })
        val isArtistInTitle = artistNames.any { it in videoTitle }
        val isAlbumInTitle = track.album?.title?.let { normalize(it) }
            ?.takeIf { it.isNotEmpty() }?.let { it in videoTitle } ?: false
        val isUploaderMatch = uploader.isNotEmpty() && artistNames.any { it in uploader || uploader in it }
        // Unknown duration (0) must neither reward nor punish
        val durationDiff = if (video.durationMs > 0) kotlin.math.abs(video.durationMs - track.durationMs) else Long.MAX_VALUE

        if (isTitleMatch) confidence += 0.3f
        if (isUploaderMatch) confidence += 0.3f
        when {
            durationDiff <= 3_000 -> confidence += 0.25f
            durationDiff <= 10_000 -> confidence += 0.15f
            durationDiff <= 30_000 -> confidence += 0.05f
        }
        if (isArtistInTitle) confidence += 0.1f
        if (isAlbumInTitle) confidence += 0.1f
        // Auto-generated "Artist - Topic" uploads are the studio audio, preferred over videos
        if (isTopicChannel && isUploaderMatch) confidence += 0.1f

        // Penalize version mismatches (e.g. "Live", "Remix", "Cover", "Sped Up") when one side
        // specifies a version qualifier and the other does not.
        val trackVersions = extractVersionQualifiers(fullTrackTitle)
        val videoVersions = extractVersionQualifiers(videoTitle)
        val hasVersionMismatch = trackVersions != videoVersions
        if (hasVersionMismatch) {
            confidence -= versionMismatchPenalty
        }

        // Guardrail: a text search without a title match must NEVER reach `confidentMatch` on its
        // own (prevents a different song by the same artist with a similar duration from short-
        // circuiting before ISRC / cover-art tiebreakers can run).
        if (!isTitleMatch && !fromIsrcSearch) {
            confidence = confidence.coerceAtMost(maxConfidenceWithoutTitleMatch)
        }
        // Conversely, an ISRC search result with matching uploader + tight duration (e.g. a
        // cross-script title like "夜に駆ける" vs "Into The Night") is allowed to clear threshold.
        if (fromIsrcSearch && !isTitleMatch && isUploaderMatch && durationDiff <= 10_000 && !hasVersionMismatch) {
            confidence = maxOf(confidence, confidentMatch)
        }

        confidence = confidence.coerceIn(0f, 1f)

        logger.d {
            "[Match] video id=${video.id} title='${video.title}' uploader='${video.uploader}' " +
                "durationDiffMs=$durationDiff titleMatch=$isTitleMatch uploaderMatch=$isUploaderMatch " +
                "topic=$isTopicChannel versionMismatch=$hasVersionMismatch fromIsrc=$fromIsrcSearch => confidence=$confidence"
        }

        return AudioSource.Basic(
            id = video.id,
            title = video.title,
            artist = video.uploader,
            album = null,
            thumbnails = listOf(
                Thumbnail(
                    url = video.thumbnailUrl,
                    width = 300,
                    height = 300)
            ),
            externalUri = "https://www.youtube.com/watch?v=${video.id}",
            confidence = confidence)
    }

    override val supportedQualities: List<AudioFormat> = listOf(
        AudioFormat(
            codec = "opus", container = "webm", qualities = listOf(
                AudioQuality.Lossy(bitrate = 44_000),
                AudioQuality.Lossy(bitrate = 96_000),
                AudioQuality.Lossy(bitrate = 128_000),
                AudioQuality.Lossy(bitrate = 256_000))
        ), AudioFormat(
            codec = "aac", container = "mp4", qualities = listOf(
                AudioQuality.Lossy(bitrate = 44_000),
                AudioQuality.Lossy(bitrate = 96_000),
                AudioQuality.Lossy(bitrate = 128_000),
                AudioQuality.Lossy(bitrate = 256_000))
        )
    )

    override suspend fun getStreamsByTrack(track: MetadataTrack): List<AudioSource> {
        val isYouTubeUrl =
            track.externalUri != null && (track.externalUri!!.contains("youtube.com") || track.externalUri!!.contains(
                "youtu.be"
            ))
        val isYouTubeID = track.id.matches(youtubeIDRegex)

        logger.i {
            "Searching streams for track(${track.id}): ${track.title} by ${
                track.artists.joinToString(
                    ", "
                ) { it.name }
            }"
        }
        if (isYouTubeID || isYouTubeUrl) {
            logger.i { "Track has YouTube ID or URL, fetching video info directly" }
            return getVideoInfo(track.id).let { videoInfo ->
                listOf(
                    AudioSource.Streamed(
                        id = videoInfo.id,
                        title = videoInfo.title,
                        artist = videoInfo.uploader,
                        album = null,
                        thumbnails = listOf(
                            Thumbnail(
                                url = videoInfo.thumbnailUrl,
                                width = 300,
                                height = 300)
                        ),
                        externalUri = "https://www.youtube.com/watch?v=${videoInfo.id}",
                        confidence = 1.0f,
                        streams = videoInfo.audioStreams)
                )
            }
        }

        logger.d {
            "[Search] input track id=${track.id} title='${track.title}' artists=${track.artists.map { it.name }} " +
                "album='${track.album?.title}' durationMs=${track.durationMs} trackIsrc=${track.isrcCode}"
        }

        val trackIsrc = track.isrcCode
            ?.trim()?.uppercase()?.replace("-", "")
            ?.takeIf { isrcRegex.matches(it) }

        val artistText = track.artists.joinToString(" ") { it.name }.trim()
        val firstArtist = track.artists.firstOrNull()?.name?.trim().orEmpty()
        val plainTitle = track.title.replace(Regex("[(\\[].*?[)\\]]"), " ").replace(Regex("\\s+"), " ").trim()

        val sources = linkedMapOf<String, AudioSource.Basic>()
        val rawVideosById = mutableMapOf<String, VideoSearchResult>()
        val searched = mutableSetOf<Pair<String, SearchKind>>()
        val textSearchResults = linkedMapOf<String, AudioSource.Basic>()

        suspend fun runStagesInParallel(stages: List<Pair<String, Pair<String, SearchKind>>>) {
            val pending = stages.filter { (_, req) -> req.first.isNotBlank() && searched.add(req) }
            if (pending.isEmpty()) return
            val batchResults = coroutineScope {
                pending.map { (stage, req) ->
                    async {
                        val (query, kind) = req
                        val raw = try {
                            searchVideos(query, kind)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            logger.w(e) { "[Search] stage '$stage' failed for query '$query' ($kind)" }
                            emptyList()
                        }
                        Triple(stage, raw, raw.map { transformVideo(track, it, fromIsrcSearch = stage == "isrc") })
                    }
                }.awaitAll()
            }
            for ((stage, raw, scored) in batchResults) {
                raw.forEach { if (it.id !in rawVideosById) rawVideosById[it.id] = it }
                logger.d {
                    "[Search] stage '$stage' -> ${scored.size} results, best confidence=${scored.maxOfOrNull { it.confidence }}"
                }
                if (stage != "isrc") {
                    scored.forEach { if (it.id !in textSearchResults) textSearchResults[it.id] = it }
                }
                scored.forEach { s ->
                    val existing = sources[s.id]
                    if (existing == null || existing.confidence < s.confidence) sources[s.id] = s
                }
            }
        }

        val isCrossScriptRisk = trackIsrc == null && (
            hasNonLatinScript(track.title) || track.artists.any { hasNonLatinScript(it.name) }
        )

        coroutineScope {
            // For non-Latin scripts (CJK, Cyrillic, Arabic, Devanagari, etc.), titles are often
            // translated or romanized on YouTube Music. Start external ISRC lookup speculatively
            // in parallel with YT search: 0 ms added if text search wins, already ready if it misses.
            val speculativeIsrc: Deferred<String?>? = if (isCrossScriptRisk) {
                async {
                    try {
                        lookupIsrc(track)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                }
            } else {
                null
            }

            try {
                // Fast path: run YouTube Music title+artist search immediately (and in parallel
                // with track.isrcCode ONLY when the metadata plugin already provided it).
                val primaryStages = buildList {
                    add("songs: title+artist" to ("${track.title} $artistText".trim() to SearchKind.SONGS))
                    if (trackIsrc != null) add("isrc" to (trackIsrc to SearchKind.SONGS))
                }
                runStagesInParallel(primaryStages)

                // Fallback batch: if primary search didn't reach confidentMatch, run remaining YT searches in parallel.
                if (sources.values.none { it.confidence >= confidentMatch }) {
                    val fallbackStages = buildList {
                        if (plainTitle.isNotEmpty() && firstArtist.isNotEmpty() && plainTitle != track.title) {
                            add("songs: plain title+first artist" to ("$plainTitle $firstArtist" to SearchKind.SONGS))
                        }
                        add("videos: title+artist" to ("${track.title} $artistText".trim() to SearchKind.VIDEOS))
                        add("songs: title only" to (plainTitle.ifEmpty { track.title } to SearchKind.SONGS))
                    }
                    runStagesInParallel(fallbackStages)
                }

                // Last resort: use speculative ISRC (for non-Latin tracks) or fetch external ISRC
                // if YT text search failed to find a confident match.
                if (sources.values.none { it.confidence >= confidentMatch } && trackIsrc == null) {
                    val rawExternalIsrc = if (speculativeIsrc != null) {
                        speculativeIsrc.await()
                    } else {
                        lookupIsrc(track)
                    }
                    val externalIsrc = rawExternalIsrc
                        ?.trim()?.uppercase()?.replace("-", "")
                        ?.takeIf { isrcRegex.matches(it) }
                    if (externalIsrc != null) {
                        runStagesInParallel(listOf("isrc" to (externalIsrc to SearchKind.SONGS)))
                    }
                }
            } finally {
                // Cancel speculative ISRC immediately if primary/fallback text search already won.
                speculativeIsrc?.cancel()
            }
        }

        // Language-agnostic album-art perceptual hash (dHash) tiebreaker: if text + ISRC still
        // left us without a confident match, compare the track's cover thumbnail against the top 3
        // candidates' thumbnails in parallel. Exact Topic album-cover matches get boosted.
        if (sources.values.none { it.confidence >= confidentMatch } && sources.isNotEmpty()) {
            applyCoverArtTiebreaker(track, sources, rawVideosById)
        }

        val ranked = sources.values.sortedByDescending { it.confidence }
        val matched = ranked.filter { it.confidence >= minConfidence }
        logger.d { "[Search] ${matched.size} of ${ranked.size} candidates have confidence >= $minConfidence" }

        if (matched.isNotEmpty()) return matched.take(5)

        val fallback = textSearchResults.values.toList()
            .sortedByDescending { it.confidence }
            .take(5)
            .ifEmpty { ranked.take(5) }
        logger.w {
            "[Search] no confident match for '${track.title}'; falling back to best guesses: " +
                fallback.joinToString { "${it.id} conf=${it.confidence} '${it.title}'" }
        }
        return fallback
    }

    override suspend fun search(query: String): List<AudioSource> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val results = linkedMapOf<String, AudioSource.Basic>()
        for (kind in listOf(SearchKind.SONGS, SearchKind.VIDEOS)) {
            val found = runCatching { searchVideos(trimmed, kind) }.getOrDefault(emptyList())
            for (video in found) {
                if (video.id in results) continue
                results[video.id] = AudioSource.Basic(
                    id = video.id,
                    title = video.title,
                    artist = video.uploader,
                    album = null,
                    thumbnails = listOf(
                        Thumbnail(
                            url = video.thumbnailUrl,
                            width = 300,
                            height = 300
                        )
                    ),
                    externalUri = "https://www.youtube.com/watch?v=${video.id}",
                    confidence = 1f
                )
            }
        }
        return results.values.take(20)
    }

    private suspend fun applyCoverArtTiebreaker(
        track: MetadataTrack,
        sources: MutableMap<String, AudioSource.Basic>,
        rawVideosById: Map<String, VideoSearchResult>
    ) {
        val trackThumbUrl = (track.thumbnails.orEmpty().ifEmpty { track.album?.thumbnails.orEmpty() })
            .filter { it.url.isNotBlank() }
            .minByOrNull { it.width.takeIf { w -> w > 0 } ?: Int.MAX_VALUE }
            ?.url
            ?: return

        val topCandidates = sources.values
            .sortedByDescending { it.confidence }
            .filter { candidate ->
                val raw = rawVideosById[candidate.id]
                val durationOk = raw == null || raw.durationMs <= 0 ||
                    kotlin.math.abs(raw.durationMs - track.durationMs) <= 15_000
                durationOk && candidate.thumbnails.any { it.url.isNotBlank() }
            }
            .take(3)
        if (topCandidates.isEmpty()) return

        withTimeoutOrNull(thumbnailTiebreakerTimeout) {
            coroutineScope {
                val trackHashDeferred = async { fetchThumbnailHash(trackThumbUrl) }
                val candHashDeferreds = topCandidates.map { cand ->
                    cand to async { fetchThumbnailHash(cand.thumbnails.first { it.url.isNotBlank() }.url) }
                }
                val trackHash = trackHashDeferred.await() ?: return@coroutineScope
                for ((cand, hashDeferred) in candHashDeferreds) {
                    val candHash = hashDeferred.await() ?: continue
                    val dist = ThumbnailDHash.hammingDistance(trackHash, candHash)
                    if (ThumbnailDHash.isMatch(trackHash, candHash)) {
                        val boosted = (cand.confidence + coverMatchBoost).coerceAtMost(1f)
                        logger.d {
                            "[Match:dHash] cover match for '${cand.title}' (${cand.id}): " +
                                "hamming=$dist/64, confidence ${cand.confidence} -> $boosted"
                        }
                        sources[cand.id] = cand.copy(confidence = boosted)
                    }
                }
            }
        }
    }

    override suspend fun getStreamsOfAudioSource(source: AudioSource.Basic): List<AudioSource.Streamed> {
        return getVideoInfo(source.id).let { videoInfo ->
            listOf(
                AudioSource.Streamed(
                    id = videoInfo.id,
                    title = videoInfo.title,
                    artist = videoInfo.uploader,
                    album = null,
                    thumbnails = listOf(
                        Thumbnail(
                            url = videoInfo.thumbnailUrl,
                            width = 300,
                            height = 300)
                    ),
                    externalUri = "https://www.youtube.com/watch?v=${videoInfo.id}",
                    confidence = source.confidence,
                    streams = videoInfo.audioStreams
                )
            )
        }
    }
}