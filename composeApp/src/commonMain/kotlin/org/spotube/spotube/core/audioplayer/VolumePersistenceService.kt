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

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.spotube.spotube.core.di.injectLogger
import org.spotube.spotube.modules.settings.SettingsRepository
import kotlin.time.Duration.Companion.milliseconds

/**
 * Restores the local player's volume on startup and saves later changes as
 * `UserSettings.playerVolume` (Koin, created at start). Saves are debounced so dragging the volume
 * slider writes only the value the user settles on.
 */
@OptIn(FlowPreview::class)
class VolumePersistenceService(
    private val audioPlayer: AudioPlayerInterface,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
) : KoinComponent {
    private val logger by injectLogger<VolumePersistenceService>()

    init {
        scope.launch {
            applySavedVolume()
            observeVolumeChanges()
        }
    }

    private suspend fun applySavedVolume() {
        val saved = try {
            settings.getCurrentSettings().playerVolume.coerceIn(0f, 1f)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.w(e) { "Could not read the saved player volume" }
            return
        }
        try {
            audioPlayer.setVolume(saved)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.w(e) { "Could not apply the saved player volume" }
        }
    }

    private suspend fun observeVolumeChanges() {
        audioPlayer.volumeFlow
            .drop(1)
            .distinctUntilChanged()
            .debounce(SAVE_DEBOUNCE)
            .collect { volume ->
                val clamped = volume.coerceIn(0f, 1f)
                try {
                    val current = settings.getCurrentSettings()
                    if (current.playerVolume != clamped) {
                        settings.updateSettings(current.copy(playerVolume = clamped))
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.w(e) { "Could not save the player volume" }
                }
            }
    }

    private companion object {
        val SAVE_DEBOUNCE = 400.milliseconds
    }
}
