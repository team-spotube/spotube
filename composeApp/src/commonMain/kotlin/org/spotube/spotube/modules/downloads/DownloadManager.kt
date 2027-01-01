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

package org.spotube.spotube.modules.downloads

import uniffi.compose_app.readAudioMetadata
import org.spotube.spotube.core.network.HttpClientFactory
import co.touchlab.kermit.Logger
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.paths.Paths
import org.spotube.spotube.modules.library.local_tracks.media.LocalTrackTags
import org.spotube.spotube.modules.library.local_tracks.media.saveDownloadedTrackTags
import io.github.vinceglb.filekit.PlatformFile
import org.spotube.spotube.core.server.StreamInfo
import org.spotube.spotube.core.server.StreamRequest
import org.spotube.spotube.core.server.StreamingUrlRepository
import org.spotube.spotube.core.server.urlSummary
import org.spotube.plugin_interfaces.plugin_apis.audio.StreamProtocol
import org.spotube.spotube.modules.settings.SettingsRepository
import org.spotube.spotube.modules.settings.DownloadFolderLocation
import org.spotube.spotube.modules.settings.downloadFolderPath
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.head
import io.ktor.client.request.headers
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentLength
import io.ktor.http.isSuccess
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.readRemaining
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.spotube.spotube.modules.settings.sections.normalizedForDownload
import org.spotube.spotube.modules.settings.sections.resolveQuality
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.io.readByteArray
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.SYSTEM
import okio.buffer
import okio.use
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Clock
import org.spotube.spotube.core.i18n.getString
import spotube.composeapp.generated.resources.*

data class DownloadItem(
    val id: String,
    val title: String,
    val artists: String,
    val album: String?,
    val status: DownloadStatus = DownloadStatus.Queued,
    val progress: Float = 0f,
    val totalBytes: Long = 0L,
    val downloadedBytes: Long = 0L,
    val errorMessage: String? = null,
    /** Where the finished file was saved (path or content URI), so it can be checked later. */
    val savedLocation: String? = null,
    /** Whether lyrics were saved with the file; null while that is not known yet. */
    val lyricsSaved: Boolean? = null,
    val track: MetadataTrack? = null)

sealed interface DownloadStatus {
    data object Queued : DownloadStatus
    data object Downloading : DownloadStatus
    data object Completed : DownloadStatus
    data class Failed(val error: String) : DownloadStatus
    data object Cancelled : DownloadStatus
}

internal fun DownloadStatus.sortOrder(): Int = when (this) {
    DownloadStatus.Downloading -> 0
    DownloadStatus.Queued -> 1
    is DownloadStatus.Failed -> 2
    DownloadStatus.Cancelled -> 3
    DownloadStatus.Completed -> 4
}

internal val DownloadItemComparator: Comparator<DownloadItem> =
    compareBy<DownloadItem>(
        { it.status.sortOrder() },
        { it.title.lowercase() },
        { it.artists.lowercase() },
        { it.id }
    )

class DownloadManager(
    private val settingsRepository: SettingsRepository,
    private val paths: Paths,
    private val streamingUrlRepository: StreamingUrlRepository,
    private val httpClientFactory: HttpClientFactory,
    /** Returns whether lyrics were found and saved. */
    private val saveLyrics: suspend (track: MetadataTrack, location: String, fileName: String, fileDurationMs: Long) -> Boolean,
    private val onDownloadSaved: () -> Unit
) {
    companion object {
        const val MAX_CONCURRENT_DOWNLOADS = 4
        private const val SEGMENT_COUNT = 4
        private const val ATTEMPTS = 3
        private const val CHUNK_SIZE = 64 * 1024
    }

    @OptIn(ExperimentalAtomicApi::class)
    private val enqueueSequence = AtomicLong(0L)

    private val logger = Logger.withTag("DownloadManager")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val fileSystem = FileSystem.SYSTEM
    private val queueMutex = Mutex()

    private val httpClient by lazy {
        httpClientFactory.create {
            install(HttpTimeout) {
                requestTimeoutMillis = 300_000
                connectTimeoutMillis = 30_000
            }
            expectSuccess = false
        }
    }

    private val downloadsMap = MutableStateFlow<Map<String, DownloadItem>>(emptyMap())

    val downloadsFlow: StateFlow<List<DownloadItem>> = downloadsMap
        .map { map -> map.values.toList() }
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Where downloads are saved right now, including private app storage when selected. */
    val downloadFolder: StateFlow<String> = settingsRepository.userSettings
        .map { it.downloadFolderPath(paths) }
        .stateIn(scope, SharingStarted.Eagerly, paths.getUserDownloadsDirPath())

    private val activeJobs = mutableMapOf<String, Job>()

    @OptIn(ExperimentalAtomicApi::class)
    fun enqueue(track: MetadataTrack) {
        val timestamp = Clock.System.now().toEpochMilliseconds()
        val seq = enqueueSequence.addAndFetch(1L)
        val id = "${track.id}_${timestamp}_$seq"
        val artistNames = track.artists.joinToString(", ") { it.name }

        val item = DownloadItem(
            id = id,
            title = track.title,
            artists = artistNames,
            album = track.album?.title,
            track = track)

        downloadsMap.update { it + (id to item) }
        val settings = settingsRepository.userSettings.value
        logger.i {
            "[Download $id] enqueued '${track.title}' by $artistNames (track=${track.id}) " +
                "downloadPrefs=${settings.downloadMusicFormat.codec}/${settings.downloadMusicFormat.container} " +
                "${settings.downloadMusicQuality} streamingPrefs=${settings.streamingMusicFormat.codec}/" +
                "${settings.streamingMusicFormat.container} ${settings.streamingMusicQuality} folder=${downloadFolder.value}"
        }
        scope.launch { processQueue() }
    }

    /**
     * Whether a finished download's file is still where it was saved. A Completed item whose file was deleted since
     * is dropped from the list, so the track can be downloaded again. An unknown location counts as present.
     */
    suspend fun verifyCompleted(id: String): Boolean {
        val item = downloadsMap.value[id] ?: return false
        if (item.status != DownloadStatus.Completed) return true
        val location = item.savedLocation ?: return true
        val present = withContext(Dispatchers.Default) { downloadedFileExists(location) }
        if (!present) downloadsMap.update { it - id }
        return present
    }

    fun cancel(id: String) {
        scope.launch {
            queueMutex.withLock {
                activeJobs.remove(id)?.cancel()
            }
            downloadsMap.update { map ->
                map[id]?.let { item ->
                    map + (id to item.copy(status = DownloadStatus.Cancelled))
                } ?: map
            }
            cleanupTempFiles(id)
            processQueue()
        }
    }

    fun retry(id: String) {
        val item = downloadsMap.value[id] ?: return
        if (item.status !is DownloadStatus.Failed && item.status != DownloadStatus.Cancelled) return

        downloadsMap.update { map ->
            map + (id to item.copy(
                status = DownloadStatus.Queued,
                progress = 0f,
                downloadedBytes = 0L,
                errorMessage = null))
        }
        scope.launch { processQueue() }
    }

    fun remove(id: String) {
        cancel(id)
        downloadsMap.update { it - id }
    }

    fun clearCompleted() {
        downloadsMap.update { map ->
            map.filter { it.value.status != DownloadStatus.Completed }
        }
    }

    private suspend fun processQueue() {
        queueMutex.withLock {
            while (true) {
                val activeCount = activeJobs.values.count { it.isActive }
                if (activeCount >= MAX_CONCURRENT_DOWNLOADS) break

                val nextItem =
                    downloadsMap.value.values.firstOrNull { it.status == DownloadStatus.Queued }
                        ?: break

                val id = nextItem.id
                downloadsMap.update { map ->
                    map + (id to nextItem.copy(status = DownloadStatus.Downloading))
                }

                val job = scope.launch { executeDownload(nextItem) }
                activeJobs[id] = job
            }
        }
    }

    private suspend fun executeDownload(item: DownloadItem) {
        try {
            val track = item.track ?: run {
                logger.e { "Download item has no track metadata" }
                val noMetadataMessage = getString(Res.string.downloads_error_no_metadata)
                downloadsMap.update { map ->
                    map[item.id]?.let {
                        map + (item.id to it.copy(
                            status = DownloadStatus.Failed(noMetadataMessage),
                            errorMessage = noMetadataMessage))
                    } ?: map
                }
                return
            }

            logger.i { "[Download ${item.id}] resolving stream for '${track.title}'" }
            val settings = settingsRepository.userSettings.value
            // A saved MP3/FLAC choice (never producible) means the nearest real format.
            val downloadFormat = settings.downloadMusicFormat.normalizedForDownload()
            val request = StreamRequest(
                format = downloadFormat,
                quality = downloadFormat.resolveQuality(settings.downloadMusicQuality),
                // A manifest URL would be saved as-is instead of the audio it points to.
                progressiveOnly = true)
            val tempDir = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "spotube_downloads".toPath()
            fileSystem.createDirectories(tempDir)
            val targetFolder = settings.downloadFolderPath(paths)

            // A refused address is asked for again: first a fresh one, then the one playback uses.
            var attempt = 0
            var fetched: Fetched? = null
            var refusal: DownloadException? = null
            while (fetched == null && attempt < ATTEMPTS) {
                val streamInfo = when (attempt) {
                    0 -> streamingUrlRepository.resolveStreamInfo(track, request = request)
                    1 -> streamingUrlRepository.resolveStreamInfo(track, forceRefresh = true, request = request)
                    else -> streamingUrlRepository.resolveStreamInfo(track)
                        ?.takeIf { it.protocol == StreamProtocol.PROGRESSIVE }
                }
                if (streamInfo == null) {
                    if (attempt == 0) break
                    attempt++
                    continue
                }
                try {
                    fetched = fetch(item, streamInfo, tempDir, segmented = attempt == 0)
                } catch (e: DownloadException) {
                    if (!e.refused) throw e
                    logger.w { "[Download ${item.id}] attempt ${attempt + 1} was refused: ${e.message}" }
                    refusal = e
                    cleanupTempFiles(item.id)
                    downloadsMap.update { map ->
                        map[item.id]?.let { map + (item.id to it.copy(progress = 0f, downloadedBytes = 0L)) } ?: map
                    }
                }
                attempt++
            }
            if (fetched == null) {
                refusal?.let { throw it }
                logger.w { "Could not resolve stream URL for ${track.title}" }
                val unresolvedStatus = getString(Res.string.downloads_error_stream_unresolved_short)
                val unresolvedMessage = getString(Res.string.downloads_error_stream_unresolved)
                downloadsMap.update { map ->
                    map[item.id]?.let {
                        map + (item.id to it.copy(
                            status = DownloadStatus.Failed(unresolvedStatus),
                            errorMessage = unresolvedMessage))
                    } ?: map
                }
                return
            }

            val (streamInfo, stagedPath, totalSize) = fetched
            val filename = buildFilename(item, streamInfo)
            val extension = fileExtension(streamInfo)

            val writtenBytes = fileSystem.metadataOrNull(stagedPath)?.size
            logger.i { "[Download ${item.id}] staged $stagedPath ($writtenBytes bytes, expected $totalSize)" }
            if (totalSize > 0 && writtenBytes != null && writtenBytes != totalSize) {
                logger.w { "[Download ${item.id}] SIZE MISMATCH: wrote $writtenBytes bytes, server reported $totalSize" }
            }

            // Write native metadata & cover art onto the local staged file BEFORE copying to the
            // destination so SAF content:// folders on Android also receive embedded tags (#3238, #3243).
            applyMetadata(item, stagedPath.name, tempDir)

            // The audio that was fetched can be longer or shorter than the track's listed length.
            val fileDurationMs = runCatching { readAudioMetadata(stagedPath.toString()).durationMs }.getOrDefault(0L)

            val savedLocation = saveDownloadFile(
                sourceFile = stagedPath,
                targetFolder = targetFolder,
                filename = filename,
                mimeType = mimeTypeForExtension(extension)
            )
            // If native tagging fell back to a sidecar on a regular filesystem destination, move it too.
            val stagedSidecar = tempDir / ".${stagedPath.name}.spotube-tags.json".toPath()
            if (fileSystem.exists(stagedSidecar)) {
                if (!targetFolder.startsWith("content:")) {
                    runCatching {
                        val targetDir = targetFolder.toPath()
                        fileSystem.copy(stagedSidecar, targetDir / ".$filename.spotube-tags.json".toPath())
                    }
                }
                runCatching { fileSystem.delete(stagedSidecar) }
            }
            runCatching { fileSystem.delete(stagedPath) }

            // Publish public/custom downloads to Android's media library. App-private downloads
            // are indexed by Spotube's own local media scanner and should stay out of public media.
            val appPrivateDownload = settings.overloadedDownloadFolder.isNullOrBlank() &&
                (settings.downloadFolderLocation == DownloadFolderLocation.APP_DATA ||
                    settings.downloadFolderLocation == DownloadFolderLocation.APP_CACHE)
            if (appPrivateDownload || savedLocation.startsWith("content:")) {
                onDownloadSaved()
            } else {
                // Refresh now (the folder scan sees the file) and again once the media library has it.
                onDownloadSaved()
                addToMediaLibrary(savedLocation, onDownloadSaved)
            }
            logger.i { "[Download ${item.id}] completed '${item.title}' -> $savedLocation" }

            // On its own job: a slow or missing lyrics source must not hold the download or its slot.
            scope.launch {
                val saved = try {
                    saveLyrics(track, savedLocation, filename, fileDurationMs)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.w(e) { "[Download ${item.id}] lyrics were not saved for '${item.title}'" }
                    false
                }
                logger.i { "[Download ${item.id}] offline lyrics saved=$saved" }
                downloadsMap.update { map ->
                    map[item.id]?.let { map + (item.id to it.copy(lyricsSaved = saved)) } ?: map
                }
            }

            downloadsMap.update { map ->
                map[item.id]?.let {
                    map + (item.id to it.copy(
                        status = DownloadStatus.Completed, progress = 1f, savedLocation = savedLocation))
                } ?: map
            }
        } catch (e: CancellationException) {
            logger.i { "[Download ${item.id}] cancelled" }
            downloadsMap.update { map ->
                map[item.id]?.let {
                    map + (item.id to it.copy(status = DownloadStatus.Cancelled))
                } ?: map
            }
            throw e
        } catch (e: Exception) {
            logger.e(e) { "[Download ${item.id}] FAILED '${item.title}': ${e.message}" }
            val failureMessage = e.message ?: getString(Res.string.common_unknown_error)
            downloadsMap.update { map ->
                map[item.id]?.let {
                    map + (item.id to it.copy(
                        status = DownloadStatus.Failed(failureMessage),
                        errorMessage = e.message))
                } ?: map
            }
        } finally {
            cleanupTempFiles(item.id)
            queueMutex.withLock {
                activeJobs.remove(item.id)
            }
            processQueue()
        }
    }

    private suspend fun executeMultiSegmentDownload(
        url: String,
        outputPath: Path,
        item: DownloadItem,
        tempDir: Path,
        totalSize: Long) {
        val segmentSize = totalSize / SEGMENT_COUNT
        val segments = (0 until SEGMENT_COUNT).map { i ->
            val start = i * segmentSize
            val end = if (i == SEGMENT_COUNT - 1) totalSize - 1 else (i + 1) * segmentSize - 1
            Segment(index = i, start = start, end = end)
        }

        val segmentFiles = segments.map { segment ->
            tempDir / "${item.id}_seg${segment.index}.tmp"
        }

        coroutineScope {
            segments.mapIndexed { index, segment ->
                async {
                    downloadSegment(url, item, segment, segmentFiles[index], totalSize)
                }
            }.awaitAll()
        }

        fileSystem.sink(outputPath).buffer().use { sink ->
            for (segmentFile in segmentFiles) {
                fileSystem.source(segmentFile).buffer().use { source ->
                    sink.writeAll(source)
                }
            }
        }

        segmentFiles.forEach { fileSystem.delete(it) }
    }

    private suspend fun downloadSegment(
        url: String,
        item: DownloadItem,
        segment: Segment,
        outputPath: Path,
        totalSize: Long) {
        httpClient.prepareGet(url) {
            headers {
                append(HttpHeaders.Range, "bytes=${segment.start}-${segment.end}")
            }
        }.execute { response ->
            logger.d {
                "[Download ${item.id}] segment ${segment.index} bytes=${segment.start}-${segment.end} -> " +
                    "HTTP ${response.status.value} type=${response.headers[HttpHeaders.ContentType]} " +
                    "range=${response.headers[HttpHeaders.ContentRange]}"
            }
            // expectSuccess = false, so without these checks an error page, or the whole file once per
            // segment (a 200 to a range request), would be written into the "audio" file.
            if (!response.status.isSuccess()) {
                logger.w { "[Download ${item.id}] segment ${segment.index} got HTTP ${response.status}" }
                throw httpFailure(response.status)
            }
            if (response.status != HttpStatusCode.PartialContent) {
                logger.w { "[Download ${item.id}] segment ${segment.index} got ${response.status} instead of 206; range ignored" }
                throw DownloadException(getString(Res.string.downloads_error_range_ignored))
            }
            streamChannelToFile(response.bodyAsChannel(), outputPath, item.id, totalSize)
        }
    }

    private data class Fetched(val info: StreamInfo, val path: Path, val totalSize: Long)

    private suspend fun fetch(item: DownloadItem, info: StreamInfo, tempDir: Path, segmented: Boolean): Fetched {
        logResolvedStream(item, info)
        val stagedPath = tempDir / "${item.id}_staged.${fileExtension(info)}".toPath()
        val (totalSize, supportsRanges) = probeUrl(item.id, info.url)
        if (segmented && totalSize > 0 && supportsRanges) {
            logger.i { "[Download ${item.id}] multi-segment download ($SEGMENT_COUNT segments, $totalSize bytes)" }
            executeMultiSegmentDownload(info.url, stagedPath, item, tempDir, totalSize)
        } else {
            logger.i { "[Download ${item.id}] single-connection download (size=$totalSize ranges=$supportsRanges)" }
            executeRangedDownload(info.url, stagedPath, item)
        }
        return Fetched(info, stagedPath, totalSize)
    }

    private suspend fun executeRangedDownload(url: String, outputPath: Path, item: DownloadItem) {
        fileSystem.sink(outputPath).buffer().use { sink ->
            httpClient.downloadInRanges(
                url,
                check = { response ->
                    if (!response.status.isSuccess()) {
                        logger.w { "[Download ${item.id}] GET got HTTP ${response.status}" }
                        throw httpFailure(response.status)
                    }
                    rejectVideo(item.id, response.headers[HttpHeaders.ContentType])
                },
            ) { bytes, count, total ->
                sink.write(bytes, 0, count)
                updateProgress(item.id, count.toLong(), total)
            }
        }
    }

    private suspend fun httpFailure(status: HttpStatusCode) = DownloadException(
        getString(Res.string.downloads_error_http, status.value),
        refused = status == HttpStatusCode.Forbidden || status == HttpStatusCode.Gone)

    private suspend fun streamChannelToFile(
        channel: io.ktor.utils.io.ByteReadChannel,
        outputPath: Path,
        itemId: String,
        totalSize: Long
    ) {
        val buffer = ByteArray(CHUNK_SIZE)
        fileSystem.sink(outputPath).buffer().use { sink ->
            while (true) {
                val read = channel.readAvailable(buffer, 0, buffer.size)
                if (read < 0) break
                if (read == 0) continue
                sink.write(buffer, 0, read)
                updateProgress(itemId, read.toLong(), totalSize)
            }
        }
    }

    private fun updateProgress(id: String, bytesJustRead: Long, totalSize: Long) {
        downloadsMap.update { map ->
            map[id]?.let { current ->
                val newDownloaded = current.downloadedBytes + bytesJustRead
                val progress = if (totalSize > 0) {
                    (newDownloaded.toFloat() / totalSize.toFloat()).coerceIn(0f, 1f)
                } else 0f
                map + (id to current.copy(
                    progress = progress,
                    downloadedBytes = newDownloaded,
                    totalBytes = totalSize))
            } ?: map
        }
    }

    private suspend fun probeUrl(id: String, url: String): Pair<Long, Boolean> {
        return try {
            val response = httpClient.head(url)
            val contentLength = response.contentLength() ?: 0L
            val acceptRanges = response.headers[HttpHeaders.AcceptRanges]
            val supportsRanges = acceptRanges?.equals("bytes", ignoreCase = true) == true
            val contentType = response.headers[HttpHeaders.ContentType]
            logger.i {
                "[Download $id] HEAD -> HTTP ${response.status.value} type=$contentType " +
                    "length=$contentLength acceptRanges=$acceptRanges"
            }
            if (!response.status.isSuccess()) return Pair(0L, false)
            rejectVideo(id, contentType)
            Pair(contentLength, supportsRanges)
        } catch (e: DownloadException) {
            throw e
        } catch (e: Exception) {
            logger.w(e) { "[Download $id] HEAD request failed, falling back to single connection" }
            Pair(0L, false)
        }
    }

    /**
     * Some sources only offer muxed video (e.g. NewPipe falls back to video streams when a video
     * has no audio-only ones). Saving that as a "song" is worse than failing with a clear reason.
     */
    private suspend fun rejectVideo(id: String, contentType: String?) {
        if (contentType?.startsWith("video/", ignoreCase = true) == true) {
            logger.w { "[Download $id] server says this is VIDEO ($contentType), not audio; failing download" }
            throw DownloadException(getString(Res.string.downloads_error_video_only))
        }
    }

    private fun logResolvedStream(item: DownloadItem, info: StreamInfo) {
        val settings = settingsRepository.userSettings.value
        val wanted = settings.downloadMusicFormat
        logger.i {
            "[Download ${item.id}] resolved stream codec=${info.codec} container=${info.container} " +
                "protocol=${info.protocol} ${urlSummary(info.url)}"
        }
        if (info.protocol != StreamProtocol.PROGRESSIVE) {
            logger.w {
                "[Download ${item.id}] stream is a ${info.protocol} MANIFEST; a plain GET saves the manifest, not audio"
            }
        }
        if (!info.codec.equals(wanted.codec, ignoreCase = true) || !info.container.equals(wanted.container, ignoreCase = true)) {
            logger.w {
                "[Download ${item.id}] FORMAT FALLBACK: download setting is ${wanted.codec}/${wanted.container} " +
                    "${settings.downloadMusicQuality}, but the closest downloadable stream offered is ${info.codec}/${info.container}"
            }
        }
    }

    private suspend fun applyMetadata(item: DownloadItem, filename: String, downloadDir: Path) {
        val filePath = downloadDir / filename.toPath()
        if (!fileSystem.exists(filePath)) {
            logger.w { "[Download ${item.id}] skipping metadata: $filePath does not exist" }
            return
        }
        logger.d { "[Download ${item.id}] writing metadata to $filePath" }

        val track = item.track ?: return

        val coverBytes = try {
            val thumbnail = (track.thumbnails.orEmpty().ifEmpty { track.album?.thumbnails.orEmpty() })
                .maxByOrNull { it.width.toLong() * it.height }
            if (thumbnail != null) {
                httpClient.prepareGet(thumbnail.url).execute { response ->
                    if (!response.status.isSuccess()) return@execute null
                    val maxCoverBytes = 8L * 1024 * 1024
                    val packet = response.bodyAsChannel().readRemaining(maxCoverBytes + 1)
                    try {
                        packet.readByteArray().takeIf { it.size <= maxCoverBytes }
                    } finally {
                        packet.close()
                    }
                }
            } else {
                null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.w(e) { "Failed to download cover art for ${item.title}" }
            null
        }

        val releaseYear = track.album?.releaseDate?.let { raw ->
            Regex("""\b(\d{4})\b""").find(raw)?.groupValues?.getOrNull(1)?.toIntOrNull()
        }

        try {
            saveDownloadedTrackTags(PlatformFile(downloadDir.toString()), PlatformFile(filePath.toString()),
                LocalTrackTags(item.title, track.artists.joinToString("; ") { it.name },
                    item.album.orEmpty(), track.durationMs, track.trackNumber, track.discNumber, coverBytes, releaseYear))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.w(e) { "[Download ${item.id}] failed to write audio metadata for ${item.title}" }
        }
    }

    private fun cleanupTempFiles(id: String) {
        try {
            val tempDir = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "spotube_downloads".toPath()
            if (fileSystem.exists(tempDir)) {
                fileSystem.list(tempDir).forEach { file ->
                    if (file.name.startsWith(id)) {
                        fileSystem.delete(file)
                    }
                }
            }
        } catch (e: Exception) {
            logger.w(e) { "Failed to cleanup temp files for $id" }
        }
    }

    private fun buildFilename(downloadItem: DownloadItem, streamInfo: StreamInfo): String {
        val safeTitle = downloadItem.title.sanitizeFilename()
        val safeArtist = downloadItem.artists.sanitizeFilename()
        val extension = fileExtension(streamInfo)
        return "$safeArtist - $safeTitle.$extension"
    }

    /** AAC in an MP4 container is audio-only, so give it the audio extension players expect. */
    private fun fileExtension(info: StreamInfo): String =
        if (info.codec.equals("aac", ignoreCase = true) && info.container.equals("mp4", ignoreCase = true)) "m4a"
        else info.container

    private fun mimeTypeForExtension(extension: String): String = when (extension.lowercase()) {
        "m4a", "mp4" -> "audio/mp4"
        "mp3" -> "audio/mpeg"
        "webm" -> "audio/webm"
        "ogg", "opus" -> "audio/ogg"
        "flac" -> "audio/flac"
        "wav" -> "audio/wav"
        "aac" -> "audio/aac"
        else -> "audio/*"
    }

    private fun String.sanitizeFilename(): String {
        return this.replace(Regex("[^a-zA-Z0-9.\\-_' ]"), "_").take(200)
    }

    private data class Segment(val index: Int, val start: Long, val end: Long)
}

/** A download failure whose [message] is already localized and safe to show the user. */
private class DownloadException(message: String, val refused: Boolean = false) : Exception(message)
