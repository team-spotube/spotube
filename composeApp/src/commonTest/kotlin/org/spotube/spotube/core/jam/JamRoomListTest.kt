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

package org.spotube.spotube.core.jam

import org.spotube.spotube.core.audioplayer.LoopState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class JamRoomListTest {
    private fun song(id: String, by: String = "", entry: String = "e-$id") = JamMediaItem(
        url = "", trackId = id, title = id, artist = "A", album = "", durationMs = 1000,
        coverUrl = "", protocol = "PROGRESSIVE", addedBy = by, entryId = entry)

    private var counter = 0
    private fun nextId() = "n${counter++}"
    private val host = "host"

    private fun apply(items: List<JamMediaItem>, command: JamCommand, from: String) =
        applyRoomCommand(items, command, from, host, ::nextId)

    @Test
    fun `an added song is stamped with the real sender and gets its own entry id`() {
        val spoofed = song("a", by = "someone-else", entry = "forged")
        val list = apply(emptyList(), JamCommand.Add(listOf(spoofed)), from = "farah")!!
        assertEquals("farah", list.single().addedBy)
        assertEquals("n0", list.single().entryId)
    }

    @Test
    fun `the same song added by two people stays two entries`() {
        var list = apply(emptyList(), JamCommand.Add(listOf(song("a"))), "farah")!!
        list = apply(list, JamCommand.Add(listOf(song("a"))), "sarah")!!
        assertEquals(listOf("farah", "sarah"), list.map { it.addedBy })
        assertEquals(2, list.map { it.entryId }.toSet().size)
    }

    @Test
    fun `songs a peer can't play here are dropped`() {
        // A local file has no track id, so it can't be streamed by anyone else.
        val local = song("").copy(trackId = "", url = "local:1")
        assertNull(apply(emptyList(), JamCommand.Add(listOf(local)), "farah"))
    }

    @Test
    fun `only the person who added a song can remove it`() {
        val list = listOf(song("a", by = "farah"), song("b", by = "sarah"))
        val afterFarah = apply(list, JamCommand.Remove(listOf("e-a", "e-b")), "farah")!!
        assertEquals(listOf("b"), afterFarah.map { it.title })
        assertNull(apply(list, JamCommand.Remove(listOf("e-b")), "farah"))
    }

    @Test
    fun `the host can remove any song`() {
        val list = listOf(song("a", by = "farah"), song("b", by = "sarah"))
        val after = apply(list, JamCommand.Remove(listOf("e-a", "e-b")), from = host)!!
        assertEquals(emptyList(), after)
    }

    @Test
    fun `the list is capped`() {
        val full = (0 until MAX_ROOM_ITEMS).map { song("s$it") }
        assertNull(apply(full, JamCommand.Add(listOf(song("extra"))), "farah"))
        val almost = full.dropLast(1)
        assertEquals(MAX_ROOM_ITEMS, apply(almost, JamCommand.Add(listOf(song("x"), song("y"))), "farah")!!.size)
    }

    @Test
    fun `diff tells added from removed by entry id`() {
        val before = listOf(song("a"), song("b"))
        val after = listOf(song("b"), song("c"))
        val change = diffRoomItems(before, after)
        assertEquals(listOf("c"), change.added.map { it.title })
        assertEquals(listOf("a"), change.removed.map { it.title })
    }

    @Test
    fun `a removed song that is playing finishes then the player moves on`() {
        assertEquals(LoopState.ALL, loopWhileRemovedSongPlays(LoopState.ONE, roomIsEmpty = false))
        assertEquals(LoopState.NONE, loopWhileRemovedSongPlays(LoopState.ONE, roomIsEmpty = true))
        assertEquals(LoopState.NONE, loopWhileRemovedSongPlays(LoopState.ALL, roomIsEmpty = true))
        assertEquals(LoopState.ALL, loopWhileRemovedSongPlays(LoopState.ALL, roomIsEmpty = false))
        assertEquals(LoopState.NONE, loopWhileRemovedSongPlays(LoopState.NONE, roomIsEmpty = false))
    }

    @Test
    fun `an unsafe item from a peer is made safe`() {
        val unsafe = song("a").copy(url = "https://evil.example/x.mp3", coverUrl = "http://insecure/c.png")
        val safe = assertNotNull(unsafe.sanitized())
        assertEquals("", safe.url)
        assertEquals("", safe.coverUrl)
    }

    @Test
    fun `a co-host removes any song, a plain guest only their own`() {
        val list = listOf(song("a", by = "farah"), song("b", by = "sarah"))
        val coHosts = setOf("sarah")
        val after = applyRoomCommand(list, JamCommand.Remove(listOf("e-a", "e-b")), "sarah", host, ::nextId, coHosts)!!
        assertEquals(emptyList(), after)
        assertNull(applyRoomCommand(list, JamCommand.Remove(listOf("e-b")), "farah", host, ::nextId, coHosts))
    }

    @Test
    fun `host and co-hosts name co-hosts but nobody demotes the host`() {
        val one = applyCoHostCommand(emptySet(), JamCommand.SetCoHost("sarah", true), from = host, hostId = host)!!
        assertEquals(setOf("sarah"), one)
        // A co-host can add another, and take one back.
        val two = applyCoHostCommand(one, JamCommand.SetCoHost("omar", true), from = "sarah", hostId = host)!!
        assertEquals(setOf("sarah", "omar"), two)
        assertEquals(setOf("omar"), applyCoHostCommand(two, JamCommand.SetCoHost("sarah", false), from = host, hostId = host))
        assertNull(applyCoHostCommand(two, JamCommand.SetCoHost(host, false), from = "sarah", hostId = host))
        assertNull(applyCoHostCommand(one, JamCommand.SetCoHost("sarah", true), from = host, hostId = host))
    }

    @Test
    fun `a plain guest can't name co-hosts and the set is capped`() {
        assertNull(applyCoHostCommand(emptySet(), JamCommand.SetCoHost("omar", true), from = "farah", hostId = host))
        val full = (0 until MAX_CO_HOSTS).map { "p$it" }.toSet()
        assertNull(applyCoHostCommand(full, JamCommand.SetCoHost("extra", true), from = host, hostId = host))
        assertNull(applyCoHostCommand(emptySet(), JamCommand.SetCoHost("", true), from = host, hostId = host))
    }
}
