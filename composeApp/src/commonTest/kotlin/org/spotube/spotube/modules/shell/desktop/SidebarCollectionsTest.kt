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

package org.spotube.spotube.modules.shell.desktop

import org.spotube.spotube.core.audioplayer.QueueCollectionEntry
import org.spotube.spotube.core.library.CollectionKind
import org.spotube.spotube.core.library.PinnedCollection
import org.spotube.spotube.core.library.queueEntry
import org.spotube.spotube.core.navigation.Routes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SidebarCollectionsTest {
    private fun item(
        id: String,
        kind: CollectionKind = CollectionKind.Playlist,
        title: String = id,
    ) = SidebarCollection(id, kind, title)

    private fun pin(
        id: String,
        kind: CollectionKind = CollectionKind.Playlist,
        title: String = id,
    ) = PinnedCollection(id, kind, title, null)

    private fun played(
        id: String,
        kind: CollectionKind = CollectionKind.Playlist,
    ): QueueCollectionEntry = kind.queueEntry(id)

    @Test
    fun pinsThenRecentThenTheRest() {
        val result =
            sidebarCollections(
                pins = listOf(pin("c"), pin("a")),
                history = listOf(played("d"), played("a")),
                library = listOf(item("a"), item("b"), item("c"), item("d")),
                limit = 10,
            )
        assertEquals(listOf("c", "a", "d", "b"), result.map { it.id })
        assertEquals(listOf(true, true, false, false), result.map { it.isPinned })
    }

    @Test
    fun pinsShowTheCurrentTitleAndSurviveWithoutTheLibrary() {
        val pins = listOf(pin("a", title = "Old name"))
        assertEquals("New name", sidebarCollections(pins, emptyList(), listOf(item("a", title = "New name")), 10).single().title)
        assertEquals("Old name", sidebarCollections(pins, emptyList(), emptyList(), 10).single().title)
    }

    @Test
    fun sameIdOfAnotherKindIsAnotherCollection() {
        val library = listOf(item("x", CollectionKind.Playlist), item("x", CollectionKind.Album))
        val result = sidebarCollections(listOf(pin("x", CollectionKind.Album)), emptyList(), library, 10)
        assertEquals(listOf(CollectionKind.Album, CollectionKind.Playlist), result.map { it.kind })
    }

    @Test
    fun theLimitNeverDropsPins() {
        val pins = List(5) { pin("p$it") }
        assertEquals(pins.map { it.id }, sidebarCollections(pins, emptyList(), listOf(item("z")), limit = 3).map { it.id })
        assertEquals(3, sidebarCollections(emptyList(), emptyList(), List(9) { item("l$it") }, limit = 3).size)
    }

    @Test
    fun routesPointAtTheirRow() {
        assertEquals(item("1", CollectionKind.Album).key, sidebarKeyOf(Routes.Album("1")))
        assertEquals(item("local:1", CollectionKind.LocalPlaylist).key, sidebarKeyOf(Routes.LocalPlaylist("local:1")))
        assertNull(sidebarKeyOf(Routes.Home))
        assertTrue(sidebarKeyOf(Routes.Playlist("1")) != sidebarKeyOf(Routes.Album("1")))
    }
}
