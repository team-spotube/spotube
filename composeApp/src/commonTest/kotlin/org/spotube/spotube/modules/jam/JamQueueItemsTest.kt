/* Copyright (C) 2026 Kingkor Roy Tirtho and Spotube Contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.spotube.spotube.modules.jam

import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.jam.JamParticipant
import kotlin.test.Test
import kotlin.test.assertEquals

class JamQueueItemsTest {
    private fun song(name: String, by: String = "") =
        QueueEntry.LocalTrack(name, listOf("Artist"), 1000, null, url = "/$name.mp3", addedBy = by)

    private val people = listOf(JamParticipant("h", "Host", true), JamParticipant("g", "Dina", false))

    @Test
    fun `lists the current song and what follows, hiding what was already played`() {
        val queue = listOf(song("a"), song("b"), song("c"))
        val items = jamQueueItems(queue, current = queue[1], participants = people)
        assertEquals(listOf("b", "c"), items.map { it.title })
        assertEquals(listOf(true, false), items.map { it.isCurrent })
        assertEquals(listOf(1, 2), items.map { it.index })
    }

    @Test
    fun `shows the whole queue when nothing is playing`() {
        val queue = listOf(song("a"), song("b"))
        assertEquals(listOf("a", "b"), jamQueueItems(queue, current = null, participants = people).map { it.title })
    }

    @Test
    fun `credits the participant who added a song`() {
        val queue = listOf(song("a", by = "g"), song("b", by = "gone"), song("c"))
        val items = jamQueueItems(queue, current = null, participants = people)
        assertEquals(listOf("Dina", "", ""), items.map { it.addedBy })
    }
}
