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

import org.spotube.plugin_interfaces.plugin_apis.audio.StreamProtocol
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.di.injectLogger
import io.ktor.client.HttpClient
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.request
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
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
import okio.FileSystem
import okio.IOException
import okio.Path.Companion.toPath
import okio.SYSTEM
import okio.buffer
import okio.use
import org.koin.core.component.KoinComponent
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

internal class StreamProxy(
    private val httpClient: HttpClient,
    private val streamingUrlRepository: StreamingUrlRepository,
    private val cacheManager: CacheManager,
    private val audioPlayerQueue: AudioPlayerQueue,
    private val isCachingEnabled: () -> Boolean,
    private val activePort: () -> Int?,
    private val scope: CoroutineScope): KoinComponent {
    val logger by injectLogger<StreamProxy>()

    companion object {
        private const val HOST = "127.0.0.1"
    }

    private val fileSystem = FileSystem.SYSTEM
    private val streamingInProgress = mutableSetOf<String>()

    /** Tracks whose response is being written to the music cache right now: one writer per track. */
    private val cacheWriters = mutableSetOf<String>()
    private val streamingMutex = Mutex()

    private fun getTrackMetadata(trackId: String): MetadataTrack? {
        return audioPlayerQueue.queueFlow.value
            .filterIsInstance<QueueEntry.StreamingTrack>()
            .firstOrNull { it.track.id == trackId }
            ?.track
    }

    suspend fun handleStreamRequest(call: ApplicationCall, requestMethod: HttpMethod) {
        val peer = call.request.local.remoteAddress.ifBlank { call.request.local.remoteHost }
        if (!isLoopbackHost(peer)) {
            logger.w { "Rejecting non-loopback /stream request from $peer" }
            call.respond(HttpStatusCode.Forbidden, "Stream proxy is loopback-only")
            return
        }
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

            val isFirstRequest = streamingMutex.withLock {
                if (trackId in streamingInProgress) {
                    false
                } else {
                    streamingInProgress.add(trackId)
                    true
                }
            }

            // A range that doesn't start at 0 (a seek, a crossfade tail) can't use a cache that isn't
            // complete yet, and must not wait for it.
            val startsAtZero = call.request.headers[HttpHeaders.Range]?.let { wholeFileRangeRequest(it) } ?: true
            if (!isFirstRequest && startsAtZero) {
                logger.d { "Track $trackId is being cached, waiting for cache" }
                var waited = 0
                while (waited < 30) {
                    delay(200.milliseconds)
                    waited++
                    val entry = cacheManager.findCachedEntry(trackId)
                    if (entry != null) {
                        val (filePath, e) = entry
                        logger.d { "Track $trackId became available from cache" }
                        when (requestMethod) {
                            HttpMethod.Head -> cacheManager.serveCacheHead(call, e)
                            HttpMethod.Get -> cacheManager.serveCacheGet(call, filePath, e)
                            else -> call.respond(HttpStatusCode.MethodNotAllowed)
                        }
                        return
                    }
                    // The caching request ended without committing (player disconnected or the
                    // source was switched); nothing left to wait for.
                    if (streamingMutex.withLock { trackId !in streamingInProgress }) break
                }
                logger.d { "No cache for track $trackId after waiting, falling through to upstream" }
            }

            try {
                doStreamFromUpstream(call, trackId, requestMethod)
            } finally {
                if (isFirstRequest) {
                    streamingMutex.withLock { streamingInProgress.remove(trackId) }
                }
            }
            return
        }

        doStreamFromUpstream(call, trackId, requestMethod)
    }

    private suspend fun doStreamFromUpstream(call: ApplicationCall, trackId: String, requestMethod: HttpMethod) {
        val resolveStart = TimeSource.Monotonic.markNow()
        val streamInfo = streamingUrlRepository.resolveStreamInfo(trackId)
        logger.i {
            "[Req] resolved stream for $trackId in ${resolveStart.elapsedNow()}: " +
                "protocol=${streamInfo?.protocol} codec=${streamInfo?.codec} container=${streamInfo?.container} " +
                "url=${streamInfo?.url?.take(120)}"
        }
        if (streamInfo == null) {
            logger.w { "Unable to resolve stream for track $trackId" }
            call.respond(HttpStatusCode.NotFound, "Unable to resolve stream for track $trackId")
            return
        }

        if (streamInfo.protocol != StreamProtocol.PROGRESSIVE) {
            val port = activePort() ?: 8080
            val manifestUrl = "http://$HOST:$port/manifest/${trackId}"
            logger.d { "Redirecting $trackId to manifest URL: $manifestUrl" }
            call.response.headers.append(HttpHeaders.Location, manifestUrl)
            call.respond(HttpStatusCode.Found)
            return
        }

        proxyStream(call, streamInfo.url, trackId, requestMethod)
    }

    suspend fun handleManifestRequest(call: ApplicationCall) {
        val peer = call.request.local.remoteAddress.ifBlank { call.request.local.remoteHost }
        if (!isLoopbackHost(peer)) {
            logger.w { "Rejecting non-loopback /manifest request from $peer" }
            call.respond(HttpStatusCode.Forbidden, "Stream proxy is loopback-only")
            return
        }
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
            logger.w { "Track $trackId is not a manifest stream" }
            call.respond(HttpStatusCode.BadRequest, "Not a manifest stream")
            return
        }

        proxyManifest(call, streamInfo.url, trackId, streamInfo.protocol)
    }

    suspend fun handleSegmentRequest(call: ApplicationCall) {
        val peer = call.request.local.remoteAddress.ifBlank { call.request.local.remoteHost }
        if (!isLoopbackHost(peer)) {
            logger.w { "Rejecting non-loopback /segment request from $peer" }
            call.respond(HttpStatusCode.Forbidden, "Stream proxy is loopback-only")
            return
        }
        val trackId = call.parameters["trackId"]?.trim().orEmpty()
        val segmentUrl = call.parameters["url"]?.let { decodeUrl(it) }

        if (trackId.isBlank() || segmentUrl.isNullOrBlank()) {
            logger.w { "Rejecting /segment request with missing parameters" }
            call.respond(HttpStatusCode.BadRequest, "Missing track id or segment url")
            return
        }

        proxySegment(call, segmentUrl, trackId)
    }

    private suspend fun proxyManifest(
        call: ApplicationCall,
        manifestUrl: String,
        trackId: String,
        protocol: StreamProtocol
    ) {
        logger.d { "Proxying manifest for track $trackId ($protocol): $manifestUrl" }

        val response = runCatching {
            httpClient.request(manifestUrl) {
                method = HttpMethod.Get
                call.forwardRequestHeaderIfPresent(headers, HttpHeaders.Accept)
                call.forwardRequestHeaderIfPresent(headers, HttpHeaders.UserAgent)
            }
        }.getOrElse { throwable ->
            logger.w(throwable) { "Failed to fetch manifest for track $trackId" }
            call.respond(HttpStatusCode.BadGateway, "Failed to fetch manifest")
            return
        }

        if (response.status.value >= 400) {
            logger.w { "Manifest request failed for track $trackId with status ${response.status.value}" }
            call.respond(HttpStatusCode.BadGateway, "Failed to fetch manifest")
            return
        }

        val manifestText = response.bodyAsText()
        val port = activePort() ?: 8080
        val serverUrl = "http://$HOST:$port"
        val rewrittenManifest = when (protocol) {
            StreamProtocol.HLS -> rewriteHlsManifest(manifestText, manifestUrl, serverUrl, trackId)
            StreamProtocol.DASH -> rewriteDashManifest(manifestText, manifestUrl, serverUrl, trackId)
            else -> manifestText
        }

        val contentType = when (protocol) {
            StreamProtocol.HLS -> ContentType("application", "vnd.apple.mpegurl")
            StreamProtocol.DASH -> ContentType("application", "dash+xml")
            else -> ContentType.Application.OctetStream
        }

        call.respond(object : OutgoingContent.WriteChannelContent() {
            override val status: HttpStatusCode = HttpStatusCode.OK
            override val contentType: ContentType = contentType
            override val contentLength: Long = rewrittenManifest.encodeToByteArray().size.toLong()

            override suspend fun writeTo(channel: io.ktor.utils.io.ByteWriteChannel) {
                channel.writeFully(rewrittenManifest.encodeToByteArray())
            }
        })
    }

    private suspend fun proxySegment(
        call: ApplicationCall,
        segmentUrl: String,
        trackId: String
    ) {
        logger.d { "Proxying segment for track $trackId" }

        runCatching {
            httpClient.prepareRequest(segmentUrl) {
                method = HttpMethod.Get
                call.forwardRequestHeaderIfPresent(headers, HttpHeaders.Range)
                call.forwardRequestHeaderIfPresent(headers, HttpHeaders.Accept)
                call.forwardRequestHeaderIfPresent(headers, HttpHeaders.UserAgent)
            }.execute { response -> respondWithSegment(call, response, trackId) }
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
            if (throwable.isClientDisconnect()) {
                logger.d { "Player closed the connection while streaming segment of track $trackId" }
                return
            }
            logger.w(throwable) { "Failed to fetch segment for track $trackId" }
            runCatching { call.respond(HttpStatusCode.BadGateway, "Failed to fetch segment") }
        }
    }

    private suspend fun respondWithSegment(call: ApplicationCall, response: HttpResponse, trackId: String) {

        if (response.status.value >= 400) {
            logger.w { "Segment request failed for track $trackId with status ${response.status.value}" }
            call.respond(HttpStatusCode.BadGateway, "Failed to fetch segment")
            return
        }

        val downstreamHeaders = upstreamHeadersToForward(response)
        val downstreamContentLength = downstreamHeaders[HttpHeaders.ContentLength]?.toLongOrNull()

        call.respond(object : OutgoingContent.WriteChannelContent() {
            override val status: HttpStatusCode = response.status
            override val headers: Headers = downstreamHeaders.passthroughForPlayer()
            override val contentLength: Long? = downstreamContentLength
            override val contentType: ContentType? =
                downstreamHeaders[HttpHeaders.ContentType]?.let(ContentType.Companion::parse)

            override suspend fun writeTo(channel: io.ktor.utils.io.ByteWriteChannel) {
                response.bodyAsChannel().copyTo(channel)
            }
        })
    }

    private suspend fun proxyStream(
        call: ApplicationCall,
        streamUrl: String,
        trackId: String,
        requestMethod: HttpMethod
    ) {
        logger.d { "Proxying stream for track $trackId using $requestMethod" }

        var currentUrl = streamUrl
        var attemptedRefresh = false
        val upstreamStart = TimeSource.Monotonic.markNow()

        // `request()` buffers the whole body before returning, which stalls the player until
        // the full track is downloaded. `execute {}` hands over the response as soon as headers
        // arrive so the body can be streamed.
        while (true) {
            var retryUrl: String? = null
            val failure = runCatching {
                httpClient.prepareRequest(currentUrl) {
                    method = requestMethod
                    call.forwardRequestHeaderIfPresent(headers, HttpHeaders.Range)
                    call.forwardRequestHeaderIfPresent(headers, HttpHeaders.IfRange)
                    call.forwardRequestHeaderIfPresent(headers, HttpHeaders.Accept)
                    call.forwardRequestHeaderIfPresent(headers, HttpHeaders.UserAgent)
                }.execute { response ->
                    logger.i {
                        "[Req] upstream headers for $trackId after ${upstreamStart.elapsedNow()}: " +
                            "status=${response.status} version=${response.version} " +
                            "headers=${response.headers.entries().joinToString { "${it.key}=${it.value}" }}"
                    }
                    if (response.status.value < 400) {
                        respondWithUpstream(call, response, trackId, requestMethod)
                        return@execute
                    }

                    logger.w { "Upstream stream request failed for track $trackId with status ${response.status.value}" }
                    streamingUrlRepository.invalidateCachedStreamUrl(trackId, currentUrl)

                    if (!attemptedRefresh) {
                        val refreshedUrl =
                            streamingUrlRepository.resolveStreamInfo(trackId, forceRefresh = true)?.url
                        if (!refreshedUrl.isNullOrBlank() && refreshedUrl != currentUrl) {
                            retryUrl = refreshedUrl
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
                // Throws if the response already started streaming; nothing more to send then
                runCatching { call.respond(HttpStatusCode.BadGateway, "Failed to fetch upstream stream") }
                return
            }

            val next = retryUrl ?: return
            logger.d { "Retrying stream for track $trackId using refreshed URL" }
            currentUrl = next
            attemptedRefresh = true
        }
    }

    private suspend fun respondWithUpstream(
        call: ApplicationCall,
        upstream: HttpResponse,
        trackId: String,
        requestMethod: HttpMethod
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
            call.respond(object : OutgoingContent.NoContent() {
                override val status: HttpStatusCode = upstream.status
                override val headers: Headers = downstreamHeaders.passthroughForPlayer()
                override val contentLength: Long? = downstreamContentLength
            })
            return
        }

        // Only the whole track can be cached: a 200, or a 206 that covers every byte (players ask for
        // `Range: bytes=0-`, and YouTube answers that with a 206). Other partial responses are never stored.
        val wholeFileRangeTotal = if (upstream.status == HttpStatusCode.PartialContent) {
            wholeFileRangeTotal(downstreamHeaders[HttpHeaders.ContentRange])
        } else {
            null
        }
        val wantsCache = requestMethod == HttpMethod.Get && isCachingEnabled() &&
                (upstream.status == HttpStatusCode.OK || wholeFileRangeTotal != null)
        // Two responses writing one file corrupt it (a prefetch and the player's own request can
        // overlap): only the first writes, the other just streams.
        val doCache = wantsCache && streamingMutex.withLock { cacheWriters.add(trackId) }
        if (wantsCache && !doCache) logger.d { "Track $trackId is already being cached; streaming without caching" }
        val cacheTrack = if (doCache) getTrackMetadata(trackId) else null
        val cacheFilename = if (cacheTrack != null) {
            cacheManager.resolveCacheFilename(cacheTrack, downstreamHeaders[HttpHeaders.ContentType])
        } else {
            null
        }
        val trackIdForCache = trackId
        // Released by whichever finally runs first, and only once: a second release could drop
        // the claim of another request that took over the track in between.
        var writerReleased = false
        val releaseWriter: suspend () -> Unit = {
            if (doCache) streamingMutex.withLock {
                if (!writerReleased) {
                    writerReleased = true
                    cacheWriters.remove(trackIdForCache)
                }
            }
        }
        val expectedLength = downstreamContentLength ?: wholeFileRangeTotal
        val cacheContentType = downstreamHeaders[HttpHeaders.ContentType] ?: "application/octet-stream"

        try {
            call.respond(object : OutgoingContent.WriteChannelContent() {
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

                    val cacheDirAndFile = runCatching {
                        val dir = cacheManager.resolveCacheDir()
                        fileSystem.createDirectories(dir)
                        // Written beside the final name and moved there once complete, so a cut-off download
                        // never replaces or truncates a cached file.
                        dir to (dir / "$cacheFilename.part".toPath())
                    }.onFailure { error ->
                        logger.w(error) { "Audio cache is unavailable; streaming without caching track $trackId" }
                    }.getOrNull()
                    val cacheFile = cacheDirAndFile?.second
                    val cacheSink = cacheFile?.let { path ->
                        runCatching { fileSystem.sink(path).buffer() }
                            .onFailure { error ->
                                logger.w(error) { "Could not open audio cache; streaming without caching track $trackId" }
                            }
                            .getOrNull()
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
                                    contentType = cacheContentType)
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
            })
        } finally {
            releaseWriter()
        }
    }

    private fun rewriteHlsManifest(
        manifest: String,
        baseUrl: String,
        serverUrl: String,
        trackId: String
    ): String {
        val manifestBase = baseUrl.substringBeforeLast('/')
        val lines = manifest.lines()
        val rewritten = lines.map { line ->
            when {
                line.isBlank() || line.startsWith("#") -> line
                line.startsWith("http") -> {
                    "${serverUrl}/segment/${trackId}?url=${encodeUrl(line)}"
                }
                else -> {
                    val absoluteUrl = if (line.startsWith("/")) {
                        val urlBase =
                            baseUrl.substringBefore("://") + "://" + baseUrl.substringAfter("://")
                                .substringBefore('/')
                        "$urlBase$line"
                    } else {
                        "$manifestBase/$line"
                    }
                    "${serverUrl}/segment/${trackId}?url=${encodeUrl(absoluteUrl)}"
                }
            }
        }
        return rewritten.joinToString("\n")
    }

    private fun rewriteDashManifest(
        manifest: String,
        baseUrl: String,
        serverUrl: String,
        trackId: String
    ): String {
        val manifestBase = baseUrl.substringBeforeLast('/')
        var rewritten = manifest

        val urlRegex = Regex("""(BaseURL|SegmentURL|Location)>([^<]+)""")
        rewritten = urlRegex.replace(rewritten) { match ->
            val tag = match.groupValues[1]
            val url = match.groupValues[2]
            val absoluteUrl = if (url.startsWith("http")) url else "$manifestBase/$url"
            "$tag>${serverUrl}/segment/${trackId}?url=${encodeUrl(absoluteUrl)}"
        }

        val srcRegex = Regex("""src="([^"]+)"""")
        rewritten = srcRegex.replace(rewritten) { match ->
            val url = match.groupValues[1]
            val absoluteUrl = if (url.startsWith("http")) url else "$manifestBase/$url"
            """src="${serverUrl}/segment/${trackId}?url=${encodeUrl(absoluteUrl)}"""
        }

        return rewritten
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
        headerName: String
    ) {
        request.headers.getAll(headerName)?.forEach { value ->
            builder.append(headerName, value)
        }
    }

    private fun upstreamHeadersToForward(upstream: HttpResponse): Headers {
        return HeadersBuilder().apply {
            upstream.headers.forEach { name, values ->
                values.forEach { value -> append(name, value) }
            }
        }.build()
    }

}

private val PLAYER_PASSTHROUGH_HEADERS = listOf(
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
    return HeadersBuilder().apply {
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
    val match = Regex("""bytes\s+0-(\d+)/(\d+)""", RegexOption.IGNORE_CASE)
        .matchEntire(contentRange?.trim() ?: return null) ?: return null
    val end = match.groupValues[1].toLongOrNull() ?: return null
    val total = match.groupValues[2].toLongOrNull() ?: return null
    return total.takeIf { it > 0 && end == it - 1 }
}

/** Whether a `Range` request header asks for the file from its first byte (`bytes=0-...`). */
internal fun wholeFileRangeRequest(range: String): Boolean =
    range.trim().removePrefix("bytes=").trim().startsWith("0-")

/**
 * Returns true strictly for loopback peer addresses (`127.0.0.0/8`, `::1`, `0:0:0:0:0:0:0:1`,
 * and IPv4-mapped IPv6 loopback `::ffff:127.0.0.0/8` / `0:0:0:0:0:ffff:127.0.0.0/8`).
 * Used to keep `StreamProxy` routes local-only whenever `LocalServer` binds `0.0.0.0`.
 */
internal fun isLoopbackHost(host: String): Boolean {
    val cleaned = host.trim()
        .removePrefix("[")
        .removeSuffix("]")
        .removePrefix("/")
        .substringBefore('%')
        .lowercase()
    if (cleaned.isEmpty()) return false
    if (cleaned == "localhost") return true
    if (isIpv4Loopback(cleaned)) return true
    if (cleaned == "::1" || cleaned == "0:0:0:0:0:0:0:1") return true
    if (cleaned.startsWith("::ffff:")) {
        val mapped = cleaned.removePrefix("::ffff:")
        if (isIpv4Loopback(mapped)) return true
        return isHexIpv4Loopback(mapped)
    }
    if (cleaned.startsWith("0:0:0:0:0:ffff:")) {
        val mapped = cleaned.removePrefix("0:0:0:0:0:ffff:")
        if (isIpv4Loopback(mapped)) return true
        return isHexIpv4Loopback(mapped)
    }
    // Check full/expanded IPv6 loopback (e.g. 0000:0000:0000:0000:0000:0000:0000:0001)
    if (':' in cleaned && '.' !in cleaned) {
        val expanded = expandIpv6Hextets(cleaned) ?: return false
        val isAllZeroExceptLastOne = (0..6).all { expanded[it] == 0 } && expanded[7] == 1
        if (isAllZeroExceptLastOne) return true
        val isMappedLoopback = (0..4).all { expanded[it] == 0 } &&
            expanded[5] == 0xFFFF &&
            (expanded[6] ushr 8) == 127
        if (isMappedLoopback) return true
    }
    return false
}

private fun isIpv4Loopback(candidate: String): Boolean {
    val parts = candidate.split('.')
    if (parts.size != 4) return false
    val octets = IntArray(4)
    for (i in 0 until 4) {
        val part = parts[i]
        if (part.isEmpty() || part.length > 3 || !part.all(Char::isDigit)) return false
        if (part.length > 1 && part[0] == '0') return false
        val value = part.toIntOrNull() ?: return false
        if (value !in 0..255) return false
        octets[i] = value
    }
    return octets[0] == 127
}

private fun isHexIpv4Loopback(mapped: String): Boolean {
    val parts = mapped.split(':')
    if (parts.size != 2) return false
    val hi = parts[0].takeIf { it.length in 1..4 }?.toIntOrNull(16) ?: return false
    val lo = parts[1].takeIf { it.length in 1..4 }?.toIntOrNull(16) ?: return false
    if (hi !in 0..0xFFFF || lo !in 0..0xFFFF) return false
    return (hi ushr 8) == 127
}

private fun expandIpv6Hextets(address: String): IntArray? {
    val doubleColonIdx = address.indexOf("::")
    if (doubleColonIdx != -1 && address.indexOf("::", doubleColonIdx + 2) != -1) return null
    val leftParts = if (doubleColonIdx == -1) {
        address.split(':')
    } else {
        val left = address.substring(0, doubleColonIdx)
        if (left.isEmpty()) emptyList() else left.split(':')
    }
    val rightParts = if (doubleColonIdx == -1) {
        emptyList()
    } else {
        val right = address.substring(doubleColonIdx + 2)
        if (right.isEmpty()) emptyList() else right.split(':')
    }
    val missing = if (doubleColonIdx == -1) 0 else 8 - (leftParts.size + rightParts.size)
    if (missing < 0 || (doubleColonIdx == -1 && leftParts.size != 8)) return null
    val result = IntArray(8)
    var idx = 0
    for (p in leftParts) {
        val v = p.takeIf { it.length in 1..4 }?.toIntOrNull(16) ?: return null
        result[idx++] = v
    }
    idx += missing
    for (p in rightParts) {
        val v = p.takeIf { it.length in 1..4 }?.toIntOrNull(16) ?: return null
        result[idx++] = v
    }
    return result
}
