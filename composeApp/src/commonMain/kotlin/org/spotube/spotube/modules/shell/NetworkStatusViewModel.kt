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

package org.spotube.spotube.modules.shell

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.spotube.spotube.core.audioplayer.recovery.PlaybackRecoveryService
import org.spotube.spotube.core.audioplayer.recovery.PlaybackRecoveryState
import org.spotube.spotube.core.network.connectivity.NetworkMonitor
import org.spotube.spotube.core.network.connectivity.NetworkStatus

sealed interface NetworkStatusBannerKind {
    data object Hidden : NetworkStatusBannerKind
    data object Offline : NetworkStatusBannerKind
    data object WaitingForNetwork : NetworkStatusBannerKind
    data class Retrying(val attempt: Int, val maxAttempts: Int) : NetworkStatusBannerKind
    data object Failed : NetworkStatusBannerKind
}

data class NetworkStatusUiState(
    val banner: NetworkStatusBannerKind = NetworkStatusBannerKind.Hidden
)

/** Drives the slim connectivity/playback-recovery strip above the player. */
class NetworkStatusViewModel(
    networkMonitor: NetworkMonitor,
    private val recoveryService: PlaybackRecoveryService
) : ViewModel() {
    private val dismissedOffline = MutableStateFlow(false)

    init {
        viewModelScope.launch {
            networkMonitor.status.collect { status ->
                if (status == NetworkStatus.Online) dismissedOffline.value = false
            }
        }
    }

    val uiState: StateFlow<NetworkStatusUiState> = combine(
        networkMonitor.status,
        recoveryService.state,
        dismissedOffline
    ) { status, recovery, dismissed ->
        val banner = when {
            recovery is PlaybackRecoveryState.WaitingForNetwork -> NetworkStatusBannerKind.WaitingForNetwork
            recovery is PlaybackRecoveryState.Retrying ->
                NetworkStatusBannerKind.Retrying(recovery.attempt, recovery.maxAttempts)
            recovery is PlaybackRecoveryState.Failed -> NetworkStatusBannerKind.Failed
            status == NetworkStatus.Offline && recovery is PlaybackRecoveryState.Idle && !dismissed ->
                NetworkStatusBannerKind.Offline
            else -> NetworkStatusBannerKind.Hidden
        }
        NetworkStatusUiState(banner)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), NetworkStatusUiState())

    fun retry() {
        recoveryService.retryNow()
    }

    fun dismiss() {
        if (recoveryService.state.value is PlaybackRecoveryState.Idle) {
            dismissedOffline.value = true
        } else {
            recoveryService.dismiss()
        }
    }
}
