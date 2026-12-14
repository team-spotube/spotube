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

package org.spotube.spotube.modules.library.local_tracks.media

import org.spotube.spotube.core.di.injectLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock
import org.koin.core.component.KoinComponent

class LocalMediaLibraryCoordinator(
    private val discoveryService: LocalMediaDiscoveryService,
    private val cacheRepository: LocalMediaCacheRepository,
    private val foldersConfig: LocalMediaFoldersConfig) : KoinComponent {
    private val logger by injectLogger<LocalMediaLibraryCoordinator>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _cacheState = MutableStateFlow(LocalMediaCache())
    val cacheState: StateFlow<LocalMediaCache> = _cacheState.asStateFlow()

    private var observation: LocalMediaObservation? = null
    private var periodicJob: Job? = null
    private var debouncedRefreshJob: Job? = null
    private var configuredRoots: List<String> = emptyList()
    private val refreshMutex = Mutex()

    init {
        scope.launch {
            refreshMutex.withLock {
                // A refresh may have already populated the cache before this coroutine ran.
                if (_cacheState.value.indexedAtEpochMs == 0L) {
                    _cacheState.value = cacheRepository.cacheFlow.first()
                }
            }
        }

        scope.launch {
            discoveryService.ensureInitialized()
            foldersConfig.configuredRootsFlow.collect { roots ->
                configuredRoots = roots
                observation?.stop()
                observation = discoveryService.observeChanges(roots) {
                    scheduleRefresh(reason = "filesystem_change")
                }
                scheduleRefresh(reason = "roots_changed")
            }
        }

        periodicJob = scope.launch {
            while (true) {
                delay(PERIODIC_REFRESH_MS)
                refreshIfStale()
            }
        }
    }

    fun scheduleRefresh(reason: String) {
        if (reason == "filesystem_change") {
            // MediaStore ContentObserver fires once per added/modified file; debounce bursts
            // so importing a folder of N songs triggers one rescan instead of N queued rescans.
            debouncedRefreshJob?.cancel()
            debouncedRefreshJob = scope.launch {
                delay(FILESYSTEM_CHANGE_DEBOUNCE_MS)
                runCatching { refreshNow(reason) }
                    .onFailure { throwable ->
                        if (throwable is CancellationException) throw throwable
                        logger.w(throwable) { "Local media refresh failed. reason=$reason" }
                    }
            }
            return
        }
        scope.launch {
            try {
                refreshNow(reason)
            } catch (e: CancellationException) {
                // A cancelled scope must stay cancelled: swallowing it would keep this coroutine
                // (and its file scan) running after the owner is gone.
                throw e
            } catch (e: Exception) {
                logger.w(e) { "Local media refresh failed. reason=$reason" }
            }
        }
    }

    suspend fun refreshIfStale() {
        val lastIndexedAt = _cacheState.value.indexedAtEpochMs
        val now = Clock.System.now().toEpochMilliseconds()
        if (now - lastIndexedAt >= STALE_AFTER_MS) {
            refreshNow("stale")
        }
    }

    suspend fun refreshNow(reason: String) {
        refreshMutex.withLock {
            logger.i { "Refreshing local media cache. reason=$reason" }
            runCatching {
                val documentRoots = withContext(Dispatchers.IO) { foldersConfig.documentRoots() }
                val documentIds = documentRoots.mapTo(hashSetOf()) { it.first.trim() }
                // Document trees are scanned here with their booked access; scanning them again
                // through a plain path would index every track twice.
                val discovered = discoveryService.discoverFolders(configuredRoots.filterNot { it in documentIds })
                val documents = withContext(Dispatchers.IO) {
                    documentRoots.flatMap { (id, root) ->
                        try {
                            scanMusicTree(root, id)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            logger.w(e) { "Could not index a selected music folder" }
                            emptyList()
                        }
                    }
                }
                // Prefer document-scanned folders: they carry the trail the browser needs when a
                // provider folder is also reachable through the app-data/home scan.
                (documents + discovered).distinctBy { it.path }
            }.onSuccess { folders ->
                val cache = LocalMediaCache(
                    folders = folders,
                    indexedAtEpochMs = Clock.System.now().toEpochMilliseconds())
                _cacheState.value = cacheRepository.save(cache)
            }.onFailure { throwable ->
                logger.w(throwable) { "Failed to discover local media. reason=$reason" }
            }
        }
    }

    companion object {
        private const val FILESYSTEM_CHANGE_DEBOUNCE_MS = 750L
        private const val PERIODIC_REFRESH_MS = 15 * 60 * 1000L
        private const val STALE_AFTER_MS = 30 * 60 * 1000L
    }
}
