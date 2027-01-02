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

package org.spotube.spotube.core.audioplayer

import co.touchlab.kermit.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.spotube.plugin_interfaces.plugin_apis.audio.StreamProtocol
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.server.ProxyPort
import java.util.concurrent.CountDownLatch
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

class DeviceAudioPlayerQueueRestoreTest {
    @BeforeTest
    fun setup() {
        startKoin { modules(module { factory { (tag: String?) -> Logger.withTag(tag ?: "test") } }) }
    }

    @AfterTest
    fun teardown() = stopKoin()

    private fun entry(id: String) =
        QueueEntry.StreamingTrack(
            track =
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
            url = "http://127.0.0.1:1/stream/$id",
            protocol = StreamProtocol.PROGRESSIVE,
        )

    private fun saved() =
        FakeAudioPlayerQueueRepository().apply {
            setState(PersistedQueueState(entries = listOf(entry("old")), currentIndex = 0))
        }

    private fun queue(
        player: FakeAudioPlayer,
        repository: QueueStateRepository,
    ) = DeviceAudioPlayerQueue(
        player,
        FakeSettingsProvider(),
        repository,
        FakePluginProvider(),
        FakeBlacklistRepository(),
        ProxyPort().apply { update(ProxyPort.State.Bound(1)) },
    )

    /** Restoring runs on Dispatchers.IO. Keeps that busy until [action] is done. */
    private suspend fun beforeRestoring(action: suspend () -> Unit) =
        coroutineScope {
            val release = CountDownLatch(1)
            val threads = maxOf(64, Runtime.getRuntime().availableProcessors())
            val busy = CountDownLatch(threads)
            repeat(threads) {
                launch(Dispatchers.IO) {
                    busy.countDown()
                    release.await()
                }
            }
            try {
                busy.await()
                action()
            } finally {
                release.countDown()
            }
        }

    @Test
    fun `a queue played before the saved one is restored is kept and saved`() =
        runBlocking {
            val player = FakeAudioPlayer()
            val repository = saved()
            beforeRestoring {
                queue(player, repository).load(listOf(entry("new")), autoPlay = true, startPosition = 0, collectionEntry = null)
            }
            // The queue is saved again once restoring is over.
            withTimeout(5_000) {
                while (repository.getPersistedState()?.entries?.map { it.title() } != listOf("new")) {
                    if (player.playlistFlow.value.map { it.title } != listOf("new")) break
                    delay(10)
                }
            }
            assertEquals(listOf("new"), player.playlistFlow.value.map { it.title })
        }

    @Test
    fun `removing a track that is not queued keeps the saved queue`() =
        runBlocking {
            val player = FakeAudioPlayer()
            beforeRestoring { queue(player, saved()).removeFromQueue(entry("other")) }

            withTimeoutOrNull(5_000) {
                while (player.playlistFlow.value.isEmpty()) delay(10)
            }
            assertEquals(listOf("old"), player.playlistFlow.value.map { it.title })
        }

    private fun QueueEntry.title() = (this as QueueEntry.StreamingTrack).track.title
}
