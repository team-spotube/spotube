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

package org.spotube.spotube.core.history

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.QueueCollectionEntry
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.modules.plugin.PluginProvider
import org.spotube.spotube.modules.settings.UserSettingsSource
import kotlin.time.Clock

/**
 * Adds a track, and the collection it plays from, to the listening history once it was really listened to:
 * [LISTENED_MS] of it, or half of a shorter one. Pauses and seeks don't count, as in `ScrobbleManager`.
 * Created at start.
 */
class ListeningHistoryRecorder(
    private val player: AudioPlayerInterface,
    private val queue: AudioPlayerQueue,
    private val history: ListeningHistoryRepository,
    private val describer: CollectionDescriber,
    private val settings: UserSettingsSource,
    private val plugins: PluginProvider,
    private val nowEpochMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private val logger = Logger.withTag("ListeningHistory")

    private class Play(
        val entry: QueueEntry,
        val collection: QueueCollectionEntry?,
        val pluginId: String?,
    )

    /** One writer, so looking up a slow collection never lets a later play be filed before an earlier one. */
    private val plays = Channel<Play>(Channel.UNLIMITED)

    private var trackKey: String? = null
    private var listenedMs = 0L
    private var lastPositionMs = 0L
    private var isRecorded = false

    init {
        scope.launch { for (play in plays) record(play) }
        scope.launch {
            combine(
                queue.currentQueueEntryFlow,
                player.playerStateFlow,
                player.positionFlow,
                player.durationFlow,
            ) { entry, state, position, duration ->
                onTick(entry, state, position.inWholeMilliseconds, duration.inWholeMilliseconds)
            }.collect {}
        }
    }

    private fun onTick(
        entry: QueueEntry?,
        state: PlayerState,
        positionMs: Long,
        playerDurationMs: Long,
    ) {
        val key = entry?.historyKey()
        if (entry == null || key != trackKey) {
            trackKey = key
            restart(positionMs)
            return
        }
        val delta = positionMs - lastPositionMs
        lastPositionMs = positionMs
        if (state != PlayerState.PLAYING) return
        if (delta < 0) {
            // Back at the very beginning is a new play (repeat one), not a seek.
            if (positionMs <= RESTART_POSITION_MS) restart(positionMs)
            return
        }
        // A larger jump is a seek or a stall: nothing was heard.
        if (delta > MAX_TICK_MS) return
        listenedMs += delta
        if (isRecorded || listenedMs < thresholdMs(entry.durationMs().takeIf { it > 0 } ?: playerDurationMs)) return
        isRecorded = true
        if (settings.userSettings.value.listeningHistoryEnabled) {
            plays.trySend(Play(entry, queue.currentCollectionEntryFlow.value, plugins.selectedMetadataPlugin.value?.pluginId))
        }
    }

    private fun restart(positionMs: Long) {
        listenedMs = 0
        lastPositionMs = positionMs
        isRecorded = false
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun record(play: Play) {
        try {
            val playedAt = nowEpochMs()
            val collection = play.collection?.let { describer.describe(it, play.entry) }
            // Turned off while the collection was being looked up.
            if (!settings.userSettings.value.listeningHistoryEnabled) return
            history.record(
                track =
                    PlayedTrack(
                        entry = play.entry.forHistory(),
                        pluginId = play.pluginId.takeIf { play.entry is QueueEntry.StreamingTrack },
                        playedAtEpochMs = playedAt,
                    ),
                collection =
                    collection?.copy(
                        pluginId = play.pluginId.takeUnless { collection.isLocal },
                        playedAtEpochMs = playedAt,
                    ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.e(e) { "Failed to save the listening history" }
        }
    }

    private fun QueueEntry.historyKey(): String =
        when (this) {
            is QueueEntry.StreamingTrack -> track.id
            is QueueEntry.LocalTrack -> url
        }

    private fun QueueEntry.durationMs(): Long =
        when (this) {
            is QueueEntry.StreamingTrack -> track.durationMs
            is QueueEntry.LocalTrack -> duration
        }

    internal companion object {
        const val LISTENED_MS = 30_000L
        private const val MAX_TICK_MS = 2_000L
        private const val RESTART_POSITION_MS = 5_000L

        fun thresholdMs(durationMs: Long): Long = if (durationMs > 0) minOf(durationMs / 2, LISTENED_MS) else LISTENED_MS
    }
}
