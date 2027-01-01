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

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.spotube.spotube.core.network.HttpClientFactory
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Runs the real client against a room server. Skipped unless `JAM_TEST_URL` is set:
 * run `npm run dev` in a checkout of https://github.com/team-spotube/jam-server, then `JAM_TEST_URL=http://127.0.0.1:8787 ./gradlew :composeApp:jvmTest`.
 */
class JamRoomClientIntegrationTest {
    private val serverUrl: String? = System.getenv("JAM_TEST_URL")

    @Test
    fun hostAndGuestShareARoom() = runBlocking {
        val url = serverUrl ?: return@runBlocking
        val http = HttpClientFactory()
        val host = JamRoomClient(http)
        val guest = JamRoomClient(http)
        val code = JamRoomCode.generate()
        try {
            host.testConnection(url).getOrThrow()

            val hostWelcome = host.connect(url, code, JamRoomCode.newClientKey(), "Host", create = true).getOrThrow()
            val hostId = hostWelcome.you
            assertEquals(hostId, hostWelcome.host)

            val queue = JamQueue(listOf(JamMediaItem(url = "", trackId = "t1", title = "Song", artist = "A",
                album = "", durationMs = 1_000, coverUrl = "", protocol = "PROGRESSIVE", entryId = "e1")))
            host.sendQueue(queue)
            Thread.sleep(300)

            // Late joiners get the retained list in the welcome.
            val guestKey = JamRoomCode.newClientKey()
            val guestWelcome = guest.connect(url, code, guestKey, "Guest", create = false).getOrThrow()
            val guestId = guestWelcome.you
            assertEquals(queue, guestWelcome.queue)
            assertEquals(listOf(hostId, guestId), guestWelcome.participants.map { it.id })

            val received = async(start = CoroutineStart.UNDISPATCHED) { host.events.filterIsInstance<JamRoomEvent.Command>().first() }
            val added = JamCommand.Add(queue.items)
            guest.sendCommand(added)
            val command = withTimeout(5_000) { received.await() }
            assertEquals(guestId, command.from)
            assertEquals(added, command.command)

            val closed = async(start = CoroutineStart.UNDISPATCHED) { guest.events.filterIsInstance<JamRoomEvent.Closed>().first() }
            host.kick(guestId, ban = false)
            assertEquals("kicked", withTimeout(5_000) { closed.await() }.code)

            val wrongRoom = guest.connect(url, JamRoomCode.generate(), guestKey, "Guest", create = false)
            assertEquals("room_not_found", (wrongRoom.exceptionOrNull() as JamRoomException).code)
        } finally {
            host.disconnect()
            guest.disconnect()
            http.close()
        }
    }

    /** Needs a room server that knows `transfer` (this repo's jam-server after the hand-over change). */
    @Test
    fun hostCanHandHostingToAListener() = runBlocking {
        val url = serverUrl ?: return@runBlocking
        val http = HttpClientFactory()
        val host = JamRoomClient(http)
        val guest = JamRoomClient(http)
        val code = JamRoomCode.generate()
        try {
            host.connect(url, code, JamRoomCode.newClientKey(), "Host", create = true).getOrThrow()
            val guestId = guest.connect(url, code, JamRoomCode.newClientKey(), "Guest", create = false).getOrThrow().you

            val promoted = async(start = CoroutineStart.UNDISPATCHED) {
                guest.events.filterIsInstance<JamRoomEvent.Presence>().first { it.host == guestId }
            }
            host.transferHost(guestId)
            assertEquals(guestId, withTimeout(5_000) { promoted.await() }.host)
        } finally {
            host.disconnect()
            guest.disconnect()
            http.close()
        }
    }
}
