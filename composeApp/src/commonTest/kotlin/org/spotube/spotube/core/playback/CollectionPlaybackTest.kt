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

import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.QueueCollectionEntry
import org.spotube.spotube.core.ui.image.dominantColor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CollectionPlaybackTest {
    private val album = QueueCollectionEntry.Album("1")

    private fun state(
        current: QueueCollectionEntry?,
        player: PlayerState,
        loading: Boolean = false,
    ) = collectionPlaybackState(album, current, player, loading)

    @Test
    fun pausedCollectionIsNotShownAsPlaying() {
        assertEquals(CollectionPlaybackState.Playing, state(album, PlayerState.PLAYING))
        assertEquals(CollectionPlaybackState.Playing, state(album, PlayerState.BUFFERING))
        assertEquals(CollectionPlaybackState.Paused, state(album, PlayerState.PAUSED))
        assertEquals(CollectionPlaybackState.Paused, state(album, PlayerState.COMPLETED))
    }

    @Test
    fun otherCollectionsAreIdle() {
        assertEquals(CollectionPlaybackState.Idle, state(null, PlayerState.PLAYING))
        // An album and a playlist may share an id.
        assertEquals(CollectionPlaybackState.Idle, state(QueueCollectionEntry.Playlist("1"), PlayerState.PLAYING))
        assertEquals(CollectionPlaybackState.Loading, state(null, PlayerState.PLAYING, loading = true))
    }

    @Test
    fun artworkColourIgnoresGreysAndPicksTheMainHue() {
        val grey = 0xFF808080.toInt()
        val red = 0xFFC02020.toInt()
        val blue = 0xFF2030C0.toInt()
        assertNull(dominantColor(IntArray(100) { grey }))
        assertNull(dominantColor(IntArray(0)))
        val color =
            assertNotNull(
                dominantColor(
                    IntArray(100) {
                        if (it < 60) {
                            grey
                        } else if (it < 90) {
                            red
                        } else {
                            blue
                        }
                    },
                ),
            )
        assertTrue(color.red > 0.6f && color.blue < 0.3f)
    }
}
