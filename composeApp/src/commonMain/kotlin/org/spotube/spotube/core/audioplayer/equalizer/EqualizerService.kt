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

package org.spotube.spotube.core.audioplayer.equalizer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.output.AudioOutputService
import org.spotube.spotube.core.di.injectLogger
import org.spotube.spotube.modules.settings.UserSettingsSource

/**
 * Keeps the local player's equalizer in step with `UserSettings.equalizer` (Koin, created at
 * start). Only the device's own output is equalized: remote devices and Jam peers apply their own.
 *
 * While the user edits, [preview] carries the unsaved curve so it is heard immediately; saving to
 * the settings store happens separately (and later) in `EqualizerViewModel`.
 */
class EqualizerService(
    private val audioPlayer: AudioPlayerInterface,
    settings: UserSettingsSource,
    outputs: AudioOutputService) : KoinComponent {
    private val logger by injectLogger<EqualizerService>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val preview = MutableStateFlow<EqualizerSettings?>(null)

    init {
        scope.launch {
            // With per-output profiles, switching outputs switches the curve.
            val outputId = outputs.current.map { it?.id }.distinctUntilChanged()
            combine(settings.userSettings, preview, outputId) { saved, pending, output ->
                (pending ?: saved.equalizer).normalized().forOutput(output).activeCurve()
            }
                .distinctUntilChanged()
                // A drag produces curves faster than a player applies them: only the latest matters.
                .conflate()
                .collect { curve ->
                    try {
                        audioPlayer.setEqualizer(curve)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logger.w(e) { "Could not apply the equalizer" }
                    }
                }
        }
    }

    /** Plays [settings] right away, ahead of saving it. */
    fun preview(settings: EqualizerSettings) {
        preview.value = settings
    }

    /** Drops the preview once [settings] (what it showed) is saved; a newer preview is kept. */
    fun endPreview(settings: EqualizerSettings) {
        preview.compareAndSet(settings, null)
    }
}
