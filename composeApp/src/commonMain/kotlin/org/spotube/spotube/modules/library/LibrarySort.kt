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

package org.spotube.spotube.modules.library

import org.jetbrains.compose.resources.StringResource
import org.spotube.spotube.core.audioplayer.QueueCollectionEntry
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.history.ListeningHistory
import org.spotube.spotube.core.library.CollectionKind
import org.spotube.spotube.core.library.PinnedCollection
import spotube.composeapp.generated.resources.*

/** One item of the Playlists, Albums or Artists tab, from the plugin or from this device. */
interface LibraryEntry {
    val id: String
    val title: String

    /** Who an album is by; null for what has no artist. */
    val artistName: String? get() = null
    val isLocal: Boolean

    /** What it is pinned as; null for what can't be pinned. */
    val kind: CollectionKind? get() = null

    fun matches(query: String): Boolean
}

enum class LibrarySort {
    /** Online items as the plugin sends them, then the ones on this device. Plugins don't promise any order. */
    Default,
    RecentlyPlayed,
    Title,
    Artist,
    ;

    fun label(tab: LibraryTab): StringResource =
        when (this) {
            Default -> Res.string.library_sort_default
            RecentlyPlayed -> Res.string.home_recent_title
            Title -> if (tab == LibraryTab.Artists) Res.string.library_sort_name else Res.string.library_sort_title
            Artist -> Res.string.library_sort_artist
        }
}

/** Empty for tabs that can't be sorted. */
internal val LibraryTab.sorts: List<LibrarySort>
    get() =
        when (this) {
            LibraryTab.Playlists, LibraryTab.Artists -> LibrarySort.entries - LibrarySort.Artist
            LibraryTab.Albums -> LibrarySort.entries
            LibraryTab.LocalTracks, LibraryTab.Downloads -> emptyList()
        }

/** What was played lately, as far as the plugin [pluginId] and this device know it. */
internal class PlayOrder(
    history: ListeningHistory?,
    pluginId: String?,
) {
    private data class Key(
        val tab: LibraryTab,
        val id: String,
        val isLocal: Boolean,
    )

    /** Lower is more recent. */
    private val ranks = HashMap<Key, Int>()

    init {
        history?.collections?.forEachIndexed { rank, played ->
            if (!played.isLocal && played.pluginId != pluginId) return@forEachIndexed
            val tab =
                when (played.collection) {
                    is QueueCollectionEntry.Playlist -> LibraryTab.Playlists
                    is QueueCollectionEntry.Album -> LibraryTab.Albums
                    QueueCollectionEntry.SavedTracks -> return@forEachIndexed
                }
            add(Key(tab, played.collection.id, played.isLocal), rank)
        }
        history?.tracks?.forEachIndexed { rank, played ->
            when (val entry = played.entry) {
                is QueueEntry.StreamingTrack -> {
                    if (played.pluginId == pluginId) {
                        entry.track.artists.forEach { add(Key(LibraryTab.Artists, it.id, isLocal = false), rank) }
                    }
                }

                // On-device artists are known by their normalized name.
                is QueueEntry.LocalTrack -> {
                    entry.artists.forEach { add(Key(LibraryTab.Artists, it.trim().lowercase(), isLocal = true), rank) }
                }
            }
        }
    }

    private fun add(
        key: Key,
        rank: Int,
    ) {
        if (key !in ranks) ranks[key] = rank
    }

    fun rank(
        tab: LibraryTab,
        entry: LibraryEntry,
    ): Int = ranks[Key(tab, entry.id, entry.isLocal)] ?: Int.MAX_VALUE
}

/** What a sort says nothing about (never played, no artist) goes last, in the order it came. */
internal fun <E : LibraryEntry> List<E>.sortedFor(
    sort: LibrarySort,
    tab: LibraryTab,
    played: PlayOrder,
): List<E> =
    when (sort) {
        LibrarySort.Default -> {
            this
        }

        LibrarySort.RecentlyPlayed -> {
            sortedBy { played.rank(tab, it) }
        }

        LibrarySort.Title -> {
            sortedWith(byTitle)
        }

        LibrarySort.Artist -> {
            sortedWith(
                compareBy<LibraryEntry> { it.artistName.isNullOrBlank() }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.artistName.orEmpty().trim() }
                    .then(byTitle),
            )
        }
    }

/** Pinned items first, in the order the user keeps them in; the rest as it was. */
internal fun <E : LibraryEntry> List<E>.pinnedFirst(pins: List<PinnedCollection>): List<E> {
    if (pins.isEmpty()) return this
    val order = pins.withIndex().associate { (index, pin) -> (pin.kind to pin.id) to index }
    return sortedBy { order[it.kind to it.id] ?: Int.MAX_VALUE }
}

private val byTitle = compareBy<LibraryEntry, String>(String.CASE_INSENSITIVE_ORDER) { it.title.trim() }
