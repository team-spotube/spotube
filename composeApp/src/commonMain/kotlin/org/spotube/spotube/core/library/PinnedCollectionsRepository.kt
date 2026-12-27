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

package org.spotube.spotube.core.library

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.spotube.spotube.core.audioplayer.QueueCollectionEntry
import org.spotube.spotube.core.navigation.Routes

@Serializable
enum class CollectionKind { Playlist, Album, LocalPlaylist, LocalAlbum }

/**
 * A playlist or album the user keeps at hand. [id] is what its page is opened with: the plugin's id, the
 * `local:` playlist id, or the normalized name of an on-device album.
 *
 * [title] and [imageUrl] are what it looked like when pinned, so a pin can be drawn before (or without) its
 * source being available. On-device covers are never stored here; screens read them from the local library.
 */
@Serializable
data class PinnedCollection(
    val id: String,
    val kind: CollectionKind,
    val title: String,
    val imageUrl: String? = null,
) {
    fun isSame(
        id: String,
        kind: CollectionKind,
    ): Boolean = this.id == id && this.kind == kind
}

/** What the queue calls this collection while it plays. */
fun CollectionKind.queueEntry(id: String): QueueCollectionEntry =
    when (this) {
        CollectionKind.Playlist, CollectionKind.LocalPlaylist -> QueueCollectionEntry.Playlist(id)
        CollectionKind.Album, CollectionKind.LocalAlbum -> QueueCollectionEntry.Album(id)
    }

fun CollectionKind.route(id: String): Routes =
    when (this) {
        CollectionKind.Playlist -> Routes.Playlist(id)
        CollectionKind.Album -> Routes.Album(id)
        CollectionKind.LocalPlaylist -> Routes.LocalPlaylist(id)
        CollectionKind.LocalAlbum -> Routes.LocalAlbum(id)
    }

/** The playlists and albums the user pinned, newest last (Koin single). */
class PinnedCollectionsRepository(
    private val store: DataStore<Preferences>,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private val json = Json { ignoreUnknownKeys = true }

    val pins: StateFlow<List<PinnedCollection>> =
        store.data
            .map { decode(it[PINS_KEY]) }
            .catch { emit(emptyList()) }
            .stateIn(scope, SharingStarted.Eagerly, emptyList())

    fun isPinned(
        id: String,
        kind: CollectionKind,
    ): Boolean = pins.value.any { it.isSame(id, kind) }

    /** Pins [pin], or unpins the collection it stands for. */
    fun toggle(pin: PinnedCollection) =
        edit { pins ->
            if (pins.any { it.isSame(pin.id, pin.kind) }) pins.filterNot { it.isSame(pin.id, pin.kind) } else pins + pin
        }

    /** Drops a pin whose collection is gone, such as a deleted playlist. */
    fun remove(
        id: String,
        kind: CollectionKind,
    ) = edit { pins -> pins.filterNot { it.isSame(id, kind) } }

    fun move(
        from: Int,
        to: Int,
    ) = edit { pins ->
        if (from !in pins.indices || to !in pins.indices) {
            pins
        } else {
            pins.toMutableList().apply { add(to, removeAt(from)) }
        }
    }

    private fun edit(transform: (List<PinnedCollection>) -> List<PinnedCollection>) {
        scope.launch {
            store.edit { prefs -> prefs[PINS_KEY] = json.encodeToString(transform(decode(prefs[PINS_KEY]))) }
        }
    }

    private fun decode(raw: String?): List<PinnedCollection> = raw?.let { runCatching { json.decodeFromString<List<PinnedCollection>>(it) }.getOrNull() }.orEmpty()

    private companion object {
        val PINS_KEY = stringPreferencesKey("pinned_collections")
    }
}
