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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.FileHandle
import okio.FileSystem
import okio.IOException
import okio.Path
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** [length] bytes at [offset] of [url]; the whole resource without a length. */
internal data class MediaPart(
    val url: String,
    val offset: Long = 0,
    val length: Long? = null,
    val durationMs: Long = 0,
)

/** Every byte of one rendition of a track, in playback order. */
internal data class SegmentPlan(
    val init: MediaPart?,
    val segments: List<MediaPart>,
    /** The only segment is a complete file: it is stored as it is. */
    val wholeFile: Boolean = false,
) {
    val parts: List<MediaPart> = listOfNotNull(init) + segments
}

/** Bytes `[start, end)`; [end] is null while the size of the resource is unknown. */
internal data class ByteSpan(
    val start: Long,
    val end: Long?,
)

/**
 * Collects segmented (DASH, HLS) tracks for the music cache while they play.
 *
 * Whatever the player fetches is kept, and given back when it asks again. Playing a track through
 * therefore downloads nothing extra. Only when the player has jumped over some parts are those
 * fetched in the background, and nothing ahead of the player ever is. When the listener moves on
 * to another track, the gaps are only filled if the end has arrived already: otherwise the track
 * can't be completed cheaply and what's missing isn't worth the data.
 *
 * Once every part is there, [store] gets the track as one file.
 */
internal class SegmentCache(
    private val fileSystem: FileSystem,
    private val directory: () -> Path,
    private val scope: CoroutineScope,
    /** Downloads a span of a url into the capture; may stop early, throws on failure. */
    private val download: suspend (url: String, span: ByteSpan, into: Capture, onProgress: suspend () -> Unit) -> Unit,
    /** Adds a track to the music cache; `write` fills the file and returns its content type. */
    private val store: suspend (track: MetadataTrack, write: (FileHandle) -> String) -> Unit,
    /** Seeking around and players probing a file settle within this time. */
    private val fillDelay: Duration = 2.seconds,
) {
    private val logger = Logger.withTag("SegmentCache")
    private val lock = Mutex()

    /** Most recently used last. */
    private val sessions = LinkedHashMap<String, Session>()
    private var latest: Session? = null
    private var nextId = 0

    private class Resource(
        val file: FileHandle,
    ) {
        /** Sorted, disjoint, non-adjacent. */
        var received = listOf<ByteSpan>()
        val inFlight = mutableSetOf<Capture>()
        var total: Long? = null
        var contentType: String? = null

        fun add(
            start: Long,
            end: Long,
        ) {
            if (end <= start) return
            val (touching, apart) = received.partition { it.start <= end && it.end!! >= start }
            received =
                (
                    apart +
                        ByteSpan(
                            minOf(start, touching.minOfOrNull { it.start } ?: start),
                            maxOf(end, touching.maxOfOrNull { it.end!! } ?: end),
                        )
                ).sortedBy { it.start }
        }

        fun endOf(part: MediaPart): Long? = part.length?.let { part.offset + it } ?: total

        /** What isn't here of [part], nor on its way if [orComing]. */
        fun missing(
            part: MediaPart,
            orComing: Boolean,
        ): List<ByteSpan> {
            val end = endOf(part)
            val have = received + if (orComing) inFlight.map { ByteSpan(it.position, it.end) } else emptyList()
            val gaps = mutableListOf<ByteSpan>()
            var at = part.offset
            for (span in have.sortedBy { it.start }) {
                if (end != null && at >= end) break
                if (span.start > at) gaps += ByteSpan(at, if (end == null) span.start else minOf(span.start, end))
                at = maxOf(at, span.end ?: return gaps)
            }
            if (end == null || at < end) gaps += ByteSpan(at, end)
            return gaps
        }
    }

    private inner class Session(
        val track: MetadataTrack,
        val dir: Path,
    ) {
        val plans = mutableListOf<SegmentPlan>()
        val stored = mutableSetOf<SegmentPlan>()
        val resources = mutableMapOf<String, Resource>()

        /** HLS: the only playlists that carry the track's audio, when a master playlist said so. */
        var playlists: Set<String>? = null

        /** The rendition the player is on, and where in it its latest request was. */
        var plan: SegmentPlan? = null
        var playingPart = 0
        var playingOffset = 0L
        var filler: Job? = null
        var failures = 0
        var closed = false
            private set

        /** Readers of the files outside of the lock: responses to the player and the joining. */
        private var readers = 0

        fun resource(url: String) =
            resources.getOrPut(url) {
                fileSystem.createDirectories(dir)
                Resource(fileSystem.openReadWrite(dir / resources.size.toString()))
            }

        fun isComplete(plan: SegmentPlan) = plan.parts.all { part -> resources[part.url]?.missing(part, orComing = false)?.isEmpty() == true }

        /** The next bytes worth downloading in the background, if any. */
        fun nextGap(): Pair<String, ByteSpan>? {
            val plan = plan?.takeIf { it !in stored && !closed && failures < MAX_FAILURES } ?: return null
            val last = plan.parts.last()
            val end =
                resources[last.url]?.let { resource ->
                    val until = resource.endOf(last)
                    resource.received
                        .lastOrNull { it.start < (until ?: Long.MAX_VALUE) && it.end!! > last.offset }
                        ?.takeIf { until != null && until - it.end!! <= MAX_UNREQUESTED_TAIL }
                        // Players look for an index at the end of a file before they play it: that is
                        // told from playing the end by where they went on, or by how much they read.
                        ?.takeIf {
                            !plan.wholeFile || playingOffset in it.start..<it.end!! ||
                                it.end!! - it.start >= until!! / MIN_PLAYED_END
                        }
                }
            val left = latest !== this
            if (left && end == null) return null
            plan.parts.forEachIndexed { index, part ->
                val resource = resources[part.url]
                if (resource == null && index >= playingPart && !left) return null
                val gaps = resource?.missing(part, orComing = true) ?: listOf(ByteSpan(part.offset, part.length?.let { part.offset + it }))
                for (gap in gaps) {
                    if (left || index < playingPart) return part.url to gap
                    // Players have no reason to ask for the last bytes of some files (old indexes).
                    if (part === last && end != null && gap.start >= end.end!!) return part.url to gap
                    if (index == playingPart && gap.start < playingOffset) {
                        return part.url to ByteSpan(gap.start, minOf(gap.end ?: playingOffset, playingOffset))
                    }
                }
            }
            return null
        }

        fun close() {
            closed = true
            filler?.cancel()
            if (readers == 0) delete()
        }

        /** Keeps the files until [release], even if the session is closed. Call with [lock] held. */
        fun retain() {
            readers++
        }

        suspend fun release() =
            withContext(NonCancellable) {
                lock.withLock { if (--readers == 0 && closed) delete() }
            }

        private fun delete() {
            resources.values.forEach { runCatching { it.file.close() } }
            runCatching { fileSystem.deleteRecursively(dir) }
        }
    }

    /** One response on its way: from the player's request or the background download. */
    inner class Capture internal constructor(
        private val session: Any,
        private val resource: Any,
        start: Long,
        end: Long?,
        private val background: Boolean,
    ) {
        val trackId: String get() = (session as Session).track.id
        internal var position = start
            private set
        internal var end = end
            private set
        private var active = false
        private var received = 0L

        /** Must be called with the response's headers before its bytes. */
        suspend fun begin(
            status: Int,
            contentRange: String?,
            contentLength: Long?,
            contentType: String?,
        ) = guarded {
            val resource = resource as Resource
            val range = contentRange?.let(CONTENT_RANGE::find)?.groupValues
            val total =
                when (status) {
                    200 -> contentLength
                    206 -> range?.get(3)?.toLongOrNull()
                    else -> null
                }
            if (status != 200 && (status != 206 || range == null)) return@guarded
            if (total != null && resource.total != null && resource.total != total) {
                resource.received = emptyList() // it was replaced upstream
            }
            resource.total = total ?: resource.total
            resource.contentType = contentType ?: resource.contentType
            position = range?.get(1)?.toLong() ?: 0
            end = range?.get(2)?.toLong()?.plus(1) ?: total
            active = true
        }

        suspend fun write(
            bytes: ByteArray,
            count: Int,
        ) {
            if (active) {
                guarded {
                    val resource = resource as Resource
                    resource.file.write(position, bytes, 0, count)
                    resource.add(position, position + count)
                    position += count
                    received += count
                }
            }
        }

        /** [complete]: the response ended by itself, rather than being cut off. */
        suspend fun finish(complete: Boolean) =
            withContext(NonCancellable) {
                guarded {
                    val resource = resource as Resource
                    resource.inFlight -= this@Capture
                    if (active && complete && resource.total == null && end == null) resource.total = position
                    active = false
                    session as Session
                    // One that brings nothing would be asked for forever.
                    if (background && (!complete || received == 0L)) session.failures++
                    advance(session)
                }
            }

        /** Storing is optional: a full disk or a closed session must never disturb playback. */
        private suspend fun guarded(block: () -> Unit) =
            lock.withLock {
                if ((session as Session).closed) {
                    active = false
                } else {
                    try {
                        block()
                    } catch (e: Exception) {
                        active = false
                        logger.w(e) { "Could not keep a segment of ${session.track.id}" }
                    }
                }
            }
    }

    /** Bytes of a request that are all here already. Must be [release]d. */
    class Stored internal constructor(
        private val file: FileHandle,
        val start: Long,
        val end: Long,
        val total: Long,
        val contentType: String?,
        val release: suspend () -> Unit,
    ) {
        /** Reads at [position] into [buffer]; -1 at the end. */
        fun read(
            position: Long,
            buffer: ByteArray,
        ): Int = if (position >= end) -1 else file.read(position, buffer, 0, minOf(buffer.size.toLong(), end - position).toInt())
    }

    sealed interface Request {
        class Hit(
            val stored: Stored,
        ) : Request

        class Miss(
            val capture: SegmentCache.Capture,
        ) : Request
    }

    /** Announces the renditions of a [track] the player is about to choose from. */
    suspend fun register(
        track: MetadataTrack,
        plans: List<SegmentPlan>,
    ) = lock.withLock {
        val session = session(track)
        session.plans += plans.filter { it.segments.isNotEmpty() && it !in session.plans }
    }

    /** Handles an HLS playlist of [track] that was fetched from [url]. */
    suspend fun registerPlaylist(
        track: MetadataTrack,
        url: String,
        playlist: HlsPlaylist,
    ) {
        when (playlist) {
            is HlsPlaylist.Master -> {
                lock.withLock { session(track).playlists = playlist.audio.takeIf { it.isNotEmpty() } }
            }

            is HlsPlaylist.Media -> {
                val carriesAudio = lock.withLock { session(track).playlists?.contains(url) ?: true }
                if (carriesAudio) register(track, listOf(playlist.plan))
            }

            HlsPlaylist.Unsupported -> {}
        }
    }

    private fun session(track: MetadataTrack): Session {
        val session =
            sessions.remove(track.id) ?: run {
                val root = directory()
                if (nextId == 0) runCatching { fileSystem.deleteRecursively(root) } // left by an earlier run
                Session(track, root / (nextId++).toString())
            }
        sessions[track.id] = session
        while (sessions.size > MAX_SESSIONS) {
            val oldest = sessions.entries.first { it.value !== latest }
            sessions.remove(oldest.key)
            oldest.value.close()
        }
        return session
    }

    /** The player asks for [url]. Null when it isn't part of a track that can be cached. */
    suspend fun request(
        trackId: String,
        url: String,
        rangeHeader: String?,
    ): Request? =
        lock.withLock {
            val session = sessions[trackId] ?: return null
            val range = rangeHeader?.let { RANGE.matchEntire(it.trim())?.groupValues ?: return null }
            val start = range?.get(1)?.toLong() ?: 0
            val end = range?.get(2)?.toLongOrNull()?.plus(1)

            fun find(plan: SegmentPlan) =
                plan.parts.indexOfFirst {
                    it.url == url && start >= it.offset && (it.length == null || start < it.offset + it.length)
                }
            val plan = session.plan?.takeIf { find(it) >= 0 } ?: session.plans.firstOrNull { find(it) >= 0 } ?: return null
            try {
                session.plan = plan
                session.playingPart = find(plan)
                session.playingOffset = start
                val previous = latest
                latest = session
                val resource = session.resource(url)
                val total = resource.total
                val until = if (total == null) null else minOf(end ?: total, total)
                val result =
                    if (until != null && start < until && resource.received.any { it.start <= start && it.end!! >= until }) {
                        Request.Hit(
                            Stored(resource.file, start, until, total!!, resource.contentType, session::release)
                                .also { session.retain() },
                        )
                    } else {
                        Request.Miss(Capture(session, resource, start, end, background = false).also { resource.inFlight += it })
                    }
                if (previous != null && previous !== session) advance(previous)
                advance(session)
                result
            } catch (e: IOException) {
                logger.w(e) { "Segment cache is unavailable" }
                null
            }
        }

    /** Stores the track if it is complete, or else sees to its gaps. Call with [lock] held. */
    private fun advance(session: Session) {
        val plan = session.plan ?: return
        if (session.closed || plan in session.stored) return
        if (session.isComplete(plan)) {
            session.stored += plan

            fun stored(part: MediaPart): StoredPart {
                val resource = session.resources.getValue(part.url)
                return StoredPart(resource.file, part.offset, resource.endOf(part)!! - part.offset, part.durationMs)
            }
            val init = plan.init?.let(::stored)
            val segments = plan.segments.map(::stored)
            val type = if (plan.wholeFile) session.resources.getValue(plan.segments.single().url).contentType else null
            session.retain()
            scope.launch {
                try {
                    save(session.track) { output ->
                        if (plan.wholeFile) {
                            copyWhole(segments.single(), output) ?: type ?: "application/octet-stream"
                        } else {
                            joinSegments(init, segments, output)
                        }
                    }
                } finally {
                    session.release()
                }
            }
        } else if (session.filler?.isActive != true && session.nextGap() != null) {
            session.filler = scope.launch { fill(session) }
        }
    }

    /**
     * Downloads all of [trackId] that isn't here yet, ahead of playing it. The parts are kept for
     * the player like any other. [onProgress] is called often; what it throws ends the download.
     */
    suspend fun prefetch(
        trackId: String,
        onProgress: suspend () -> Unit,
    ) {
        while (true) {
            val (url, span, capture) =
                lock.withLock {
                    val session = sessions[trackId] ?: return
                    val plan = session.plan ?: session.plans.firstOrNull() ?: return
                    session.plan = plan
                    if (session.closed || session.failures >= MAX_FAILURES || plan in session.stored) return
                    val (part, gap) =
                        plan.parts.firstNotNullOfOrNull { part ->
                            session
                                .resource(part.url)
                                .missing(part, orComing = true)
                                .firstOrNull()
                                ?.let { part to it }
                        } ?: return
                    val resource = session.resource(part.url)
                    val capture = Capture(session, resource, gap.start, gap.end, background = true)
                    resource.inFlight += capture
                    Triple(part.url, gap, capture)
                }
            var complete = false
            try {
                download(url, span, capture, onProgress)
                complete = true
            } finally {
                capture.finish(complete)
            }
        }
    }

    private suspend fun fill(session: Session) {
        delay(fillDelay)
        while (true) {
            val (url, span, capture) =
                lock.withLock {
                    // Ends the job inside the lock, so a gap that opens now starts a new one.
                    val gap = session.nextGap() ?: return session.run { filler = null }
                    val resource = session.resource(gap.first)
                    val capture = Capture(session, resource, gap.second.start, gap.second.end, background = true)
                    resource.inFlight += capture
                    Triple(gap.first, gap.second, capture)
                }
            var complete = false
            try {
                logger.d { "Fetching a skipped part of ${session.track.id}: $span" }
                download(url, span, capture) {}
                complete = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.d { "Could not fetch a skipped part of ${session.track.id}: ${e.message}" }
            } finally {
                capture.finish(complete)
            }
        }
    }

    private suspend fun save(
        track: MetadataTrack,
        write: (FileHandle) -> String,
    ) {
        try {
            store(track, write)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.w(e) { "Could not cache ${track.id}" }
        }
    }

    private fun copyWhole(
        part: StoredPart,
        output: FileHandle,
    ): String? {
        val buffer = ByteArray(256 * 1024)
        var type: String? = null
        var at = 0L
        while (at < part.length) {
            val read = part.file.read(part.offset + at, buffer, 0, minOf(buffer.size.toLong(), part.length - at).toInt())
            if (read <= 0) throw IOException("Stored track is cut off")
            if (at == 0L) type = sniffContentType(buffer.copyOf(read))
            output.write(at, buffer, 0, read)
            at += read
        }
        return type
    }

    private companion object {
        /** The current track, the next one (preloaded, crossfading) and the previous one. */
        const val MAX_SESSIONS = 3
        const val MAX_FAILURES = 3
        const val MAX_UNREQUESTED_TAIL = 64L * 1024

        /** The end of a single file has been played, not just looked at, from this fraction (1/n) of it. */
        const val MIN_PLAYED_END = 10
        val RANGE = Regex("""bytes=(\d+)-(\d*)""")
        val CONTENT_RANGE = Regex("""bytes (\d+)-(\d+)/(\d+|\*)""")
    }
}

/** What an HLS playlist means for the cache. */
internal sealed interface HlsPlaylist {
    /**
     * [audio]: the playlists of separate audio renditions; empty if the variants carry the audio.
     * [best]: the playlist with the best audio.
     */
    class Master(
        val audio: Set<String>,
        val best: String?,
    ) : HlsPlaylist

    class Media(
        val plan: SegmentPlan,
    ) : HlsPlaylist

    /** Live, encrypted, or pieced together from different streams. */
    data object Unsupported : HlsPlaylist
}

private fun isVideoOnly(codecs: String): Boolean {
    fun has(vararg names: String) = names.any { codecs.contains(it, ignoreCase = true) }
    return has("avc", "hvc", "hev", "vp8", "vp9", "av01", "mp4v") &&
        !has("mp4a", "ac-3", "ec-3", "opus", "vorbis", "flac", "mp3", "aac")
}

internal fun parseHlsPlaylist(
    text: String,
    resolve: (String) -> String,
): HlsPlaylist {
    val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }

    fun attribute(
        line: String,
        name: String,
    ) = Regex("""[:,]\s*$name=(?:"([^"]*)"|([^,]*))""").find(line)?.let { it.groupValues[1] + it.groupValues[2] }
    if (lines.any { it.startsWith("#EXT-X-STREAM-INF") }) {
        val audio =
            lines
                .filter { it.startsWith("#EXT-X-MEDIA:") && attribute(it, "TYPE") == "AUDIO" }
                .mapNotNull { line ->
                    attribute(line, "URI")?.takeIf { it.isNotBlank() }?.let { attribute(line, "GROUP-ID") to resolve(it) }
                }
        // Same choice as the desktop engine's.
        val best =
            lines
                .withIndex()
                .filter { (_, line) ->
                    line.startsWith("#EXT-X-STREAM-INF:") &&
                        (!isVideoOnly(attribute(line, "CODECS").orEmpty()) || audio.any { it.first == attribute(line, "AUDIO") })
                }.maxByOrNull { attribute(it.value, "BANDWIDTH")?.toLongOrNull() ?: 0 }
        val group = best?.let { attribute(it.value, "AUDIO") }
        return HlsPlaylist.Master(
            audio = audio.mapTo(mutableSetOf()) { it.second },
            best =
                audio.firstOrNull { group != null && it.first == group }?.second
                    ?: best?.let { lines.getOrNull(it.index + 1) }?.takeIf { !it.startsWith("#") }?.let(resolve),
        )
    }
    if ("#EXT-X-ENDLIST" !in lines) return HlsPlaylist.Unsupported

    var init: MediaPart? = null
    val segments = mutableListOf<MediaPart>()
    var elapsed = 0.0
    var duration = 0.0
    var range: String? = null

    /** `length[@offset]`; without an offset it follows the previous part of the same file. */
    fun part(
        url: String,
        range: String?,
        durationMs: Long,
    ): MediaPart? {
        if (range == null) return MediaPart(url, durationMs = durationMs)
        val length = range.substringBefore('@').toLongOrNull() ?: return null
        val offset =
            if ('@' in range) {
                range.substringAfter('@').toLongOrNull()
            } else {
                segments.lastOrNull()?.takeIf { it.url == url }?.let { last -> last.length?.let { last.offset + it } }
            }
        return offset?.let { MediaPart(url, it, length, durationMs) }
    }
    for (line in lines) {
        when {
            line.startsWith("#EXT-X-KEY:") && attribute(line, "METHOD") != "NONE" -> {
                return HlsPlaylist.Unsupported
            }

            line == "#EXT-X-DISCONTINUITY" || line == "#EXT-X-GAP" -> {
                return HlsPlaylist.Unsupported
            }

            line.startsWith("#EXT-X-MAP:") -> {
                val url = attribute(line, "URI") ?: return HlsPlaylist.Unsupported
                val map = part(resolve(url), attribute(line, "BYTERANGE"), 0) ?: return HlsPlaylist.Unsupported
                if ((init != null && init != map) || segments.isNotEmpty()) return HlsPlaylist.Unsupported
                init = map
            }

            line.startsWith("#EXTINF:") -> {
                duration = line
                    .substringAfter(':')
                    .substringBefore(',')
                    .trim()
                    .toDoubleOrNull() ?: 0.0
            }

            line.startsWith("#EXT-X-BYTERANGE:") -> {
                range = line.substringAfter(':').trim()
            }

            !line.startsWith("#") -> {
                // From the running total: rounding each one would drift.
                val start = (elapsed * 1000).toLong()
                elapsed += duration
                segments += part(resolve(line), range, (elapsed * 1000).toLong() - start) ?: return HlsPlaylist.Unsupported
                range = null
            }
        }
    }
    return if (segments.isEmpty()) HlsPlaylist.Unsupported else HlsPlaylist.Media(SegmentPlan(init, segments))
}
