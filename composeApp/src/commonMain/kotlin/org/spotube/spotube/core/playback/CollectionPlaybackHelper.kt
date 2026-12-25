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

package org.spotube.spotube.core.playback

import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationResult
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationStrategy
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.QueueCollectionEntry
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.audioplayer.TrackPreloader
import org.spotube.spotube.modules.album.AlbumRepository
import org.spotube.spotube.modules.artist.ArtistRepository
import org.spotube.spotube.modules.blacklist.BlacklistRepository
import org.spotube.spotube.modules.playlist.PlaylistRepository
import org.spotube.spotube.modules.saved_tracks.SavedTracksRepository
import org.spotube.spotube.core.remote.RemoteCollectionType
import kotlin.random.Random

class CollectionPlaybackHelper(
    private val albumRepository: AlbumRepository,
    private val playlistRepository: PlaylistRepository,
    private val savedTracksRepository: SavedTracksRepository,
    private val artistRepository: ArtistRepository,
    private val audioPlayerQueue: AudioPlayerQueue,
    private val blacklistRepository: BlacklistRepository,
    private val trackPreloader: TrackPreloader? = null) {
    suspend fun playAlbum(albumId: String, shuffle: Boolean = false) {
        if (!shuffle && audioPlayerQueue.isAlbumPlaying(albumId)) return
        playPaginatedCollection(
            collectionEntry = QueueCollectionEntry.Album(albumId),
            shuffle = shuffle,
            fetchPage = { pagination -> albumRepository.getAlbumTracks(albumId, pagination) })
    }

    suspend fun addAlbumToQueue(albumId: String) {
        addPaginatedCollectionToQueue(
            collectionEntry = QueueCollectionEntry.Album(albumId),
            fetchPage = { pagination -> albumRepository.getAlbumTracks(albumId, pagination) })
    }

    suspend fun playAlbumNext(albumId: String) {
        playPaginatedCollectionNext(
            fetchPage = { pagination -> albumRepository.getAlbumTracks(albumId, pagination) })
    }

    suspend fun playAlbumFromTrack(albumId: String, track: MetadataTrack) {
        playPaginatedCollectionFromTrack(
            collectionEntry = QueueCollectionEntry.Album(albumId),
            track = track,
            fetchPage = { pagination -> albumRepository.getAlbumTracks(albumId, pagination) })
    }

    suspend fun playPlaylist(playlistId: String, shuffle: Boolean = false) {
        if (!shuffle && audioPlayerQueue.isPlaylistPlaying(playlistId)) return
        playPaginatedCollection(
            collectionEntry = QueueCollectionEntry.Playlist(playlistId),
            shuffle = shuffle,
            fetchPage = { pagination -> playlistRepository.getPlaylistTracks(playlistId, pagination) })
    }

    suspend fun addPlaylistToQueue(playlistId: String) {
        addPaginatedCollectionToQueue(
            collectionEntry = QueueCollectionEntry.Playlist(playlistId),
            fetchPage = { pagination -> playlistRepository.getPlaylistTracks(playlistId, pagination) })
    }

    suspend fun playPlaylistNext(playlistId: String) {
        playPaginatedCollectionNext(
            fetchPage = { pagination -> playlistRepository.getPlaylistTracks(playlistId, pagination) })
    }

    suspend fun playPlaylistFromTrack(playlistId: String, track: MetadataTrack) {
        playPaginatedCollectionFromTrack(
            collectionEntry = QueueCollectionEntry.Playlist(playlistId),
            track = track,
            fetchPage = { pagination -> playlistRepository.getPlaylistTracks(playlistId, pagination) })
    }

    suspend fun playSavedTracks(shuffle: Boolean = false) {
        if (!shuffle && audioPlayerQueue.isSavedTracksPlaying()) return
        playPaginatedCollection(
            collectionEntry = QueueCollectionEntry.SavedTracks,
            shuffle = shuffle,
            fetchPage = { pagination -> savedTracksRepository.getSavedTracks(pagination) })
    }

    suspend fun playArtistTopTracks(artistId: String) {
        val entries = fetchArtistTopTracks(artistId)
        if (entries.isNotEmpty()) {
            (entries.firstOrNull() as? QueueEntry.StreamingTrack)?.track?.let { trackPreloader?.warmTrack(it) }
            audioPlayerQueue.load(
                entries = entries,
                autoPlay = true,
                startPosition = 0,
                collectionEntry = null)
        }
    }

    suspend fun playArtistTopTracksFromTrack(artistId: String, track: MetadataTrack) {
        trackPreloader?.warmTrack(track)
        val entries = fetchArtistTopTracks(artistId)
        if (entries.isEmpty()) return

        when (val start = planStartFromTrack(audioPlayerQueue.getQueue(), entries, track)) {
            is StartFromTrack.Jump -> audioPlayerQueue.jumpTo(start.index)
            is StartFromTrack.Load -> audioPlayerQueue.load(
                entries = entries,
                autoPlay = true,
                startPosition = start.startPosition,
                collectionEntry = null)
        }
    }

    suspend fun addArtistTopTracksToQueue(artistId: String) {
        val entries = fetchArtistTopTracks(artistId)
        if (entries.isNotEmpty()) {
            audioPlayerQueue.addAllToQueue(entries)
        }
    }

    suspend fun playArtistTopTracksNext(artistId: String) {
        val entries = fetchArtistTopTracks(artistId)
        if (entries.isNotEmpty()) {
            audioPlayerQueue.addAllAfterCurrent(entries)
        }
    }

    suspend fun addSavedTracksToQueue() {
        addPaginatedCollectionToQueue(
            collectionEntry = QueueCollectionEntry.SavedTracks,
            fetchPage = { pagination -> savedTracksRepository.getSavedTracks(pagination) })
    }

    suspend fun playSavedTracksFromTrack(track: MetadataTrack) {
        playPaginatedCollectionFromTrack(
            collectionEntry = QueueCollectionEntry.SavedTracks,
            track = track,
            fetchPage = { pagination -> savedTracksRepository.getSavedTracks(pagination) })
    }

    private suspend fun addPaginatedCollectionToQueue(
        collectionEntry: QueueCollectionEntry,
        fetchPage: suspend (PaginationStrategy?) -> PaginationResult<MetadataTrack>?
    ) {
        val firstPage = fetchPage(null) ?: return
        val isBlacklisted = blacklistPredicate()
        val totalCount = firstPage.totalCount.takeIf { it > 0 }
        val seenIds = mutableSetOf<String>()
        val initialEntries = mutableListOf<QueueEntry>()
        var nextPagination = firstPage.nextPagination

        fun appendFiltered(items: List<MetadataTrack>) {
            for (track in items) {
                if (isBlacklisted(track)) continue
                if (track.id.isNotBlank() && !seenIds.add(track.id)) continue
                initialEntries.add(QueueEntry.StreamingTrack(track = track, url = ""))
            }
        }

        appendFiltered(firstPage.items)
        while (initialEntries.isEmpty() && nextPagination != null) {
            val page = fetchPage(nextPagination) ?: break
            nextPagination = page.nextPagination
            appendFiltered(page.items)
        }
        if (initialEntries.isEmpty()) return

        val pager = nextPagination?.let { next ->
            SequentialLazyQueuePager(
                initialNextPagination = next,
                totalCount = totalCount,
                initialSeenIds = seenIds,
                isBlacklisted = isBlacklisted,
                fetchPage = { strategy -> fetchPage(strategy) })
        }
        audioPlayerQueue.addAllToQueueLazy(
            entries = initialEntries,
            collectionEntry = collectionEntry,
            pager = pager)
    }

    private suspend fun playPaginatedCollectionNext(
        fetchPage: suspend (PaginationStrategy?) -> PaginationResult<MetadataTrack>?
    ) {
        val firstPage = fetchPage(null) ?: return
        val isBlacklisted = blacklistPredicate()
        val totalCount = firstPage.totalCount.takeIf { it > 0 }
        val seenIds = mutableSetOf<String>()
        val initialEntries = mutableListOf<QueueEntry>()
        var nextPagination = firstPage.nextPagination

        fun appendFiltered(items: List<MetadataTrack>) {
            for (track in items) {
                if (isBlacklisted(track)) continue
                if (track.id.isNotBlank() && !seenIds.add(track.id)) continue
                initialEntries.add(QueueEntry.StreamingTrack(track = track, url = ""))
            }
        }

        appendFiltered(firstPage.items)
        while (initialEntries.isEmpty() && nextPagination != null) {
            val page = fetchPage(nextPagination) ?: break
            nextPagination = page.nextPagination
            appendFiltered(page.items)
        }
        if (initialEntries.isEmpty()) return

        val queueBefore = audioPlayerQueue.getQueue()
        val currentBefore = audioPlayerQueue.getCurrentQueueEntry()
        val atEndOfQueue = queueBefore.isEmpty() ||
            currentBefore == null ||
            queueBefore.lastOrNull() == currentBefore

        audioPlayerQueue.addAllAfterCurrent(initialEntries)

        val next = nextPagination ?: return
        if (atEndOfQueue) {
            // Nothing after the current track: attach the rest as a lazy tail pager (0 extra upfront fetches).
            val pager = SequentialLazyQueuePager(
                initialNextPagination = next,
                totalCount = totalCount,
                initialSeenIds = seenIds,
                isBlacklisted = isBlacklisted,
                fetchPage = { strategy -> fetchPage(strategy) })
            audioPlayerQueue.addAllToQueueLazy(entries = emptyList(), pager = pager)
        }
    }

    private suspend fun blacklistPredicate(): (MetadataTrack) -> Boolean {
        val blacklistedTrackIds = blacklistRepository.getTracksSnapshot().map { it.id }.toSet()
        val blacklistedArtistIds = blacklistRepository.getArtistsSnapshot().map { it.id }.toSet()
        return { track -> isTrackBlacklisted(track, blacklistedTrackIds, blacklistedArtistIds) }
    }

    /**
     * Loads a paginated collection lazily so playback starts after fetching at most 1 page
     * (or 1 projected page when shuffling a random-access collection).
     */
    private suspend fun playPaginatedCollection(
        collectionEntry: QueueCollectionEntry,
        shuffle: Boolean,
        fetchPage: suspend (PaginationStrategy?) -> PaginationResult<MetadataTrack>?
    ) {
        val firstPage = fetchPage(null) ?: return
        val isBlacklisted = blacklistPredicate()
        val totalCount = firstPage.totalCount.takeIf { it > 0 }

        if (!shuffle) {
            val seenIds = mutableSetOf<String>()
            val initialEntries = mutableListOf<QueueEntry>()
            var nextPagination = firstPage.nextPagination

            fun appendFiltered(items: List<MetadataTrack>) {
                for (track in items) {
                    if (isBlacklisted(track)) continue
                    if (track.id.isNotBlank() && !seenIds.add(track.id)) continue
                    initialEntries.add(QueueEntry.StreamingTrack(track = track, url = ""))
                }
            }

            appendFiltered(firstPage.items)
            // If page 0 was completely blacklisted, advance until we have at least one playable track.
            while (initialEntries.isEmpty() && nextPagination != null) {
                val page = fetchPage(nextPagination) ?: break
                nextPagination = page.nextPagination
                appendFiltered(page.items)
            }
            if (initialEntries.isEmpty()) return

            (initialEntries.first() as? QueueEntry.StreamingTrack)?.track?.let { trackPreloader?.warmTrack(it) }
            val pager = nextPagination?.let { next ->
                SequentialLazyQueuePager(
                    initialNextPagination = next,
                    totalCount = totalCount,
                    initialSeenIds = seenIds,
                    isBlacklisted = isBlacklisted,
                    fetchPage = { strategy -> fetchPage(strategy) })
            }
            audioPlayerQueue.loadLazy(
                entries = initialEntries,
                autoPlay = true,
                startPosition = 0,
                collectionEntry = collectionEntry,
                pager = pager)
            return
        }

        // Shuffle mode
        if (firstPage.nextPagination == null) {
            val entries = firstPage.items
                .filterNot(isBlacklisted)
                .distinctBy { it.id.ifBlank { it.title } }
                .shuffled()
                .map { QueueEntry.StreamingTrack(track = it, url = "") }
            if (entries.isEmpty()) return
            (entries.first() as? QueueEntry.StreamingTrack)?.track?.let { trackPreloader?.warmTrack(it) }
            audioPlayerQueue.loadLazy(
                entries = entries,
                autoPlay = true,
                startPosition = 0,
                collectionEntry = collectionEntry,
                pager = null)
            return
        }

        val projection = RandomAccessProjection.fromFirstPage(firstPage.items.size, firstPage.nextPagination)
        if (projection != null && totalCount != null && totalCount > firstPage.items.size) {
            // Projected pagination shuffle: draw 1 random index -> fetch ONLY its page -> play immediately!
            val pager = ProjectedShuffleQueuePager(
                initialTotalCount = totalCount,
                projection = projection,
                initialPageCache = mapOf(0 to firstPage.items),
                isBlacklisted = isBlacklisted,
                random = Random.Default,
                fetchPage = { strategy -> fetchPage(strategy) })
            val firstEntry = pager.drawOne() ?: return
            (firstEntry as? QueueEntry.StreamingTrack)?.track?.let { trackPreloader?.warmTrack(it) }
            audioPlayerQueue.loadLazy(
                entries = listOf(firstEntry),
                autoPlay = true,
                startPosition = 0,
                collectionEntry = collectionEntry,
                pager = pager)
            return
        }

        // Sequential-only plugin (Cursor/Continuation): shuffle page 0 immediately and stream
        // remaining pages in shuffled windows on demand.
        val seenIds = mutableSetOf<String>()
        val initialEntries = firstPage.items
            .filterNot(isBlacklisted)
            .filter { it.id.isBlank() || seenIds.add(it.id) }
            .shuffled()
            .map { QueueEntry.StreamingTrack(track = it, url = "") }

        val pager = WindowedShuffleQueuePager(
            initialNextPagination = firstPage.nextPagination,
            totalCount = totalCount,
            initialSeenIds = seenIds,
            isBlacklisted = isBlacklisted,
            fetchPage = { strategy -> fetchPage(strategy) })

        val seedEntries = initialEntries.ifEmpty { pager.nextBatch(1) }
        if (seedEntries.isEmpty()) return
        (seedEntries.first() as? QueueEntry.StreamingTrack)?.track?.let { trackPreloader?.warmTrack(it) }
        audioPlayerQueue.loadLazy(
            entries = seedEntries,
            autoPlay = true,
            startPosition = 0,
            collectionEntry = collectionEntry,
            pager = pager.takeIf { it.hasMore })
    }

    /**
     * Starts playback at [track] by fetching ONLY up to the page containing [track] (often
     * already cached in the repository) and attaching a lazy pager for everything after it.
     */
    private suspend fun playPaginatedCollectionFromTrack(
        collectionEntry: QueueCollectionEntry,
        track: MetadataTrack,
        fetchPage: suspend (PaginationStrategy?) -> PaginationResult<MetadataTrack>?
    ) {
        val queue = audioPlayerQueue.getQueue()
        val queueIndex = queue.indexOfFirst { entry ->
            (entry as? QueueEntry.StreamingTrack)?.track?.matchesTrack(track) == true
        }
        if (queueIndex >= 0) {
            audioPlayerQueue.jumpTo(queueIndex)
            return
        }

        // Start resolving the tapped track's stream URL immediately in parallel with page lookup.
        trackPreloader?.warmTrack(track)

        val isBlacklisted = blacklistPredicate()
        val seenIds = mutableSetOf<String>()
        val entries = mutableListOf<QueueEntry>()
        var page = fetchPage(null) ?: return
        val totalCount = page.totalCount.takeIf { it > 0 }
        var startPosition = -1

        while (true) {
            for (item in page.items) {
                if (isBlacklisted(item)) continue
                if (item.id.isNotBlank() && !seenIds.add(item.id)) continue
                val idx = entries.size
                entries.add(QueueEntry.StreamingTrack(track = item, url = ""))
                if (startPosition < 0 && item.matchesTrack(track)) {
                    startPosition = idx
                }
            }
            if (startPosition >= 0 || page.nextPagination == null) break
            page = fetchPage(page.nextPagination) ?: break
        }

        if (entries.isEmpty()) return
        val resolvedStart = startPosition.coerceAtLeast(0)
        val pager = page.nextPagination?.let { next ->
            SequentialLazyQueuePager(
                initialNextPagination = next,
                totalCount = totalCount,
                initialSeenIds = seenIds,
                isBlacklisted = isBlacklisted,
                fetchPage = { strategy -> fetchPage(strategy) })
        }
        audioPlayerQueue.loadLazy(
            entries = entries,
            autoPlay = true,
            startPosition = resolvedStart,
            collectionEntry = collectionEntry,
            pager = pager)
    }

    private suspend fun fetchAllAlbumTracks(albumId: String): List<QueueEntry> {
        val allTracks = mutableListOf<MetadataTrack>()
        var pagination = albumRepository.getAlbumTracks(albumId)
        pagination?.items?.let { allTracks.addAll(it) }

        while (pagination?.nextPagination != null) {
            pagination = albumRepository.getAlbumTracks(albumId, pagination.nextPagination)
            pagination?.items?.let { allTracks.addAll(it) }
        }

        val blacklistedTrackIds = blacklistRepository.getTracksSnapshot().map { it.id }.toSet()
        val blacklistedArtistIds = blacklistRepository.getArtistsSnapshot().map { it.id }.toSet()

        val filteredTracks = allTracks.filter { track ->
            !isTrackBlacklisted(track, blacklistedTrackIds, blacklistedArtistIds)
        }
        return filteredTracks.map { track ->
            QueueEntry.StreamingTrack(track = track, url = "")
        }
    }

    private suspend fun fetchAllPlaylistTracks(playlistId: String): List<QueueEntry> {
        val allTracks = mutableListOf<MetadataTrack>()
        var pagination = playlistRepository.getPlaylistTracks(playlistId)
        pagination?.items?.let { allTracks.addAll(it) }

        while (pagination?.nextPagination != null) {
            pagination = playlistRepository.getPlaylistTracks(playlistId, pagination.nextPagination)
            pagination?.items?.let { allTracks.addAll(it) }
        }

        val blacklistedTracks = blacklistRepository.getTracksSnapshot()
        val blacklistedArtists = blacklistRepository.getArtistsSnapshot()
        val blacklistedTrackIds = blacklistedTracks.map { it.id }.toSet()
        val blacklistedArtistIds = blacklistedArtists.map { it.id }.toSet()

        val filteredTracks = allTracks.filter { track ->
            !isTrackBlacklisted(track, blacklistedTrackIds, blacklistedArtistIds)
        }
        
        return filteredTracks.map { track ->
            QueueEntry.StreamingTrack(track = track, url = "")
        }
    }

    /**
     * Resolves the tracks of a collection without loading them into the local
     * queue — used to suggest a collection into a jam session from a guest.
     */
    suspend fun resolveCollectionTracks(type: RemoteCollectionType, id: String): List<MetadataTrack> =
        when (type) {
            RemoteCollectionType.Playlist -> fetchAllPlaylistTracks(id).asTracks()
            RemoteCollectionType.Album -> fetchAllAlbumTracks(id).asTracks()
            RemoteCollectionType.ArtistTopTracks -> fetchArtistTopTracks(id).asTracks()
            RemoteCollectionType.SavedTracks -> fetchAllSavedTracks().asTracks()
        }

    private fun List<QueueEntry>.asTracks(): List<MetadataTrack> =
        mapNotNull { (it as? QueueEntry.StreamingTrack)?.track }

    private suspend fun fetchAllSavedTracks(): List<QueueEntry> {
        val allTracks = mutableListOf<MetadataTrack>()
        var pagination = savedTracksRepository.getSavedTracks()
        pagination?.items?.let { allTracks.addAll(it) }

        while (pagination?.nextPagination != null) {
            pagination = savedTracksRepository.getSavedTracks(pagination.nextPagination)
            pagination?.items?.let { allTracks.addAll(it) }
        }

        val blacklistedTrackIds = blacklistRepository.getTracksSnapshot().map { it.id }.toSet()
        val blacklistedArtistIds = blacklistRepository.getArtistsSnapshot().map { it.id }.toSet()

        val filteredTracks = allTracks.filter { track ->
            !isTrackBlacklisted(track, blacklistedTrackIds, blacklistedArtistIds)
        }
        return filteredTracks.map { track ->
            QueueEntry.StreamingTrack(track = track, url = "")
        }
    }

    private suspend fun fetchArtistTopTracks(artistId: String): List<QueueEntry> {
        val tracks = artistRepository.topTracks(artistId).orEmpty()
        val blacklistedTrackIds = blacklistRepository.getTracksSnapshot().map { it.id }.toSet()
        val blacklistedArtistIds = blacklistRepository.getArtistsSnapshot().map { it.id }.toSet()
        return tracks
            .filter { track -> !isTrackBlacklisted(track, blacklistedTrackIds, blacklistedArtistIds) }
            .map { track -> QueueEntry.StreamingTrack(track = track, url = "") }
    }

    private fun isTrackBlacklisted(
        track: MetadataTrack,
        blacklistedTrackIds: Set<String>,
        blacklistedArtistIds: Set<String>): Boolean {
        return track.id in blacklistedTrackIds || track.artists.any { it.id in blacklistedArtistIds }
    }
}

/** Pauses [collection] if this device is playing it. Returns false, doing nothing, otherwise. */
internal suspend fun pauseIfPlaying(
    audioPlayerQueue: AudioPlayerQueue,
    audioPlayer: AudioPlayerInterface,
    collection: QueueCollectionEntry): Boolean {
    val isPlaying = audioPlayerQueue.currentCollectionEntryFlow.value == collection &&
        audioPlayer.playerStateFlow.value == PlayerState.PLAYING
    if (isPlaying) audioPlayer.pause()
    return isPlaying
}

/**
 * Resumes [collection] if it is this device's current collection, otherwise calls [start].
 * Shuffle always starts, so each press loads a newly shuffled queue.
 */
internal suspend fun resumeOrStart(
    audioPlayerQueue: AudioPlayerQueue,
    audioPlayer: AudioPlayerInterface,
    collection: QueueCollectionEntry,
    shuffle: Boolean,
    start: suspend () -> Unit) {
    if (shuffle || audioPlayerQueue.currentCollectionEntryFlow.value != collection) {
        start()
    } else if (audioPlayer.playerStateFlow.value != PlayerState.PLAYING) {
        audioPlayer.play()
    }
}

internal sealed interface StartFromTrack {
    /** The queue already holds this list: just jump to the tapped track. */
    data class Jump(val index: Int) : StartFromTrack
    /** Load the list and start at the tapped track. */
    data class Load(val startPosition: Int) : StartFromTrack
}

/**
 * Where to start when [track] is tapped in a list of [entries] that has no collection entry
 * (e.g. an artist's top tracks). The queue only counts as "already this list" when it holds
 * exactly the same tracks in the same order; otherwise a matching track that happens to be in
 * some other playlist would be jumped to inside that playlist. A track not found in [entries]
 * starts from the top.
 */
internal fun planStartFromTrack(
    queue: List<QueueEntry>,
    entries: List<QueueEntry>,
    track: MetadataTrack): StartFromTrack {
    val startPosition = entries.indexOfFirst { it.streamingTrack?.matchesTrack(track) == true }.coerceAtLeast(0)
    val isSameQueue = queue.size == entries.size && queue.zip(entries).all { (queued, entry) ->
        val queuedTrack = queued.streamingTrack
        val entryTrack = entry.streamingTrack
        queuedTrack != null && entryTrack != null && queuedTrack.matchesTrack(entryTrack)
    }
    return if (isSameQueue) StartFromTrack.Jump(startPosition) else StartFromTrack.Load(startPosition)
}

private val QueueEntry.streamingTrack: MetadataTrack?
    get() = (this as? QueueEntry.StreamingTrack)?.track

private fun MetadataTrack.matchesTrack(other: MetadataTrack): Boolean {
    if (id.isNotBlank() && other.id.isNotBlank()) {
        return id == other.id
    }

    return title == other.title &&
            durationMs == other.durationMs &&
            album?.id == other.album?.id &&
            artists.map { it.id.ifBlank { it.name } } == other.artists.map { it.id.ifBlank { it.name } }
}
