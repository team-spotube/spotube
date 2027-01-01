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

package org.spotube.spotube.modules.settings

import spotube.composeapp.generated.resources.Res
import org.jetbrains.compose.resources.ExperimentalResourceApi
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.spotube.spotube.AppBuildInfo
import org.spotube.spotube.core.history.ListeningHistoryRepository
import org.spotube.spotube.core.paths.Paths
import org.spotube.spotube.modules.update.AppUpdateCheckState
import org.spotube.spotube.modules.update.AppUpdateService

interface SettingsProvider {
    val settingsState: StateFlow<UserSettings?>
}

class SettingsViewModel(
    private val repository: SettingsRepository,
    private val paths: Paths,
    private val listeningHistory: ListeningHistoryRepository,
    private val appUpdateService: AppUpdateService,
) : ViewModel(),
    SettingsProvider {
    override val settingsState = repository.userSettings

    /** The version this build reports, as `6.2.1` and its build number. */
    val appVersion: String = AppBuildInfo.VERSION
    val appBuildNumber: Int = AppBuildInfo.BUILD_NUMBER

    val updateCheckState: StateFlow<AppUpdateCheckState> = appUpdateService.checkState

    fun checkForUpdates() = appUpdateService.checkNow()

    private val _changelog = MutableStateFlow<String?>(null)

    /** The bundled changelog while its dialog is open. */
    val changelog: StateFlow<String?> = _changelog.asStateFlow()

    @OptIn(ExperimentalResourceApi::class)
    fun showChangelog() {
        viewModelScope.launch { _changelog.value = Res.readBytes("files/changelog.md").decodeToString() }
    }

    fun dismissChangelog() {
        _changelog.value = null
    }

    private val _isEqualizerOpen = MutableStateFlow(false)
    val isEqualizerOpen: StateFlow<Boolean> = _isEqualizerOpen.asStateFlow()

    fun showEqualizer() {
        _isEqualizerOpen.value = true
    }

    fun dismissEqualizer() {
        _isEqualizerOpen.value = false
    }

    private val _isConfirmingHistoryClear = MutableStateFlow(false)
    val isConfirmingHistoryClear: StateFlow<Boolean> = _isConfirmingHistoryClear.asStateFlow()

    fun askToClearHistory() {
        _isConfirmingHistoryClear.value = true
    }

    fun cancelHistoryClear() {
        _isConfirmingHistoryClear.value = false
    }

    fun clearHistory() {
        _isConfirmingHistoryClear.value = false
        viewModelScope.launch { listeningHistory.clear() }
    }

    fun downloadFolderPath(settings: UserSettings): String = settings.downloadFolderPath(paths)

    fun updateSettings(transform: UserSettings.() -> UserSettings) {
        viewModelScope.launch {
            // Get current state, apply transform, and save
            val currentSettings = settingsState.value ?: return@launch
            val newSettings = currentSettings.transform()
            repository.updateSettings(newSettings)
        }
    }
}
