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

package org.spotube.spotube.modules.library.local_tracks.media

import androidx.datastore.preferences.core.edit
import org.spotube.spotube.core.db.Database
import org.spotube.spotube.core.db.DatabaseKeys
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json

class LocalMediaCacheRepository(private val database: Database) {
    private val json = Json {
        ignoreUnknownKeys = true
    }

    val cacheFlow: Flow<LocalMediaCache> = database.localMediaDataStore.data.map { prefs ->
        prefs[DatabaseKeys.LOCAL_MEDIA_CACHE_STATE_KEY]?.let { raw ->
            runCatching {
                json.decodeFromString<LocalMediaCache>(raw)
            }.getOrDefault(LocalMediaCache())
        } ?: LocalMediaCache()
    }

    suspend fun save(cache: LocalMediaCache): LocalMediaCache {
        val bounded = boundCacheCovers(cache)
        database.localMediaDataStore.edit { prefs ->
            prefs[DatabaseKeys.LOCAL_MEDIA_CACHE_STATE_KEY] = json.encodeToString(bounded)
            prefs[DatabaseKeys.LOCAL_MEDIA_LAST_SCAN_AT_KEY] = cache.indexedAtEpochMs
        }
        return bounded
    }

    companion object {
        internal const val MAX_PERSISTED_COVER_BYTES = 2L * 1024 * 1024
    }
}

/**
 * DataStore reads the whole preferences file into heap at once (and drops files over 8 MB).
 * Cap persisted embedded cover bytes so large libraries never OOM when saving or loading (#3260).
 */
internal fun boundCacheCovers(
    cache: LocalMediaCache,
    maxCoverBytes: Long = LocalMediaCacheRepository.MAX_PERSISTED_COVER_BYTES
): LocalMediaCache {
    var used = 0L
    val trimmedFolders = cache.folders.map { folder ->
        val trimmedTracks = folder.tracks.map { track ->
            val cover = track.coverBytes
            if (cover == null) {
                track
            } else if (used + cover.size <= maxCoverBytes) {
                used += cover.size
                track
            } else {
                track.copy(coverBytes = null)
            }
        }
        folder.copy(tracks = trimmedTracks)
    }
    return cache.copy(folders = trimmedFolders)
}
