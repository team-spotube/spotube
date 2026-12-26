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

package org.spotube.spotube.core.remote

import co.touchlab.kermit.Logger
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import org.jetbrains.compose.resources.StringResource
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrackAPI
import org.spotube.spotube.core.audioplayer.DeviceAudioPlayerQueue
import org.spotube.spotube.core.audioplayer.FakeAudioPlayer
import org.spotube.spotube.core.audioplayer.FakeAudioPlayerQueueRepository
import org.spotube.spotube.core.audioplayer.FakeBlacklistRepository
import org.spotube.spotube.core.audioplayer.FakeMetadataTrackAPI
import org.spotube.spotube.core.audioplayer.FakePluginProvider
import org.spotube.spotube.core.audioplayer.FakePluginService
import org.spotube.spotube.core.audioplayer.MediaItem
import org.spotube.spotube.core.i18n.getString
import org.spotube.spotube.core.jam.JamRole
import org.spotube.spotube.core.jam.JamRoomClient
import org.spotube.spotube.core.jam.JamRoomService
import org.spotube.spotube.core.network.HttpClientFactory
import org.spotube.spotube.core.server.FakeAudioPluginService
import org.spotube.spotube.core.server.FakeAudioPluginSource
import org.spotube.spotube.core.server.FakeStreamingAudioPlayerQueue
import org.spotube.spotube.core.server.FakeTrackSourceRepository
import org.spotube.spotube.core.server.FakeUserSettingsSource
import org.spotube.spotube.core.server.StreamingUrlRepository
import org.spotube.spotube.core.server.proxiedTrackId
import org.spotube.spotube.modules.settings.SettingsProvider
import org.spotube.spotube.modules.settings.UserSettings
import org.spotube.spotube.modules.settings.UserSettingsStore
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.radio_start_failed
import spotube.composeapp.generated.resources.radio_starting
import spotube.composeapp.generated.resources.radio_unavailable
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration

/** "Start radio" from the menu action down to what the player loads. */
class RequestRadioTest {
    private val oldQueue = listOf(MediaItem("Old", "", "", Duration.ZERO, "", "http://old"))
    private val player = FakeAudioPlayer().apply { setPlaylist(oldQueue) }

    /** The queue waits for these before it loads anything. */
    private val settings = MutableStateFlow<UserSettings?>(UserSettings())
    private lateinit var http: HttpClientFactory
    private lateinit var remote: RemoteControlClient

    @BeforeTest
    fun setup() {
        startKoin { modules(module { factory { (tag: String?) -> Logger.withTag(tag ?: "test") } }) }
        http = HttpClientFactory()
        remote = RemoteControlClient(http)
    }

    @AfterTest
    fun teardown() {
        http.close()
        stopKoin()
    }

    private fun track(id: String) =
        MetadataTrack(
            id = id,
            title = "Track $id",
            durationMs = 200_000L,
            trackNumber = 1,
            discNumber = 1,
            artists = emptyList(),
            album = null,
            thumbnails = emptyList(),
            explicit = false,
            popularity = 50,
            isrcCode = null,
            externalUri = null,
        )

    /** The seed followed by 49 others, like Spotify's radio playlists. */
    private val playlist = (0 until 50).map { track("t$it") }

    private suspend fun controller(
        jamRole: JamRole? = null,
        blacklisted: List<MetadataTrack> = emptyList(),
        recommend: suspend (seed: String, limit: Int) -> List<MetadataTrack>,
    ): RemotePlaybackController {
        val plugins =
            FakePluginProvider(
                FakePluginService(
                    object : MetadataTrackAPI by FakeMetadataTrackAPI() {
                        override suspend fun recommendationsBasedOnTracks(
                            seedTrackIds: List<String>,
                            limit: Int,
                        ): List<MetadataTrack> = recommend(seedTrackIds.single(), limit)
                    },
                ),
            )
        val blacklist = FakeBlacklistRepository()
        blacklisted.forEach { blacklist.toggleTrack(it) }
        val settingsProvider =
            object : SettingsProvider {
                override val settingsState = settings
            }
        val queue = DeviceAudioPlayerQueue(player, settingsProvider, FakeAudioPlayerQueueRepository(), plugins, blacklist)
        val audioPlugins = FakeAudioPluginSource(FakeAudioPluginService("audio"))
        val sources = FakeTrackSourceRepository()
        val settingsStore =
            object : UserSettingsStore {
                override val userSettings = MutableStateFlow(UserSettings())

                override suspend fun updateSettings(newSettings: UserSettings) = Unit
            }
        val jam =
            JamRoomService(
                JamRoomClient(http),
                player,
                queue,
                settingsStore,
                audioPlugins,
                sources,
                StreamingUrlRepository(audioPlugins, FakeStreamingAudioPlayerQueue(), sources, FakeUserSettingsSource()),
                {},
            )
        jam.setRole(jamRole)
        return RemotePlaybackController(remote, plugins, queue, blacklist, jam)
    }

    private fun JamRoomService.setRole(role: JamRole?) {
        val field = JamRoomService::class.java.getDeclaredField("_role").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (field.get(this) as MutableStateFlow<JamRole?>).value = role
    }

    private suspend fun assertPlays(expected: List<MetadataTrack>) {
        val queue = withTimeout(10_000) { player.playlistFlow.first { it != oldQueue } }
        assertEquals(expected.map { it.id }, queue.map { proxiedTrackId(it.url) })
        assertEquals(0, player.lastLoadStartPosition)
        assertEquals(true, player.lastLoadAutoPlay)
    }

    @Test
    fun `plays the seed followed by its whole radio, each track once`() =
        runBlocking {
            controller { _, limit -> playlist.take(limit) + playlist.take(2) }.requestRadio(playlist.first())
            assertPlays(playlist)
        }

    @Test
    fun `plays the whole radio with the Spotify plugin, which takes the limit as the offset`() =
        runBlocking {
            controller { _, offset -> playlist.drop(offset).take(25) }.requestRadio(playlist.first())
            assertPlays(playlist)
        }

    @Test
    fun `keeps the queue and tells the user when the radio can't start`() =
        runBlocking {
            val outcomes =
                listOf(
                    Res.string.radio_unavailable to controller { _, _ -> emptyList() },
                    Res.string.radio_unavailable to controller(blacklisted = playlist.drop(1)) { _, limit -> playlist.take(limit) },
                    Res.string.radio_start_failed to controller { _, _ -> error("offline") },
                    Res.string.radio_start_failed to controller(JamRole.Guest) { _, limit -> playlist.take(limit) },
                )
            for ((message, controller) in outcomes) {
                val messages = async(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { controller.events.take(2).toList() }
                controller.requestRadio(playlist.first())
                val expected = listOf(getString(Res.string.radio_starting, "Track t0"), getString(message))
                assertEquals(expected, withTimeout(10_000) { messages.await() })
                assertEquals(oldQueue, player.playlistFlow.value)
            }
        }

    @Test
    fun `starting another radio drops the first one, even when its tracks are already being loaded`() =
        runBlocking {
            settings.value = null
            val controller =
                controller { seed, _ ->
                    if (seed == "t1") {
                        settings.subscriptionCount.first { it == 0 }
                        settings.value = UserSettings()
                    }
                    listOf(track("other"))
                }
            val messages = CopyOnWriteArrayList<String>()
            val collecting = launch(Dispatchers.Unconfined) { controller.events.collect(messages::add) }
            controller.requestRadio(track("t0"))
            withTimeout(10_000) { settings.subscriptionCount.first { it == 1 } }
            controller.requestRadio(track("t1"))

            assertPlays(listOf(track("t1"), track("other")))
            assertEquals(listOf("t0", "t1").map { getString(Res.string.radio_starting, "Track $it") }, messages.toList())
            collecting.cancel()
        }

    @Test
    fun `plays the radio on the connected device, once a picker that was open is answered`() =
        runBlocking {
            val commands = Channel<RemoteControlCommand>(Channel.UNLIMITED)
            val json = Json { ignoreUnknownKeys = true }
            val device =
                embeddedServer(CIO, host = "127.0.0.1", port = 0) {
                    install(WebSockets)
                    routing {
                        webSocket("/control") {
                            send(Frame.Text(json.encodeToString<RemoteControlEvent>(RemoteControlEvent.Connected)))
                            for (frame in incoming) {
                                commands.send(json.decodeFromString<CommandEnvelope>((frame as Frame.Text).readText()).command)
                            }
                        }
                    }
                }.start()
            try {
                remote.connect(
                    "127.0.0.1",
                    device.engine
                        .resolvedConnectors()
                        .first()
                        .port,
                    "id",
                    "name",
                )
                withTimeout(10_000) { remote.connectionState.first { it is ConnectionState.Connected } }
                val controller = controller(blacklisted = listOf(playlist[1])) { _, limit -> playlist.take(limit) }
                controller.requestTrackAddToQueue(track("mine"))
                controller.requestRadio(playlist.first())
                assertNull(withTimeoutOrNull(500) { controller.pendingRequest.first { it?.title != "Track mine" } })
                controller.playOnRemote()
                assertEquals(RemoteControlCommand.AddTrackToQueue(track("mine")), withTimeout(10_000) { commands.receive() })

                withTimeout(10_000) { controller.pendingRequest.first { it != null } }
                controller.playOnRemote()
                val received = withTimeout(10_000) { List(2) { commands.receive() } }
                val expected =
                    listOf(
                        RemoteControlCommand.PlayTrack(playlist.first()),
                        RemoteControlCommand.AddTracksToQueue(playlist.drop(2)),
                    )
                assertEquals(expected, received)
                assertEquals(oldQueue, player.playlistFlow.value)
            } finally {
                device.stop(0, 0)
            }
        }
}
