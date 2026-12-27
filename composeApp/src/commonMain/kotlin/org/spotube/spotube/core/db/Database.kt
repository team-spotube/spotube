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

package org.spotube.spotube.core.db

import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.SYSTEM
import org.spotube.spotube.core.paths.Paths

@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
class Database(
    val paths: Paths,
) {
    /**
     * True when Spotube had already written its own data before this process started. Captured
     * synchronously at construction time — the earliest point, before any eager service can
     * create a fresh store — so it reliably tells a brand-new install apart from an upgrade of
     * an existing one (used to skip the first-run onboarding on upgrades).
     */
    val isExistingInstall: Boolean =
        runCatching {
            val dataDirPath = paths.getApplicationDataDirPath()
            EXISTING_INSTALL_PROBE_FILES.any { fileName ->
                FileSystem.SYSTEM.exists("$dataDirPath/$fileName".toPath())
            }
        }.getOrDefault(false)

    val settingsDataStore: DataStore<Preferences> by lazy {
        PreferenceDataStoreFactory.createWithPath(
            produceFile = { "${paths.getApplicationDataDirPath()}/spotube.preferences_pb".toPath() },
        )
    }
    val pluginsDataStore: DataStore<Preferences> by lazy {
        PreferenceDataStoreFactory.createWithPath(
            produceFile = { "${paths.getApplicationDataDirPath()}/spotube_plugins.preferences_pb".toPath() },
        )
    }

    val matchedTracksDataStore: DataStore<Preferences> by lazy {
        PreferenceDataStoreFactory.createWithPath(
            produceFile = { "${paths.getApplicationDataDirPath()}/spotube_matched_tracks.preferences_pb".toPath() },
        )
    }

    val audioPlayerQueueDataStore: DataStore<Preferences> by lazy {
        PreferenceDataStoreFactory.createWithPath(
            produceFile = { dropIfOversized("${paths.getApplicationDataDirPath()}/spotube_audio_player_queue.preferences_pb".toPath()) },
        )
    }

    val localMediaDataStore: DataStore<Preferences> by lazy {
        PreferenceDataStoreFactory.createWithPath(
            produceFile = { dropIfOversized("${paths.getApplicationDataDirPath()}/spotube_local_media.preferences_pb".toPath()) },
        )
    }

    val blacklistDataStore: DataStore<Preferences> by lazy {
        PreferenceDataStoreFactory.createWithPath(
            produceFile = { "${paths.getApplicationDataDirPath()}/spotube_blacklist.preferences_pb".toPath() },
        )
    }

    /**
     * User-created playlists of on-device tracks. Covers are stored as small base64 JPEGs
     * (see [org.spotube.spotube.modules.library.local.LocalCovers]), but the store is still
     * rebuildable only with user input, so cap it like the other caches instead of dropping it.
     */
    val localPlaylistsDataStore: DataStore<Preferences> by lazy {
        PreferenceDataStoreFactory.createWithPath(
            produceFile = { dropIfOversized("${paths.getApplicationDataDirPath()}/spotube_local_playlists.preferences_pb".toPath()) },
        )
    }

    /**
     * Cached GitHub API answers and rate-limit state ([org.spotube.spotube.core.network.github.GitHubClient]), so
     * discovery and update checks don't spend the 60-requests-an-hour unauthenticated limit again after a restart.
     * Rebuildable, so it is capped like the other caches.
     */
    val githubCacheDataStore: DataStore<Preferences> by lazy {
        PreferenceDataStoreFactory.createWithPath(
            produceFile = { dropIfOversized("${paths.getApplicationDataDirPath()}/spotube_github_cache.preferences_pb".toPath()) },
        )
    }

    /**
     * Loudness/silence/fade analyses of played tracks (`TrackAnalysisRepository`), one entry per
     * track. Rebuildable (each is measured again on demand), so it is capped like the other caches.
     */
    val trackAnalysisDataStore: DataStore<Preferences> by lazy {
        PreferenceDataStoreFactory.createWithPath(
            produceFile = { dropIfOversized("${paths.getApplicationDataDirPath()}/spotube_track_analysis.preferences_pb".toPath()) },
        )
    }

    /**
     * What was played lately (`ListeningHistoryRepository`). Losing it only costs suggestions, so an unreadable file
     * is started over.
     */
    val listeningHistoryDataStore: DataStore<Preferences> by lazy {
        PreferenceDataStoreFactory.createWithPath(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
            produceFile = { dropIfOversized("${paths.getApplicationDataDirPath()}/spotube_listening_history.preferences_pb".toPath()) },
        )
    }

    /** Playlists and albums the user pinned ([org.spotube.spotube.core.library.PinnedCollectionsRepository]). */
    val pinnedCollectionsDataStore: DataStore<Preferences> by lazy {
        PreferenceDataStoreFactory.createWithPath(
            produceFile = { "${paths.getApplicationDataDirPath()}/spotube_pinned_collections.preferences_pb".toPath() },
        )
    }

    /** The window's size and the layout of the desktop shell (side panel, sidebar). */
    val windowStateDataStore: DataStore<Preferences> by lazy {
        PreferenceDataStoreFactory.createWithPath(
            produceFile = { "${paths.getApplicationDataDirPath()}/spotube_window.preferences_pb".toPath() },
        )
    }

    /** Which crash reports and unexpected exits the user has already dealt with (`DiagnosticsRepository`). */
    val diagnosticsDataStore: DataStore<Preferences> by lazy {
        PreferenceDataStoreFactory.createWithPath(
            produceFile = { "${paths.getApplicationDataDirPath()}/spotube_diagnostics.preferences_pb".toPath() },
        )
    }

    /**
     * DataStore reads a whole preferences file into the heap. Earlier builds stored full-size
     * embedded covers as JSON number arrays in the queue and local media stores, growing them to
     * hundreds of MB and crashing with OutOfMemoryError on load (#3193). Both are rebuildable, so
     * drop one that is far past any sane size instead of loading it.
     */
    private fun dropIfOversized(path: okio.Path): okio.Path {
        runCatching {
            val size = FileSystem.SYSTEM.metadataOrNull(path)?.size ?: return path
            if (size > MAX_CACHE_STORE_BYTES) FileSystem.SYSTEM.delete(path)
        }
        return path
    }

    private companion object {
        const val MAX_CACHE_STORE_BYTES = 8L * 1024 * 1024

        /** Preference files written by previous launches; their presence means an upgrade. */
        val EXISTING_INSTALL_PROBE_FILES =
            listOf(
                "spotube.preferences_pb",
                "spotube_plugins.preferences_pb",
                "spotube_matched_tracks.preferences_pb",
                "spotube_audio_player_queue.preferences_pb",
                "spotube_local_media.preferences_pb",
                "spotube_blacklist.preferences_pb",
                "spotube_cookies.preferences_pb",
            )
    }
}

object DatabaseKeys {
    val PLUGINS_STATE_KEY = stringPreferencesKey("plugins_state")
    val AUDIO_PLAYER_QUEUE_STATE_KEY = stringPreferencesKey("audio_player_queue_state")
    val LOCAL_MEDIA_CACHE_STATE_KEY = stringPreferencesKey("local_media_cache_state")
    val LOCAL_MEDIA_LAST_SCAN_AT_KEY = longPreferencesKey("local_media_last_scan_at")
    val LOCAL_PLAYLISTS_STATE_KEY = stringPreferencesKey("local_playlists_state")
    val LISTENING_HISTORY_KEY = stringPreferencesKey("listening_history")
    val WINDOW_STATE_KEY = stringPreferencesKey("window_state")
    val DESKTOP_SHELL_LAYOUT_KEY = stringPreferencesKey("desktop_shell_layout")
}
