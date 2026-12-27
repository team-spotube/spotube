/* Copyright (C) 2026 Kingkor Roy Tirtho and Spotube Contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.spotube.spotube.modules.library.local

import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.QueueEntry

/** Display-ready local track used by all three collection detail screens. */
interface LocalCollectionTrack {
    val path: String
    val title: String
    val subtitle: String?
    val durationLabel: String?
    val artwork: ByteArray?
}

/** The track the player is on, for marking its row. */
data class LocalCurrentTrack(
    val path: String,
    val isPlaying: Boolean,
)

internal fun localCurrentTrack(
    entry: QueueEntry?,
    state: PlayerState,
): LocalCurrentTrack? = (entry as? QueueEntry.LocalTrack)?.let { LocalCurrentTrack(it.url, state == PlayerState.PLAYING) }
