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
import org.spotube.spotube.core.audioplayer.QueueEntry

/** How the room's list changed between two versions, by [JamMediaItem.entryId]. */
internal data class JamListChange(val added: List<JamMediaItem>, val removed: List<JamMediaItem>)

internal fun diffRoomItems(before: List<JamMediaItem>, after: List<JamMediaItem>): JamListChange {
    val beforeIds = before.mapTo(HashSet()) { it.entryId }
    val afterIds = after.mapTo(HashSet()) { it.entryId }
    return JamListChange(
        added = after.filter { it.entryId !in beforeIds },
        removed = before.filter { it.entryId !in afterIds })
}

/** What identifies a room song inside a player queue: the track and who added it. */
internal fun QueueEntry.jamKey(): String = when (this) {
    is QueueEntry.StreamingTrack -> "${track.id}|$addedBy"
    is QueueEntry.LocalTrack -> "${JamMediaItem.localTrackKey(url)}|$addedBy"
}

internal fun JamMediaItem.jamKey(): String = "$key|$addedBy"

/**
 * The loop mode to hold while the song that is playing has been removed from the room.
 * It must finish, then the player moves on: "loop one" would repeat it forever, so it
 * becomes "loop all"; with nothing left in the room it stops after the song.
 */
internal fun loopWhileRemovedSongPlays(before: LoopState, roomIsEmpty: Boolean): LoopState = when {
    roomIsEmpty -> LoopState.NONE
    before == LoopState.ONE -> LoopState.ALL
    else -> before
}

/** The room's list after [command] from [from], or null when it changes nothing. */
internal fun applyRoomCommand(
    items: List<JamMediaItem>,
    command: JamCommand,
    from: String,
    hostId: String,
    newEntryId: () -> String,
    coHosts: Set<String> = emptySet()): List<JamMediaItem>? {
    val result = when (command) {
        is JamCommand.Add -> {
            var bytes = items.sumOf { it.approxBytes }
            val fitting = mutableListOf<JamMediaItem>()
            for (raw in command.items) {
                val item = raw.sanitized() ?: continue
                if (items.size + fitting.size >= MAX_ROOM_ITEMS || bytes + item.approxBytes > MAX_ROOM_BYTES) break
                bytes += item.approxBytes
                fitting += item.copy(addedBy = from, entryId = newEntryId())
            }
            items + fitting
        }
        // Anyone removes what they added; the host and co-hosts remove anything.
        is JamCommand.Remove -> items.filterNot {
            it.entryId in command.entryIds && (isHostLike(from, hostId, coHosts) || it.addedBy == from)
        }
        is JamCommand.Kick, is JamCommand.SetCoHost -> items
    }
    return result.takeIf { it.size != items.size }
}

/** The host, or someone the host made a co-host. */
internal fun isHostLike(id: String, hostId: String, coHosts: Set<String>): Boolean =
    id.isNotBlank() && (id == hostId || id in coHosts)

/** The co-host set after [command] from [from], or null when it changes nothing or isn't allowed. The host can't be demoted. */
internal fun applyCoHostCommand(coHosts: Set<String>, command: JamCommand.SetCoHost, from: String, hostId: String): Set<String>? {
    val target = command.target
    if (!isHostLike(from, hostId, coHosts) || target.isBlank() || target.length > MAX_ID_LENGTH || target == hostId) return null
    val next = if (command.on) coHosts + target else coHosts - target
    return next.takeIf { it != coHosts && it.size <= MAX_CO_HOSTS }
}

internal const val MAX_ROOM_ITEMS = 300
internal const val MAX_CO_HOSTS = 20
internal const val MAX_ID_LENGTH = 200

/** Under the room server's 512 KB frame limit, with room for the envelope. */
internal const val MAX_ROOM_BYTES = 400_000
