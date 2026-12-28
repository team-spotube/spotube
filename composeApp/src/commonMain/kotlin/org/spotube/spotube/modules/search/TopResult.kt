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

package org.spotube.spotube.modules.search

import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseItem
import org.spotube.plugin_interfaces.plugin_apis.metadata.search.MetadataSupportedSearchType
import org.spotube.spotube.modules.home.title

/**
 * The result the user most likely meant. Plugins return their results grouped by kind, so the first one says
 * nothing: the title decides, then the place within its own kind, then the kind.
 */
internal fun findTopResult(
    query: String,
    results: List<MetadataBrowseItem>,
): MetadataBrowseItem? {
    val wanted = query.normalized()
    val candidates = results.filter { it !is MetadataBrowseItem.User }.ifEmpty { results }
    val places = HashMap<MetadataSupportedSearchType, Int>()
    return candidates
        .map { item ->
            val place = places[item.type] ?: 0
            places[item.type] = place + 1
            Triple(item, matchOf(wanted, item), place)
        }.minWithOrNull(compareBy({ -it.second }, { it.third }, { KIND_ORDER.indexOf(it.first.type) }))
        ?.first
}

private fun matchOf(
    query: String,
    item: MetadataBrowseItem,
): Int {
    val title = item.title.normalized()
    if (title == query) return 4
    val words = query.words()
    val inTitle = words.count { it in title.words() }
    val byArtist = item.artistNames().flatMapTo(HashSet()) { it.normalized().words() }
    return when {
        // "tame impala borderline": the song, although no title matches it.
        inTitle > 0 && words.any { it in byArtist } && words.all { it in title.words() || it in byArtist } -> 3

        title.startsWith(query) -> 2

        query in title -> 1

        else -> 0
    }
}

private fun MetadataBrowseItem.artistNames(): List<String> =
    when (this) {
        is MetadataBrowseItem.Track -> data.artists.map { it.name }
        is MetadataBrowseItem.Album -> data.artists.map { it.name }
        else -> emptyList()
    }

private fun String.normalized() = trim().lowercase()

private fun String.words() = split(' ', ',', '-', '(', ')').filter { it.isNotEmpty() }

private val KIND_ORDER =
    listOf(
        MetadataSupportedSearchType.ARTIST,
        MetadataSupportedSearchType.TRACK,
        MetadataSupportedSearchType.ALBUM,
        MetadataSupportedSearchType.PLAYLIST,
        MetadataSupportedSearchType.USER,
    )

internal val MetadataBrowseItem.type: MetadataSupportedSearchType
    get() =
        when (this) {
            is MetadataBrowseItem.Album -> MetadataSupportedSearchType.ALBUM
            is MetadataBrowseItem.Artist -> MetadataSupportedSearchType.ARTIST
            is MetadataBrowseItem.Playlist -> MetadataSupportedSearchType.PLAYLIST
            is MetadataBrowseItem.Track -> MetadataSupportedSearchType.TRACK
            is MetadataBrowseItem.User -> MetadataSupportedSearchType.USER
        }
