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

package org.spotube.spotube.core.server

import co.touchlab.kermit.Logger
import com.sun.net.httpserver.HttpServer
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.audioplayer.DeviceAudioPlayerQueue
import org.spotube.spotube.core.audioplayer.FakeAudioPlayer
import org.spotube.spotube.core.audioplayer.FakeAudioPlayerQueueRepository
import org.spotube.spotube.core.audioplayer.FakeBlacklistRepository
import org.spotube.spotube.core.audioplayer.FakePluginProvider
import org.spotube.spotube.core.audioplayer.FakeSettingsProvider
import org.spotube.spotube.core.audioplayer.PersistedQueueState
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.audioplayer.recovery.PlaybackRecoveryService
import org.spotube.spotube.core.network.connectivity.NetworkMonitor
import org.spotube.spotube.core.network.connectivity.NetworkStatus
import org.spotube.spotube.modules.settings.UserSettings
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Tracks must be requested from the port the proxy really has, not from the configured one. */
class ProxyPortFallbackTest {
    private val proxyPort = ProxyPort()
    private val server =
        ProxyServer(proxyPort, Logger.withTag("test")) {
            routing { get("/stream/{id}") { call.respondText("ours ${call.parameters["id"]}") } }
        }
    private val player = FakeAudioPlayer()
    private val repository = FakeAudioPlayerQueueRepository()

    /** Another program that answers on the configured port, as in the report: every track is a 404. */
    private val otherProgram =
        HttpServer.create(InetSocketAddress(LOCAL, 0), 0).apply {
            createContext("/") {
                it.sendResponseHeaders(404, -1)
                it.close()
            }
            start()
        }
    private val takenPort = otherProgram.address.port

    @BeforeTest
    fun setup() {
        startKoin { modules(module { factory { (tag: String?) -> Logger.withTag(tag ?: "test") } }) }
    }

    @AfterTest
    fun teardown() {
        runBlocking { server.stop() }
        otherProgram.stop(0)
        stopKoin()
    }

    private fun queue(configuredPort: Int = takenPort) =
        DeviceAudioPlayerQueue(
            player,
            FakeSettingsProvider(UserSettings(playbackProxyServerPort = configuredPort)),
            repository,
            FakePluginProvider(),
            FakeBlacklistRepository(),
            proxyPort,
        )

    private fun track(id: String) =
        QueueEntry.StreamingTrack(
            MetadataTrack(
                id = id,
                title = id,
                durationMs = 200_000,
                trackNumber = 1,
                discNumber = 1,
                artists = emptyList(),
                album = null,
                thumbnails = null,
                explicit = false,
                popularity = 0,
                isrcCode = null,
                externalUri = null,
            ),
            url = "",
        )

    private suspend fun DeviceAudioPlayerQueue.play(
        vararg ids: String,
        index: Int = 0,
    ) = load(ids.map(::track), autoPlay = true, startPosition = index, collectionEntry = null)

    private fun urls() = player.playlistFlow.value.map { it.url }

    private fun urlsOn(
        port: Int,
        vararg ids: String,
    ) = ids.map { proxyTrackUrl(port, it) }

    private fun fetch(url: String) = URI(url).toURL().readText()

    private fun freePort() = ServerSocket(0).use { it.localPort }

    private suspend fun eventually(condition: () -> Boolean) =
        withTimeout(10.seconds) {
            while (!condition()) delay(10.milliseconds)
        }

    @Test
    fun `player urls reach our server when the configured port is taken`() =
        runBlocking {
            server.restart(LOCAL, takenPort)
            assertNotEquals(takenPort, server.port.value)

            queue().play("a", "b")

            assertEquals(listOf("ours a", "ours b"), urls().map(::fetch))
        }

    @Test
    fun `the configured port is used when it is free`() =
        runBlocking {
            val port = freePort()
            server.restart(LOCAL, port)

            queue(port).play("a")

            assertEquals(urlsOn(port, "a"), urls())
            assertEquals("ours a", fetch(urls().single()))
        }

    @Test
    fun `a track played before the server is up waits for its port`() =
        runBlocking {
            val queue = queue()
            val load = launch { queue.play("a") }
            delay(200.milliseconds)
            assertTrue(load.isActive)
            assertEquals(0, player.loadCallCount)

            server.restart(LOCAL, takenPort)
            load.join()

            assertEquals("ours a", fetch(urls().single()))
        }

    @Test
    fun `of two loads that waited for the port only the newer one plays`() =
        runBlocking {
            val queue = queue()
            val older = launch(start = CoroutineStart.UNDISPATCHED) { queue.play("old") }
            val newer = launch(start = CoroutineStart.UNDISPATCHED) { queue.play("new") }

            server.restart(LOCAL, takenPort)
            older.join()
            newer.join()

            assertEquals(1, player.loadCallCount)
            assertEquals(listOf("new"), player.playlistFlow.value.map { it.title })
        }

    @Test
    fun `a restored queue uses the port of this launch`() =
        runBlocking {
            repository.setState(PersistedQueueState(entries = listOf(track("a"), track("b")), currentIndex = 1))
            val queue = queue()
            server.restart(LOCAL, takenPort)

            eventually { queue.currentQueueEntryFlow.value != null }

            assertEquals(urlsOn(server.port.value!!, "a", "b"), urls())
            assertEquals(1, player.lastLoadStartPosition)
            assertFalse(player.lastLoadAutoPlay)
        }

    @Test
    fun `a server that can't start doesn't block the queue, which is repaired once it does`() =
        runBlocking {
            server.restart("192.0.2.1", takenPort) // Not an address of this device, so no port can be bound.
            assertIs<ProxyPort.State.Failed>(proxyPort.state.value)
            assertNull(proxyPort.await())
            val queue = queue()

            withTimeout(5.seconds) { queue.play("a") }
            assertNotEquals(urlsOn(takenPort, "a"), urls(), "another program may listen there")

            server.restart(LOCAL, takenPort)
            eventually { urls() == urlsOn(server.port.value!!, "a") }
            assertEquals("ours a", fetch(urls().single()))
        }

    @Test
    fun `waiting for a server that never comes up ends`() =
        runBlocking {
            assertNull(proxyPort.await(timeout = 50.milliseconds))
        }

    @Test
    fun `a playing queue moves to a new port and goes on where it was`() =
        runBlocking {
            val queue = playing("a", "b", "c", index = 1)
            val newPort = freePort()

            server.restart(LOCAL, newPort)
            eventually { urls() == urlsOn(newPort, "a", "b", "c") && player.lastLoadStartAt == 42.seconds }

            assertEquals(1, player.lastLoadStartPosition)
            assertTrue(player.lastLoadAutoPlay)
            assertEquals("ours b", fetch(player.currentMediaItemFlow.value!!.url))
            assertEquals(listOf("a", "b", "c"), queue.queueFlow.value.map { (it as QueueEntry.StreamingTrack).track.id })
        }

    @Test
    fun `a paused queue moves to a new port and stays paused`() =
        runBlocking {
            playing("a", "b", index = 1)
            player.setPlayerState(PlayerState.PAUSED)
            val newPort = freePort()

            server.restart(LOCAL, newPort)
            eventually { urls() == urlsOn(newPort, "a", "b") && player.lastLoadStartAt == 42.seconds }

            assertFalse(player.lastLoadAutoPlay)
        }

    @Test
    fun `a track that failed while the server moved plays on`() =
        runBlocking {
            playing("a")
            proxyPort.update(ProxyPort.State.Starting)
            delay(200.milliseconds)
            player.setPlayerState(PlayerState.IDLE)
            player.setPosition(0.seconds)
            player.resetCallCounts()

            proxyPort.update(ProxyPort.State.Bound(1))
            eventually { urls() == urlsOn(1, "a") && player.lastLoadStartAt == 42.seconds }

            assertTrue(player.lastLoadAutoPlay)
        }

    @Test
    fun `a track that recovery restarted while the server moved goes on where it was`() =
        runBlocking {
            playing("a")
            restartedByRecovery {
                proxyPort.update(ProxyPort.State.Bound(1))
                eventually { player.lastLoadStartAt != null }
            }

            assertEquals(urlsOn(1, "a"), urls())
            assertEquals(42.seconds, player.lastLoadStartAt)
            assertTrue(player.lastLoadAutoPlay)
        }

    @Test
    fun `a track paused after recovery restarted it stays paused where it was`() =
        runBlocking {
            playing("a")
            restartedByRecovery {
                player.setPlayerState(PlayerState.PAUSED)
                proxyPort.update(ProxyPort.State.Bound(1))
                eventually { player.lastLoadStartAt != null }
            }

            assertEquals(42.seconds, player.lastLoadStartAt)
            assertFalse(player.lastLoadAutoPlay)
        }

    @Test
    fun `the second copy of a repeated track stays current when the queue moves`() =
        runBlocking {
            playing("a", "b", "a", "c", index = 2)

            proxyPort.update(ProxyPort.State.Bound(1))
            eventually { player.lastLoadStartAt != null }

            assertEquals(urlsOn(1, "a", "b", "a", "c"), urls())
            assertEquals(2, player.lastLoadStartPosition)
        }

    @Test
    fun `the second copy of a repeated track is saved as the current one`() =
        runBlocking {
            playing("a", "b", "a", "c", index = 2)

            assertEquals(2, repository.getPersistedState()?.currentIndex)
        }

    @Test
    fun `tracks added while the queue moves are kept`() =
        runBlocking {
            val queue = playing("a", "b")

            whileTheQueueMoves { queue.addAllToQueue(listOf(track("c"))) }

            eventually { urls() == urlsOn(1, "a", "b", "c") }
        }

    @Test
    fun `a track removed while the queue moves is gone`() =
        runBlocking {
            val queue = playing("a", "b")

            whileTheQueueMoves {
                proxyPort.await()
                queue.removeFromQueue(track("b"))
            }

            assertEquals(urlsOn(1, "a"), urls())
        }

    @Test
    fun `a queue played while the old one moves replaces it`() =
        runBlocking {
            val queue = playing("a", "b")

            whileTheQueueMoves { queue.play("new") }

            assertEquals(urlsOn(1, "new"), urls())
        }

    @Test
    fun `an entry can be removed after the port changed`() =
        runBlocking {
            val queue = playing("a", "b")
            val newPort = freePort()
            server.restart(LOCAL, newPort)
            eventually { urls() == urlsOn(newPort, "a", "b") }

            queue.removeFromQueue(track("b"))

            assertEquals(urlsOn(newPort, "a"), urls())
        }

    @Test
    fun `changing only the host keeps a fallback port`() =
        runBlocking {
            playing("a")
            val port = server.port.value
            val loads = player.loadCallCount

            server.restart("0.0.0.0", takenPort)

            assertEquals(port, server.port.value)
            assertEquals("ours a", fetch(urls().single()))
            assertEquals(loads, player.loadCallCount)
        }

    /** A queue playing at 0:42 from the fallback port. */
    private suspend fun playing(
        vararg ids: String,
        index: Int = 0,
    ): DeviceAudioPlayerQueue {
        server.restart(LOCAL, takenPort)
        val queue = queue()
        queue.play(*ids, index = index)
        player.setPlayerState(PlayerState.PLAYING)
        player.setPosition(42.seconds)
        // The follower starts on another thread; it must have seen this port before it changes.
        delay(200.milliseconds)
        return queue
    }

    /** The player fails while the server restarts, and recovery starts the track again from 0 before [action]. */
    private suspend fun restartedByRecovery(action: suspend () -> Unit) {
        val recovery =
            PlaybackRecoveryService(
                audioPlayer = player,
                networkMonitor = OnlineNetworkMonitor,
                invalidateStreamUrl = {},
                retryDelays = listOf(100.milliseconds),
            )
        try {
            delay(200.milliseconds)
            proxyPort.update(ProxyPort.State.Starting)
            delay(200.milliseconds)
            player.setPlayerState(PlayerState.IDLE)
            player.emitError(IllegalStateException("Connection refused"))
            eventually { player.playerStateFlow.value == PlayerState.BUFFERING }
            assertEquals(0.seconds, player.positionFlow.value)
            action()
        } finally {
            recovery.dispose()
        }
    }

    private object OnlineNetworkMonitor : NetworkMonitor {
        override val status = MutableStateFlow(NetworkStatus.Online)
        override val networkChanges = emptyFlow<Unit>()

        override fun refresh() = Unit
    }

    /** [action] waits for the new port, then goes on after the move has read the queue but before the player gets it. */
    private suspend fun whileTheQueueMoves(action: suspend () -> Unit) =
        coroutineScope {
            proxyPort.update(ProxyPort.State.Starting)
            val running = launch(start = CoroutineStart.UNDISPATCHED) { action() }
            val moving = CountDownLatch(1)
            player.beforeLoad = {
                player.beforeLoad = {}
                moving.countDown()
                delay(300.milliseconds)
            }
            proxyPort.update(ProxyPort.State.Bound(1))
            // Blocks this thread on purpose: the action resumes on it, so the move always comes first.
            assertTrue(moving.await(10, TimeUnit.SECONDS))
            running.join()
            // The move ends by itself; without the lock it would apply after the action.
            delay(500.milliseconds)
        }

    private companion object {
        const val LOCAL = "127.0.0.1"
    }
}
