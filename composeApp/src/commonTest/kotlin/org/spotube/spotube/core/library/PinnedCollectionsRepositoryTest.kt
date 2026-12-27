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
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.SYSTEM
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class PinnedCollectionsRepositoryTest {
    private val file = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "pins-${Random.nextLong()}.preferences_pb"

    @AfterTest
    fun cleanUp() = FileSystem.SYSTEM.delete(file)

    private fun TestScope.store(): DataStore<Preferences> = PreferenceDataStoreFactory.createWithPath(scope = backgroundScope, produceFile = { file })

    private val mix = PinnedCollection("p1", CollectionKind.Playlist, "Mix", "https://example.com/a.jpg")
    private val album = PinnedCollection("a1", CollectionKind.Album, "Album")

    @Test
    fun pinsKeepTheirOrderAndToggleOff() =
        runTest {
            val repository = PinnedCollectionsRepository(store(), backgroundScope)
            repository.toggle(mix)
            repository.toggle(album)
            assertEquals(listOf(mix, album), repository.pins.first { it.size == 2 })
            // The title may have changed since: it is still the same collection.
            repository.toggle(mix.copy(title = "Renamed"))
            assertEquals(listOf(album), repository.pins.first { it.size == 1 })
        }

    @Test
    fun theSameIdOfAnotherKindIsAnotherPin() =
        runTest {
            val repository = PinnedCollectionsRepository(store(), backgroundScope)
            repository.toggle(mix)
            repository.toggle(mix.copy(kind = CollectionKind.Album))
            assertEquals(2, repository.pins.first { it.size == 2 }.size)
        }

    @Test
    fun pinsAreReadBackByAnotherInstance() =
        runTest {
            val store = store()
            val scope: CoroutineScope = backgroundScope
            PinnedCollectionsRepository(store, scope).apply {
                toggle(mix)
                toggle(album)
                move(1, 0)
                pins.first { it.firstOrNull() == album }
            }
            assertEquals(listOf(album, mix), PinnedCollectionsRepository(store, scope).pins.first { it.isNotEmpty() })
        }
}
