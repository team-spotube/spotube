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

package org.spotube.spotube.modules.update

import co.touchlab.kermit.Logger
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.Json
import org.koin.core.component.KoinComponent
import org.spotube.spotube.AppBuildInfo
import org.spotube.spotube.core.network.HttpClientFactory
import org.spotube.spotube.modules.settings.SettingsRepository
import org.spotube.spotube.openUrlInBrowser
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

data class AvailableAppUpdate(
    val tag: String,
    val releaseNotesMarkdown: String,
    val downloadUrl: String,
    val sha256: String?)

/** What the update dialog shows while [AppUpdateService.installUpdate] runs. */
sealed interface AppUpdateInstallState {
    data object Idle : AppUpdateInstallState
    data class Downloading(val percent: Int) : AppUpdateInstallState
    data object NeedsInstallPermission : AppUpdateInstallState
    data object Failed : AppUpdateInstallState
}

/** The outcome of the last manual "Check for updates" press, shown in Settings. */
sealed interface AppUpdateCheckState {
    data object Idle : AppUpdateCheckState
    data object Checking : AppUpdateCheckState
    data object UpToDate : AppUpdateCheckState
    data object Failed : AppUpdateCheckState
}

/**
 * Checks the download repository's `version.json` ([APP_UPDATE_MANIFEST_URL]) for a newer app version on startup and
 * exposes it for [AppUpdateDialog]. Where the platform can install packages ([installer], Android) the dialog's
 * Update button downloads and installs it; elsewhere it opens [APP_UPDATE_PAGE_URL]. This is an app-scoped singleton
 * (not a ViewModel) since the check runs once for the whole process, independent of any screen's lifecycle.
 */
class AppUpdateService(
    private val settingsRepository: SettingsRepository,
    private val httpClientFactory: HttpClientFactory,
    private val installer: AppUpdateInstaller?) : KoinComponent {
    private val logger = Logger.withTag("AppUpdateService")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val json = Json { ignoreUnknownKeys = true }

    private val _availableUpdate = MutableStateFlow<AvailableAppUpdate?>(null)
    val availableUpdate: StateFlow<AvailableAppUpdate?> = _availableUpdate.asStateFlow()

    private val _installState = MutableStateFlow<AppUpdateInstallState>(AppUpdateInstallState.Idle)
    val installState: StateFlow<AppUpdateInstallState> = _installState.asStateFlow()

    private val _checkState = MutableStateFlow<AppUpdateCheckState>(AppUpdateCheckState.Idle)
    val checkState: StateFlow<AppUpdateCheckState> = _checkState.asStateFlow()

    private val checkMutex = Mutex()
    // The newest offer from the last successful check, so coming back to the app can show it again without a request.
    private var latestOffer: AvailableAppUpdate? = null
    private var lastSuccessfulCheck: TimeMark? = null

    init {
        scope.launch {
            checkForUpdate(manual = false)
        }
    }

    /** The Settings "Check for updates" button: ignores the auto-check switch and any ignored version. */
    fun checkNow() {
        if (_checkState.value == AppUpdateCheckState.Checking) return
        _checkState.value = AppUpdateCheckState.Checking
        scope.launch {
            _checkState.value = checkForUpdate(manual = true)
        }
    }

    /**
     * Called whenever the app comes back to the foreground. With "Automatically check for updates" on, a newer
     * version is offered again every time, however often it was dismissed; the manifest itself is re-fetched at most
     * once every [RECHECK_INTERVAL].
     */
    fun onAppResumed() {
        if (_availableUpdate.value != null || _installState.value is AppUpdateInstallState.Downloading) return
        scope.launch {
            if (!settingsRepository.getCurrentSettings().autoCheckForUpdates) return@launch
            val checkedAt = lastSuccessfulCheck
            if (checkedAt != null && checkedAt.elapsedNow() < RECHECK_INTERVAL) {
                latestOffer?.let { if (_availableUpdate.value == null) _availableUpdate.value = it }
            } else {
                checkForUpdate(manual = false)
            }
        }
    }

    /**
     * Fetches the manifest and, when a newer version is offered, publishes it as [availableUpdate].
     * Returns [AppUpdateCheckState.UpToDate] or [AppUpdateCheckState.Failed] for the manual check to show,
     * [AppUpdateCheckState.Idle] when nothing is to be said (the update dialog speaks for itself).
     */
    private suspend fun checkForUpdate(manual: Boolean): AppUpdateCheckState {
        if (manual) checkMutex.lock() else if (!checkMutex.tryLock()) return AppUpdateCheckState.Idle
        try {
            // Read directly from DataStore so the check honors persisted preferences,
            // rather than the repository StateFlow's default value during startup.
            val settings = settingsRepository.getCurrentSettings()
            if (!manual && !settings.autoCheckForUpdates) return AppUpdateCheckState.Idle

            val currentVersion = AppReleaseSelector.parseTag(AppBuildInfo.VERSION)
            if (currentVersion == null) {
                logger.w { "Ignoring update check for invalid app version: ${AppBuildInfo.VERSION}" }
                return AppUpdateCheckState.Failed
            }

            // raw.githubusercontent.com keeps a file for 5 minutes; a new query makes it serve the current one, so a
            // release shows up right after it is published.
            val response = httpClientFactory.default.get(
                "$APP_UPDATE_MANIFEST_URL?t=${Clock.System.now().toEpochMilliseconds()}")
            if (!response.status.isSuccess()) {
                logger.w { "Update manifest answered ${response.status}" }
                return AppUpdateCheckState.Failed
            }
            val manifest = json.decodeFromString<AppUpdateManifest>(response.bodyAsText())
            if (!manifest.hasTrustedUrl) {
                logger.w { "Ignoring update manifest with an untrusted url: ${manifest.url}" }
                return AppUpdateCheckState.Failed
            }

            lastSuccessfulCheck = TimeSource.Monotonic.markNow()
            // Dismissing the dialog never silences a version, so nothing is ignored here.
            val release = AppReleaseSelector.select(
                currentVersion,
                listOf(GitHubRelease(tagName = manifest.version, body = manifest.notesMarkdown)),
                null)
            if (release == null) {
                latestOffer = null
                return AppUpdateCheckState.UpToDate
            }
            val offer = AvailableAppUpdate(
                tag = release.tagName,
                releaseNotesMarkdown = release.body.orEmpty(),
                // spotube.apk keeps one url for every release; the query makes GitHub's CDN treat each version as a
                // new file, so a cached older copy can never fail the checksum.
                downloadUrl = "${manifest.url}?v=${manifest.version}",
                sha256 = manifest.sha256)
            latestOffer = offer
            _availableUpdate.value = offer
            return AppUpdateCheckState.Idle
        } catch (e: Exception) {
            logger.w(e) { "Failed to check for app updates" }
            return AppUpdateCheckState.Failed
        } finally {
            checkMutex.unlock()
        }
    }

    /** Downloads and installs the offered update, or opens the download page where that isn't possible. */
    fun installUpdate() {
        val update = _availableUpdate.value ?: return
        if (installer == null) {
            runCatching { openUrlInBrowser(APP_UPDATE_PAGE_URL) }
            dismissUpdate()
            return
        }
        if (_installState.value is AppUpdateInstallState.Downloading) return
        _installState.value = AppUpdateInstallState.Downloading(0)
        scope.launch {
            runCatching {
                installer.downloadAndInstall(update.downloadUrl, update.sha256) { progress ->
                    val percent = (progress * 100).toInt().coerceIn(0, 100)
                    if ((_installState.value as? AppUpdateInstallState.Downloading)?.percent != percent) {
                        _installState.value = AppUpdateInstallState.Downloading(percent)
                    }
                }
            }.onSuccess { start ->
                when (start) {
                    InstallStart.Started -> dismissUpdate()
                    InstallStart.NeedsInstallPermission ->
                        _installState.value = AppUpdateInstallState.NeedsInstallPermission
                }
            }.onFailure { e ->
                logger.e(e) { "Failed to download or install app update ${update.tag}" }
                _installState.value = AppUpdateInstallState.Failed
            }
        }
    }

    /** Closes the dialog for now; the next start or return to the app offers the update again. */
    fun dismissUpdate() {
        _availableUpdate.value = null
        _installState.value = AppUpdateInstallState.Idle
    }
}

private val RECHECK_INTERVAL = 15.seconds
