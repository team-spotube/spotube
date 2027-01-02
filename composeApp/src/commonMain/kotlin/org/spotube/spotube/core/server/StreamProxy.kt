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

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.request
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.request
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HeadersBuilder
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.decodeURLQueryComponent
import io.ktor.http.encodeURLParameter
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.util.cio.ChannelWriteException
import io.ktor.utils.io.ClosedByteChannelException
import io.ktor.utils.io.ClosedWriteChannelException
import io.ktor.utils.io.copyTo
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.FileHandle
import okio.FileSystem
import okio.IOException
import okio.Path.Companion.toPath
import okio.SYSTEM
import okio.buffer
import okio.use
import org.koin.core.component.KoinComponent
import org.spotube.plugin_interfaces.plugin_apis.audio.StreamProtocol
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.di.injectLogger
import uniffi.compose_app.StreamPart
import uniffi.compose_app.dashAudioParts
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

internal class StreamProxy(
    private val httpClient: HttpClient,
    private val streamingUrlRepository: StreamingUrlRepository,
    private val cacheManager: CacheManager,
    private val audioPlayerQueue: AudioPlayerQueue,
    private val isCachingEnabled: () -> Boolean,
    private val activePort: () -> Int?,
    private val scope: CoroutineScope,
) : KoinComponent {
    val logger by injectLogger<StreamProxy>()

    companion object {
        private const val HOST = "127.0.0.1"
    }

    private val fileSystem = FileSystem.SYSTEM

    /** Tracks whose response is being written to the music cache right now: one writer per track. */
    private val cacheWriters = mutableSetOf<String>()
    private val streamingMutex = Mutex()

    private val manifestHosts = ManifestHosts()

    private val segmentCache =
        SegmentCache(
            fileSystem = fileSystem,
            directory = { cacheManager.resolveCacheDir() / ".segments".toPath() },
            scope = scope,
            download = ::downloadPart,
            store = ::storeTrack,
        )

    private fun getTrackMetadata(trackId: String): MetadataTrack? {
        return audioPlayerQueue.queueFlow.value
            .filterIsInstance<QueueEntry.StreamingTrack>()
            .firstOrNull { it.track.id == trackId }
            ?.track
    }

    suspend fun handleStreamRequest(
        call: ApplicationCall,
        requestMethod: HttpMethod,
    ) {
        val trackId = call.parameters["trackId"]?.trim().orEmpty()
        if (trackId.isBlank()) {
            logger.w { "Rejecting /stream request with missing track id" }
            call.respond(HttpStatusCode.BadRequest, "Missing track id")
            return
        }

        logger.i {
            "[Req] $requestMethod /stream/$trackId from=${call.request.local.remoteHost} " +
                "version=${call.request.local.version} range=${call.request.headers[HttpHeaders.Range]} " +
                "ua=${call.request.headers[HttpHeaders.UserAgent]} " +
                "connection=${call.request.headers[HttpHeaders.Connection]} caching=${isCachingEnabled()}"
        }

        if (isCachingEnabled()) {
            val cachedEntry = cacheManager.findCachedEntry(trackId)
            if (cachedEntry != null) {
                val (filePath, entry) = cachedEntry
                logger.d { "Serving track $trackId from cache" }
                when (requestMethod) {
                    HttpMethod.Head -> cacheManager.serveCacheHead(call, entry)
                    HttpMethod.Get -> cacheManager.serveCacheGet(call, filePath, entry)
                    else -> call.respond(HttpStatusCode.MethodNotAllowed)
                }
                return
            }
        }

        // Stream directly from upstream without stalling on any concurrent prefetch/cache write.
        // `StreamingUrlRepository` deduplicates concurrent URL resolutions via single-flight, and
        // `cacheWriters` guarantees only one request writes the `.part` cache file at a time.
        doStreamFromUpstream(call, trackId, requestMethod)
    }

    private suspend fun doStreamFromUpstream(
        call: ApplicationCall,
        trackId: String,
        requestMethod: HttpMethod,
    ) {
        val resolveStart = TimeSource.Monotonic.markNow()
        val streamInfo = streamingUrlRepository.resolveStreamInfo(trackId)
        logger.i {
            "[Req] resolved stream for $trackId in ${resolveStart.elapsedNow()}: " +
                "protocol=${streamInfo?.protocol} codec=${streamInfo?.codec} container=${streamInfo?.container} " +
                streamInfo?.url?.let(::urlSummary).orEmpty()
        }
        if (streamInfo == null) {
            logger.w { "Unable to resolve stream for track $trackId" }
            call.respond(HttpStatusCode.NotFound, "Unable to resolve stream for track $trackId")
            return
        }

        if (streamInfo.protocol != StreamProtocol.PROGRESSIVE) {
            val port = activePort() ?: 8080
            val manifestUrl = "http://$HOST:$port/manifest/${encodeTrackId(trackId)}"
            logger.d { "Redirecting $trackId to manifest URL: $manifestUrl" }
            call.response.headers.append(HttpHeaders.Location, manifestUrl)
            call.respond(HttpStatusCode.Found)
            return
        }

        proxyStream(call, streamInfo, trackId, requestMethod)
    }

    suspend fun handleManifestRequest(call: ApplicationCall) {
        val trackId = call.parameters["trackId"]?.trim().orEmpty()
        if (trackId.isBlank()) {
            logger.w { "Rejecting /manifest request with missing track id" }
            call.respond(HttpStatusCode.BadRequest, "Missing track id")
            return
        }

        val streamInfo = streamingUrlRepository.resolveStreamInfo(trackId)
        if (streamInfo == null) {
            logger.w { "Unable to resolve stream for track $trackId" }
            call.respond(HttpStatusCode.NotFound, "Unable to resolve stream for track $trackId")
            return
        }

        if (streamInfo.protocol == StreamProtocol.PROGRESSIVE) {
            // The queue remembers a protocol from when the track was picked; another quality, plugin
            // or refreshed URL can resolve to a plain file since.
            logger.d { "Track $trackId is not a manifest stream; redirecting to /stream" }
            redirectToStream(call, trackId)
            return
        }

        proxyManifest(call, streamInfo, trackId)
    }

    /**
     * Tells how a track will be delivered, without opening it: ExoPlayer has to pick its media source
     * before the first request, and the queue doesn't know until the stream is resolved.
     */
    suspend fun handleProtocolRequest(call: ApplicationCall) {
        val trackId = call.parameters["trackId"]?.trim().orEmpty()
        val protocol =
            when {
                trackId.isBlank() -> null
                isCachingEnabled() && cacheManager.findCachedEntry(trackId) != null -> StreamProtocol.PROGRESSIVE
                else -> streamingUrlRepository.resolveStreamInfo(trackId)?.protocol
            }
        if (protocol == null) {
            call.respond(HttpStatusCode.NotFound, "Unable to resolve stream for track $trackId")
        } else {
            call.respondText(protocol.name)
        }
    }

    /** Segments of a DASH manifest: see [rewriteDashManifest] for the URL scheme. */
    suspend fun handleDashRequest(call: ApplicationCall) {
        val trackId = call.parameters["trackId"]?.trim().orEmpty()
        val url = parseDashProxyUri(call.request.local.uri)
        if (trackId.isBlank() || url == null) {
            logger.w { "Rejecting malformed /dash request" }
            call.respond(HttpStatusCode.BadRequest, "Malformed DASH segment url")
            return
        }
        proxySegment(call, url, trackId)
    }

    suspend fun handleSegmentRequest(call: ApplicationCall) {
        val trackId = call.parameters["trackId"]?.trim().orEmpty()
        val segmentUrl = call.parameters["url"]?.let { decodeUrl(it) }

        if (trackId.isBlank() || segmentUrl.isNullOrBlank()) {
            logger.w { "Rejecting /segment request with missing parameters" }
            call.respond(HttpStatusCode.BadRequest, "Missing track id or segment url")
            return
        }

        proxySegment(call, segmentUrl, trackId)
    }

    /**
     * Downloads a track into the music cache before it is played, so it can be measured in time.
     * The body only shows progress; closing the connection stops the download.
     */
    suspend fun handlePrefetchRequest(call: ApplicationCall) {
        val trackId = call.parameters["trackId"]?.trim().orEmpty()
        if (trackId.isBlank() || !isCachingEnabled() || cacheManager.findCachedEntry(trackId) != null) {
            call.respond(HttpStatusCode.NoContent)
            return
        }
        val streamInfo = streamingUrlRepository.resolveStreamInfo(trackId)
        if (streamInfo == null) {
            call.respond(HttpStatusCode.NotFound, "Unable to resolve stream for track $trackId")
            return
        }
        if (streamInfo.protocol == StreamProtocol.PROGRESSIVE) {
            redirectToStream(call, trackId)
            return
        }
        val manifest = loadManifest(call, streamInfo, trackId) ?: return
        call.respond(
            object : OutgoingContent.WriteChannelContent() {
                override suspend fun writeTo(channel: io.ktor.utils.io.ByteWriteChannel) {
                    try {
                        prefetch(channel)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logger.d { "Prefetch of $trackId ended early: ${e.message}" }
                    }
                }

                private suspend fun prefetch(channel: io.ktor.utils.io.ByteWriteChannel) {
                    if (manifest.protocol == StreamProtocol.HLS) {
                        val playlist = parseHlsPlaylist(manifest.text) { resolveHlsUrl(manifest.url, it) }
                        // Players fetch the playlist they choose themselves; here that is up to us.
                        (playlist as? HlsPlaylist.Master)?.best?.let { url ->
                            val pluginHeaders = manifestHosts.headersFor(trackId, url).orEmpty()
                            val response =
                                httpClient.request(url) {
                                    headers.applyPluginHeaders(pluginHeaders)
                                }
                            if (response.status.value in 200..299) {
                                val text = response.bodyAsText()
                                val playlistUrl = response.request.url.toString()
                                manifestHosts.allow(trackId, playlistUrl, text, pluginHeaders)
                                cacheHlsPlaylist(text, url, playlistUrl, trackId)
                            }
                        }
                    }
                    segmentCache.prefetch(trackId) {
                        channel.writeFully(byteArrayOf('.'.code.toByte()))
                        channel.flush()
                    }
                }
            },
        )
    }

    private class LoadedManifest(
        val protocol: StreamProtocol,
        val url: String,
        val text: String,
        val rewritten: String,
    )

    private suspend fun proxyManifest(
        call: ApplicationCall,
        streamInfo: StreamInfo,
        trackId: String,
    ) {
        val manifest = loadManifest(call, streamInfo, trackId) ?: return
        val body = manifest.rewritten.encodeToByteArray()
        val type =
            when (manifest.protocol) {
                StreamProtocol.HLS -> ContentType("application", "vnd.apple.mpegurl")
                StreamProtocol.DASH -> ContentType("application", "dash+xml")
                else -> ContentType.Application.OctetStream
            }
        call.respond(
            object : OutgoingContent.WriteChannelContent() {
                override val status: HttpStatusCode = HttpStatusCode.OK
                override val contentType: ContentType = type
                override val contentLength: Long = body.size.toLong()

                override suspend fun writeTo(channel: io.ktor.utils.io.ByteWriteChannel) {
                    channel.writeFully(body)
                }
            },
        )
    }

    /** Fetches a manifest and announces it to [segmentCache]. Null if [call] was answered instead. */
    private suspend fun loadManifest(
        call: ApplicationCall,
        streamInfo: StreamInfo,
        trackId: String,
    ): LoadedManifest? {
        var info = streamInfo
        var response = fetchManifest(call, info, trackId)
        if (response == null || response.status.value >= 400) {
            // Same as for plain streams: a signed URL may have expired, so resolve it once more.
            streamingUrlRepository.invalidateCachedStreamUrl(trackId, info.url)
            val refreshed = streamingUrlRepository.resolveStreamInfo(trackId, forceRefresh = true)
            if (refreshed?.protocol == StreamProtocol.PROGRESSIVE) {
                redirectToStream(call, trackId)
                return null
            }
            if (refreshed != null && refreshed.isRequestedDifferently(info)) {
                info = refreshed
                response = fetchManifest(call, info, trackId)
            }
        }
        if (response == null || response.status.value >= 400) {
            logger.w { "Manifest request failed for track $trackId with status ${response?.status?.value}" }
            call.respond(HttpStatusCode.BadGateway, "Failed to fetch manifest")
            return null
        }

        val protocol = info.protocol
        // Relative URLs resolve against where redirects ended up.
        val manifestUrl = response.request.url.toString()
        val manifestText = response.bodyAsText()
        manifestHosts.allow(trackId, manifestUrl, manifestText, info.headers)
        val serverUrl = "http://$HOST:${activePort() ?: 8080}"
        val rewrittenManifest =
            when (protocol) {
                StreamProtocol.HLS -> {
                    rewriteHlsManifest(manifestText, manifestUrl, serverUrl, trackId)
                }

                StreamProtocol.DASH -> {
                    rewriteDashManifest(manifestText, manifestUrl, "$serverUrl/dash/${encodeTrackId(trackId)}")
                }

                else -> {
                    manifestText
                }
            }

        when (protocol) {
            StreamProtocol.HLS -> {
                cacheHlsPlaylist(manifestText, manifestUrl, manifestUrl, trackId)
            }

            StreamProtocol.DASH -> {
                cacheDashManifest(rewrittenManifest, serverUrl, trackId)
            }

            else -> {}
        }
        return LoadedManifest(protocol, manifestUrl, manifestText, rewrittenManifest)
    }

    private suspend fun redirectToStream(
        call: ApplicationCall,
        trackId: String,
    ) {
        val url = "http://$HOST:${activePort() ?: 8080}/stream/${encodeTrackId(trackId)}"
        call.response.headers.append(HttpHeaders.Location, url)
        call.respond(HttpStatusCode.Found)
    }

    private suspend fun fetchManifest(
        call: ApplicationCall,
        info: StreamInfo,
        trackId: String,
    ): HttpResponse? {
        logger.d { "Proxying manifest for track $trackId (${info.protocol}): ${urlSummary(info.url)}" }
        return runCatching {
            httpClient.request(info.url) {
                method = HttpMethod.Get
                timeout {
                    requestTimeoutMillis = 15_000
                    socketTimeoutMillis = 15_000
                }
                call.forwardRequestHeaderIfPresent(headers, HttpHeaders.Accept)
                call.forwardRequestHeaderIfPresent(headers, HttpHeaders.UserAgent)
                headers.applyPluginHeaders(info.headers)
            }
        }.getOrElse { throwable ->
            if (throwable is CancellationException) throw throwable
            logger.w(throwable) { "Failed to fetch manifest for track $trackId" }
            null
        }
    }

    private suspend fun proxySegment(
        call: ApplicationCall,
        segmentUrl: String,
        trackId: String,
    ) {
        val pluginHeaders = manifestHosts.headersFor(trackId, segmentUrl)
        if (pluginHeaders == null) {
            logger.w { "No manifest of track $trackId mentions the host of this segment" }
            call.respond(HttpStatusCode.Forbidden, "Not part of this track")
            return
        }
        logger.d { "Proxying segment for track $trackId" }

        val request =
            if (isCachingEnabled()) {
                segmentCache.request(trackId, segmentUrl, call.request.headers[HttpHeaders.Range])
            } else {
                null
            }
        if (request is SegmentCache.Request.Hit) {
            try {
                respondWithStored(call, request.stored)
            } finally {
                request.stored.release()
            }
            return
        }
        val capture = (request as? SegmentCache.Request.Miss)?.capture
        var complete = false
        try {
            complete = fetchSegment(call, segmentUrl, trackId, capture, pluginHeaders)
        } finally {
            capture?.finish(complete)
        }
    }

    /** Streams a segment to the player and into [capture]. True if all of it went through. */
    private suspend fun fetchSegment(
        call: ApplicationCall,
        segmentUrl: String,
        trackId: String,
        capture: SegmentCache.Capture?,
        pluginHeaders: Map<String, String>,
    ): Boolean {
        runCatching {
            httpClient
                .prepareRequest(segmentUrl) {
                    method = HttpMethod.Get
                    call.forwardRequestHeaderIfPresent(headers, HttpHeaders.Range)
                    call.forwardRequestHeaderIfPresent(headers, HttpHeaders.Accept)
                    call.forwardRequestHeaderIfPresent(headers, HttpHeaders.UserAgent)
                    headers.applyPluginHeaders(pluginHeaders)
                }.execute { response -> respondWithSegment(call, response, trackId, segmentUrl, capture, pluginHeaders) }
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
            if (throwable.isClientDisconnect()) {
                logger.d { "Player closed the connection while streaming segment of track $trackId" }
                return false
            }
            logger.w(throwable) { "Failed to fetch segment for track $trackId" }
            runCatching { call.respond(HttpStatusCode.BadGateway, "Failed to fetch segment") }
            return false
        }
        return true
    }

    private suspend fun respondWithStored(
        call: ApplicationCall,
        stored: SegmentCache.Stored,
    ) {
        val ranged = call.request.headers[HttpHeaders.Range] != null
        call.respond(
            object : OutgoingContent.WriteChannelContent() {
                override val status = if (ranged) HttpStatusCode.PartialContent else HttpStatusCode.OK
                override val contentLength = stored.end - stored.start
                override val contentType = stored.contentType?.let { runCatching { ContentType.parse(it) }.getOrNull() }
                override val headers =
                    HeadersBuilder()
                        .apply {
                            append(HttpHeaders.AcceptRanges, "bytes")
                            if (ranged) append(HttpHeaders.ContentRange, "bytes ${stored.start}-${stored.end - 1}/${stored.total}")
                        }.build()

                override suspend fun writeTo(channel: io.ktor.utils.io.ByteWriteChannel) {
                    val buffer = ByteArray(64 * 1024)
                    var at = stored.start
                    while (true) {
                        val read = stored.read(at, buffer)
                        if (read <= 0) break
                        channel.writeFully(buffer, 0, read)
                        at += read
                    }
                }
            },
        )
    }

    /** Part of a track the player jumped over, for [segmentCache]. */
    private suspend fun downloadPart(
        url: String,
        span: ByteSpan,
        into: SegmentCache.Capture,
        onProgress: suspend () -> Unit,
    ) {
        val pluginHeaders = manifestHosts.headersFor(into.trackId, url).orEmpty()
        httpClient
            .prepareRequest(url) {
                method = HttpMethod.Get
                if (span.start > 0 || span.end != null) {
                    headers.append(HttpHeaders.Range, "bytes=${span.start}-${span.end?.minus(1) ?: ""}")
                }
                headers.applyPluginHeaders(pluginHeaders)
            }.execute { response ->
                if (response.status.value !in 200..299) throw IOException("Status ${response.status.value}")
                into.begin(response)
                response.bodyAsChannel().forEachChunk { buffer, count ->
                    into.write(buffer, count)
                    onProgress()
                }
            }
    }

    private suspend fun SegmentCache.Capture.begin(response: HttpResponse) {
        // Compressed bodies arrive unpacked: neither their length nor their ranges fit the bytes.
        val encoding = response.headers[HttpHeaders.ContentEncoding]
        if (encoding != null && !encoding.equals("identity", ignoreCase = true)) return
        begin(
            status = response.status.value,
            contentRange = response.headers[HttpHeaders.ContentRange],
            contentLength = response.headers[HttpHeaders.ContentLength]?.toLongOrNull(),
            contentType = response.headers[HttpHeaders.ContentType],
        )
    }

    private suspend inline fun io.ktor.utils.io.ByteReadChannel.forEachChunk(block: (ByteArray, Int) -> Unit) {
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = readAvailable(buffer, 0, buffer.size)
            if (read < 0) return
            if (read > 0) block(buffer, read)
        }
    }

    private suspend fun cacheDashManifest(
        rewritten: String,
        serverUrl: String,
        trackId: String,
    ) {
        val track = cacheableTrack(trackId) ?: return
        // Read from what the player gets, so the urls are the ones it will ask for.
        val plans =
            runCatching {
                dashAudioParts(rewritten, "$serverUrl/").mapNotNull { audio ->
                    fun part(part: StreamPart) =
                        parseDashProxyUri(part.url.removePrefix(serverUrl))?.let { url ->
                            MediaPart(url, part.offset?.toLong() ?: 0, part.length?.toLong(), part.durationMs.toLong())
                        }
                    val segments = audio.segments.map { part(it) ?: return@mapNotNull null }
                    SegmentPlan(audio.init?.let { part(it) ?: return@mapNotNull null }, segments, audio.wholeFile)
                }
            }.onFailure { logger.w(it) { "Track $trackId won't be cached" } }.getOrNull() ?: return
        segmentCache.register(track, plans)
    }

    /** [url] is how the master playlist refers to [playlist], [baseUrl] where it really came from. */
    private suspend fun cacheHlsPlaylist(
        playlist: String,
        url: String,
        baseUrl: String,
        trackId: String,
    ) {
        val track = cacheableTrack(trackId) ?: return
        segmentCache.registerPlaylist(track, url, parseHlsPlaylist(playlist) { resolveHlsUrl(baseUrl, it) })
    }

    private fun cacheableTrack(trackId: String): MetadataTrack? = if (isCachingEnabled()) getTrackMetadata(trackId) else null

    /** Adds a completely received segmented track to the music cache. */
    private suspend fun storeTrack(
        track: MetadataTrack,
        write: (FileHandle) -> String,
    ) {
        if (cacheManager.findCachedEntry(track.id) != null || !streamingMutex.withLock { cacheWriters.add(track.id) }) return
        val dir = cacheManager.resolveCacheDir()
        val part = dir / "${cacheManager.resolveCacheFilename(track, null)}.part".toPath()
        try {
            fileSystem.createDirectories(dir)
            fileSystem.delete(part, mustExist = false)
            val contentType = fileSystem.openReadWrite(part).use(write)
            val filename = cacheManager.resolveCacheFilename(track, contentType)
            val size = fileSystem.metadata(part).size ?: throw IOException("Unknown size of $part")
            fileSystem.atomicMove(part, dir / filename.toPath())
            cacheManager.commitCacheEntry(track.id, filename, size, contentType)
            logger.i { "Cached segmented track ${track.id} ($contentType, $size bytes)" }
            cacheManager.evictIfNeeded()
        } finally {
            runCatching { fileSystem.delete(part, mustExist = false) }
            streamingMutex.withLock { cacheWriters.remove(track.id) }
        }
    }

    private suspend fun respondWithSegment(
        call: ApplicationCall,
        response: HttpResponse,
        trackId: String,
        segmentUrl: String,
        capture: SegmentCache.Capture?,
        pluginHeaders: Map<String, String>,
    ) {
        if (response.status.value >= 400) {
            logger.w { "Segment request failed for track $trackId with status ${response.status.value}" }
            call.respond(HttpStatusCode.BadGateway, "Failed to fetch segment")
            return
        }

        val contentTypeHeader = response.headers[HttpHeaders.ContentType].orEmpty()
        val requestPath = segmentUrl.substringBefore('?').substringBefore('#')
        val looksLikePlaylist =
            contentTypeHeader.contains("mpegurl", ignoreCase = true) ||
                requestPath.endsWith(".m3u8", ignoreCase = true) ||
                requestPath.endsWith(".m3u", ignoreCase = true)
        if (looksLikePlaylist && response.status.value in 200..299) {
            // Nested HLS playlists (master variants / audio renditions) arrive through /segment
            // too. Rewrite their relative URIs and tag URIs so the next requests stay proxied.
            val text = response.bodyAsText()
            // Relative URLs resolve against where redirects ended up.
            val playlistUrl = response.request.url.toString()
            val serverUrl = "http://$HOST:${activePort() ?: 8080}"
            val rewritten = rewriteHlsManifest(text, playlistUrl, serverUrl, trackId)
            manifestHosts.allow(trackId, playlistUrl, text, pluginHeaders)
            cacheHlsPlaylist(text, segmentUrl, playlistUrl, trackId)
            val bytes = rewritten.encodeToByteArray()
            call.respond(
                object : OutgoingContent.WriteChannelContent() {
                    override val status: HttpStatusCode = HttpStatusCode.OK
                    override val contentType: ContentType = ContentType("application", "vnd.apple.mpegurl")
                    override val contentLength: Long = bytes.size.toLong()

                    override suspend fun writeTo(channel: io.ktor.utils.io.ByteWriteChannel) {
                        channel.writeFully(bytes)
                    }
                },
            )
            return
        }

        val downstreamHeaders = upstreamHeadersToForward(response)
        val downstreamContentLength = downstreamHeaders[HttpHeaders.ContentLength]?.toLongOrNull()

        capture?.begin(response)
        call.respond(
            object : OutgoingContent.WriteChannelContent() {
                override val status: HttpStatusCode = response.status
                override val headers: Headers = downstreamHeaders.passthroughForPlayer()
                override val contentLength: Long? = downstreamContentLength
                override val contentType: ContentType? =
                    downstreamHeaders[HttpHeaders.ContentType]?.let(ContentType.Companion::parse)

                override suspend fun writeTo(channel: io.ktor.utils.io.ByteWriteChannel) {
                    if (capture == null) {
                        response.bodyAsChannel().copyTo(channel)
                        return
                    }
                    response.bodyAsChannel().forEachChunk { buffer, count ->
                        channel.writeFully(buffer, 0, count)
                        channel.flush()
                        capture.write(buffer, count)
                    }
                }
            },
        )
    }

    private suspend fun proxyStream(
        call: ApplicationCall,
        streamInfo: StreamInfo,
        trackId: String,
        requestMethod: HttpMethod,
    ) {
        logger.d { "Proxying stream for track $trackId using $requestMethod" }

        var current = streamInfo
        var attemptedRefresh = false
        val upstreamStart = TimeSource.Monotonic.markNow()

        // `request()` buffers the whole body before returning, which stalls the player until
        // the full track is downloaded. `execute {}` hands over the response as soon as headers
        // arrive so the body can be streamed.
        while (true) {
            var retry: StreamInfo? = null
            val failure =
                runCatching {
                    httpClient
                        .prepareRequest(current.url) {
                            method = requestMethod
                            call.forwardRequestHeaderIfPresent(headers, HttpHeaders.Range)
                            call.forwardRequestHeaderIfPresent(headers, HttpHeaders.IfRange)
                            call.forwardRequestHeaderIfPresent(headers, HttpHeaders.Accept)
                            call.forwardRequestHeaderIfPresent(headers, HttpHeaders.UserAgent)
                            headers.applyPluginHeaders(current.headers)
                        }.execute { response ->
                            logger.i {
                                "[Req] upstream headers for $trackId after ${upstreamStart.elapsedNow()}: " +
                                    "status=${response.status} version=${response.version} " +
                                    "type=${response.headers[HttpHeaders.ContentType]} length=${response.headers[HttpHeaders.ContentLength]} " +
                                    "range=${response.headers[HttpHeaders.ContentRange]}"
                            }
                            if (response.status.value < 400) {
                                respondWithUpstream(call, response, trackId, requestMethod)
                                return@execute
                            }

                            logger.w { "Upstream stream request failed for track $trackId with status ${response.status.value}" }
                            streamingUrlRepository.invalidateCachedStreamUrl(trackId, current.url)

                            if (!attemptedRefresh) {
                                val refreshed = streamingUrlRepository.resolveStreamInfo(trackId, forceRefresh = true)
                                if (refreshed != null && refreshed.url.isNotBlank() && refreshed.isRequestedDifferently(current)) {
                                    retry = refreshed
                                    return@execute
                                }
                            }
                            respondWithUpstream(call, response, trackId, requestMethod)
                        }
                }.exceptionOrNull()

            if (failure != null) {
                if (failure is CancellationException) throw failure
                if (failure.isClientDisconnect()) {
                    // Expected (skips, seeks, crossfade tails): no stack trace.
                    logger.d { "[Req] player closed the connection while streaming track $trackId" }
                    return
                }
                logger.w(failure) { "Failed to fetch upstream stream for track $trackId" }
                if (isCachingEnabled() && !call.response.isCommitted) {
                    val cachedEntry = cacheManager.findCachedEntry(trackId)
                    if (cachedEntry != null) {
                        val (filePath, entry) = cachedEntry
                        logger.d { "Falling back to cache for track $trackId after upstream network failure" }
                        runCatching {
                            when (requestMethod) {
                                HttpMethod.Head -> cacheManager.serveCacheHead(call, entry)
                                HttpMethod.Get -> cacheManager.serveCacheGet(call, filePath, entry)
                                else -> call.respond(HttpStatusCode.MethodNotAllowed)
                            }
                        }
                        return
                    }
                }
                // Throws if the response already started streaming; nothing more to send then
                runCatching { call.respond(HttpStatusCode.BadGateway, "Failed to fetch upstream stream") }
                return
            }

            val next = retry ?: return
            logger.d { "Retrying stream for track $trackId using refreshed URL" }
            current = next
            attemptedRefresh = true
        }
    }

    private suspend fun respondWithUpstream(
        call: ApplicationCall,
        upstream: HttpResponse,
        trackId: String,
        requestMethod: HttpMethod,
    ) {
        if (upstream.status.value >= 400 && isCachingEnabled()) {
            val cachedEntry = cacheManager.findCachedEntry(trackId)
            if (cachedEntry != null) {
                val (filePath, entry) = cachedEntry
                logger.d { "Falling back to cache for track $trackId after upstream error" }
                if (requestMethod == HttpMethod.Get) {
                    cacheManager.serveCacheGet(call, filePath, entry)
                } else {
                    cacheManager.serveCacheHead(call, entry)
                }
                return
            }
        }

        val downstreamHeaders = upstreamHeadersToForward(upstream)
        val downstreamContentLength = downstreamHeaders[HttpHeaders.ContentLength]?.toLongOrNull()
        logger.v {
            "Proxy response headers for $trackId status=${upstream.status.value} " +
                "contentType=${downstreamHeaders[HttpHeaders.ContentType]} " +
                "contentLength=${downstreamHeaders[HttpHeaders.ContentLength]} " +
                "contentRange=${downstreamHeaders[HttpHeaders.ContentRange]} " +
                "acceptRanges=${downstreamHeaders[HttpHeaders.AcceptRanges]}"
        }

        if (requestMethod == HttpMethod.Head) {
            call.respond(
                object : OutgoingContent.NoContent() {
                    override val status: HttpStatusCode = upstream.status
                    override val headers: Headers = downstreamHeaders.passthroughForPlayer()
                    override val contentLength: Long? = downstreamContentLength
                },
            )
            return
        }

        // Only the whole track can be cached: a 200, or a 206 that covers every byte (players ask for
        // `Range: bytes=0-`, and YouTube answers that with a 206). Other partial responses are never stored.
        val wholeFileRangeTotal =
            if (upstream.status == HttpStatusCode.PartialContent) {
                wholeFileRangeTotal(downstreamHeaders[HttpHeaders.ContentRange])
            } else {
                null
            }
        val wantsCache =
            requestMethod == HttpMethod.Get && isCachingEnabled() &&
                (upstream.status == HttpStatusCode.OK || wholeFileRangeTotal != null)
        // Two responses writing one file corrupt it (a prefetch and the player's own request can
        // overlap): only the first writes, the other just streams.
        val doCache = wantsCache && streamingMutex.withLock { cacheWriters.add(trackId) }
        if (wantsCache && !doCache) logger.d { "Track $trackId is already being cached; streaming without caching" }
        val cacheTrack = if (doCache) getTrackMetadata(trackId) else null
        val cacheFilename =
            if (cacheTrack != null) {
                cacheManager.resolveCacheFilename(cacheTrack, downstreamHeaders[HttpHeaders.ContentType])
            } else {
                null
            }
        val trackIdForCache = trackId
        // Released by whichever finally runs first, and only once: a second release could drop
        // the claim of another request that took over the track in between.
        var writerReleased = false
        val releaseWriter: suspend () -> Unit = {
            if (doCache) {
                streamingMutex.withLock {
                    if (!writerReleased) {
                        writerReleased = true
                        cacheWriters.remove(trackIdForCache)
                    }
                }
            }
        }
        val expectedLength = downstreamContentLength ?: wholeFileRangeTotal
        val cacheContentType = downstreamHeaders[HttpHeaders.ContentType] ?: "application/octet-stream"

        try {
            call.respond(
                object : OutgoingContent.WriteChannelContent() {
                    override val status: HttpStatusCode = upstream.status
                    override val headers: Headers = downstreamHeaders.passthroughForPlayer()
                    override val contentLength: Long? = downstreamContentLength
                    override val contentType: ContentType? =
                        downstreamHeaders[HttpHeaders.ContentType]?.let(ContentType.Companion::parse)

                    override suspend fun writeTo(channel: io.ktor.utils.io.ByteWriteChannel) {
                        try {
                            writeLogged(channel)
                        } finally {
                            releaseWriter()
                        }
                    }

                    private suspend fun writeLogged(channel: io.ktor.utils.io.ByteWriteChannel) {
                        val writeStart = TimeSource.Monotonic.markNow()
                        logger.i { "[Req] start writing body for $trackId status=${upstream.status} cache=${cacheFilename != null} expected=$expectedLength" }
                        try {
                            writeBody(channel)
                            logger.i { "[Req] finished writing body for $trackId in ${writeStart.elapsedNow()}" }
                        } catch (e: Throwable) {
                            if (e.isClientDisconnect()) {
                                logger.d { "[Req] body write for $trackId aborted after ${writeStart.elapsedNow()} (player closed connection)" }
                            } else {
                                logger.i(e) { "[Req] body write for $trackId aborted after ${writeStart.elapsedNow()}: ${e::class.simpleName}: ${e.message}" }
                            }
                            throw e
                        }
                    }

                    private suspend fun writeBody(channel: io.ktor.utils.io.ByteWriteChannel) {
                        if (cacheFilename == null) {
                            upstream.bodyAsChannel().copyTo(channel)
                            return
                        }

                        val cacheDirAndFile =
                            runCatching {
                                val dir = cacheManager.resolveCacheDir()
                                fileSystem.createDirectories(dir)
                                // Written beside the final name and moved there once complete, so a cut-off download
                                // never replaces or truncates a cached file.
                                dir to (dir / "$cacheFilename.part".toPath())
                            }.onFailure { error ->
                                logger.w(error) { "Audio cache is unavailable; streaming without caching track $trackId" }
                            }.getOrNull()
                        val cacheFile = cacheDirAndFile?.second
                        val cacheSink =
                            cacheFile?.let { path ->
                                runCatching { fileSystem.sink(path).buffer() }
                                    .onFailure { error ->
                                        logger.w(error) { "Could not open audio cache; streaming without caching track $trackId" }
                                    }.getOrNull()
                            }

                        var cacheWritable = cacheSink != null
                        var streamComplete = false
                        var totalBytes = 0L
                        var cacheCommitted = false
                        try {
                            val source = upstream.bodyAsChannel()
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val read = source.readAvailable(buffer, 0, buffer.size)
                                if (read < 0) {
                                    streamComplete = true
                                    break
                                }
                                if (read == 0) continue
                                channel.writeFully(buffer, 0, read)
                                channel.flush()
                                if (cacheWritable) {
                                    try {
                                        cacheSink!!.write(buffer, 0, read)
                                    } catch (error: Exception) {
                                        cacheWritable = false
                                        logger.w(error) { "Audio cache write failed; continuing playback for track $trackId" }
                                    }
                                }
                                totalBytes += read
                            }
                        } finally {
                            try {
                                cacheSink?.close()
                            } catch (error: Exception) {
                                cacheWritable = false
                                logger.w(error) { "Audio cache close failed for track $trackId" }
                            }

                            if (streamComplete && cacheWritable &&
                                (expectedLength == null || expectedLength == totalBytes)
                            ) {
                                try {
                                    fileSystem.atomicMove(cacheFile!!, cacheDirAndFile.first / cacheFilename.toPath())
                                    cacheManager.commitCacheEntry(
                                        trackId = trackIdForCache,
                                        filename = cacheFilename,
                                        sizeBytes = totalBytes,
                                        contentType = cacheContentType,
                                    )
                                    cacheCommitted = true
                                    scope.launch {
                                        runCatching { cacheManager.evictIfNeeded() }
                                            .onFailure { error -> logger.w(error) { "Audio cache eviction failed" } }
                                    }
                                } catch (error: Exception) {
                                    logger.w(error) { "Could not index cached audio for track $trackId" }
                                }
                            }

                            // Cache storage is optional: discard partial/unindexed files without failing playback.
                            if (!cacheCommitted && cacheFile != null) {
                                runCatching {
                                    if (fileSystem.exists(cacheFile)) fileSystem.delete(cacheFile)
                                }.onFailure { error -> logger.w(error) { "Could not remove partial cache for track $trackId" } }
                            }
                        }
                    }
                },
            )
        } finally {
            releaseWriter()
        }
    }

    private fun rewriteHlsManifest(
        manifest: String,
        baseUrl: String,
        serverUrl: String,
        trackId: String,
    ): String {
        val uriAttribute = Regex("""URI="([^"]*)"""")
        val playlistTags =
            listOf(
                "#EXT-X-MAP:",
                "#EXT-X-MEDIA:",
                "#EXT-X-KEY:",
                "#EXT-X-SESSION-KEY:",
            )
        return manifest.lines().joinToString("\n") { line ->
            val trimmed = line.trim()
            when {
                trimmed.isBlank() -> {
                    line
                }

                trimmed.startsWith("#") -> {
                    if (playlistTags.any { trimmed.startsWith(it) }) {
                        uriAttribute.replace(trimmed) { match ->
                            val uri = match.groupValues[1].trim()
                            if (uri.isBlank()) {
                                match.value
                            } else {
                                val absolute = resolveHlsUrl(baseUrl, uri)
                                "URI=\"$serverUrl/segment/${encodeTrackId(trackId)}?url=${encodeUrl(absolute)}\""
                            }
                        }
                    } else {
                        line
                    }
                }

                else -> {
                    val absolute = resolveHlsUrl(baseUrl, trimmed)
                    "$serverUrl/segment/${encodeTrackId(trackId)}?url=${encodeUrl(absolute)}"
                }
            }
        }
    }

    /** Resolves a manifest-relative HLS URI (segment, variant, map, key) against [baseUrl]. */
    private fun resolveHlsUrl(
        baseUrl: String,
        reference: String,
    ): String {
        val ref = reference.trim()
        if (ref.startsWith("http://") || ref.startsWith("https://")) return ref
        val schemeEnd = baseUrl.indexOf("://")
        if (schemeEnd < 0) return ref
        val scheme = baseUrl.substring(0, schemeEnd)
        if (ref.startsWith("//")) return "$scheme:$ref"
        val afterScheme = baseUrl.substring(schemeEnd + 3)
        val pathStart = afterScheme.indexOf('/')
        val authority = if (pathStart < 0) afterScheme else afterScheme.substring(0, pathStart)
        val basePath = if (pathStart < 0) "/" else afterScheme.substring(pathStart).substringBefore('?').substringBefore('#')
        if (ref.startsWith("?") || ref.startsWith("#")) return "$scheme://$authority$basePath$ref"
        val combined =
            if (ref.startsWith("/")) {
                ref
            } else {
                val directory = basePath.substringBeforeLast('/', "")
                "$directory/$ref"
            }
        val parts = ArrayDeque<String>()
        for (part in combined.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> parts.removeLastOrNull()
                else -> parts.addLast(part)
            }
        }
        return "$scheme://$authority/" + parts.joinToString("/")
    }

    /**
     * True when the failure came from writing to the player's socket (seek, skip or stop closes
     * it mid-stream), as opposed to a failure fetching from upstream.
     */
    private fun Throwable.isClientDisconnect(): Boolean =
        generateSequence(this) { it.cause }.take(10).any {
            it is ChannelWriteException || it is ClosedWriteChannelException || it is ClosedByteChannelException ||
                (it is IOException && it.message?.contains("Broken pipe", ignoreCase = true) == true)
        }

    private fun encodeUrl(url: String): String = url.encodeURLParameter()

    private fun decodeUrl(encoded: String): String = encoded.decodeURLQueryComponent()

    private fun ApplicationCall.forwardRequestHeaderIfPresent(
        builder: HeadersBuilder,
        headerName: String,
    ) {
        request.headers.getAll(headerName)?.forEach { value ->
            builder.append(headerName, value)
        }
    }

    private fun upstreamHeadersToForward(upstream: HttpResponse): Headers {
        return HeadersBuilder()
            .apply {
                upstream.headers.forEach { name, values ->
                    values.forEach { value -> append(name, value) }
                }
            }.build()
    }
}

/** Whether trying again with this can help where [other] was refused. */
private fun StreamInfo.isRequestedDifferently(other: StreamInfo): Boolean = url != other.url || headers != other.headers

/**
 * Adds the headers an audio plugin attached to its stream. Call after copying the player's
 * headers, so an allowed plugin header replaces the player's value (e.g. User-Agent), while
 * player-owned headers (Range, If-Range) and credentials (Authorization, Cookie, Host) are not
 * accepted from a plugin.
 */
internal fun HeadersBuilder.applyPluginHeaders(pluginHeaders: Map<String, String>) {
    pluginHeaders.forEach { (rawName, rawValue) ->
        if (!rawName.isPlainHeaderText() || !rawValue.isPlainHeaderText()) return@forEach
        val name = rawName.trim()
        val value = rawValue.trim()
        if (name.lowercase() !in PLUGIN_HTTP_HEADERS || value.isEmpty()) return@forEach
        remove(name)
        append(name, value)
    }
}

private val PLUGIN_HTTP_HEADERS =
    setOf(
        "accept",
        "accept-language",
        "origin",
        "referer",
        "user-agent",
    )

/** No line breaks, which would start another header, and nothing OkHttp refuses to send. */
private fun String.isPlainHeaderText(): Boolean = all { it in ' '..'~' || it == '\t' }

private val PLAYER_PASSTHROUGH_HEADERS =
    listOf(
        HttpHeaders.ContentRange,
        HttpHeaders.AcceptRanges,
        HttpHeaders.ETag,
        HttpHeaders.LastModified,
    )

/**
 * The upstream headers a player actually needs. Copying them all makes Ktor emit duplicate
 * Content-Length/Content-Type (also set through the OutgoingContent) and forwards hop-by-hop
 * headers like `Connection: keep-alive`, which VLC rejects by closing the socket right after
 * the response headers. Content-Range and Accept-Ranges must stay: without them the player
 * treats a 206 as invalid and the stream as unseekable, and e.g. WebM can't be demuxed.
 */
internal fun Headers.passthroughForPlayer(): Headers {
    val upstream = this
    return HeadersBuilder()
        .apply {
            PLAYER_PASSTHROUGH_HEADERS.forEach { name ->
                upstream.getAll(name)?.forEach { value -> append(name, value) }
            }
        }.build()
}

/**
 * The file size if [contentRange] covers the whole file (`bytes 0-(n-1)/n`, the answer to
 * `Range: bytes=0-`), else null: such a 206 carries the complete track and can be cached.
 */
internal fun wholeFileRangeTotal(contentRange: String?): Long? {
    val match =
        Regex("""bytes\s+0-(\d+)/(\d+)""", RegexOption.IGNORE_CASE)
            .matchEntire(contentRange?.trim() ?: return null) ?: return null
    val end = match.groupValues[1].toLongOrNull() ?: return null
    val total = match.groupValues[2].toLongOrNull() ?: return null
    return total.takeIf { it > 0 && end == it - 1 }
}

/** Whether a `Range` request header asks for the file from its first byte (`bytes=0-...`). */
internal fun wholeFileRangeRequest(range: String): Boolean =
    range
        .trim()
        .removePrefix("bytes=")
        .trim()
        .startsWith("0-")
