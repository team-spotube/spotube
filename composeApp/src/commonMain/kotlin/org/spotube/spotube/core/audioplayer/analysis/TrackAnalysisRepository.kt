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

package org.spotube.spotube.core.audioplayer.analysis

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlin.concurrent.Volatile
import kotlin.time.Clock

/**
 * Stored track analyses (`Database.trackAnalysisDataStore`), one preference per analysis key.
 * Read once into memory; each new result is written through. Results from another
 * [TRACK_ANALYSIS_VERSION] count as missing.
 */
class TrackAnalysisRepository(private val store: DataStore<Preferences>) {
    private val mutex = Mutex()
    private var loaded: MutableMap<String, AnalysisRecord>? = null

    /** Lock-free snapshot of loaded analyses for synchronous lookup on audio/event threads. */
    @Volatile
    private var cachedAnalyses: Map<String, AudioAnalysis> = emptyMap()

    private val json = Json { ignoreUnknownKeys = true }

    /** Loads stored analyses into memory so [getIfLoaded] is ready before the first track starts. */
    suspend fun preload() {
        mutex.withLock { records() }
    }

    /** Non-blocking lookup of a previously loaded analysis, for the player's synchronous gain callback. */
    fun getIfLoaded(key: String): AudioAnalysis? = cachedAnalyses[key]

    /** The analysis stored for [key], if it was made from a file of [sizeBytes] (null: any size). */
    suspend fun get(key: String, sizeBytes: Long? = null): AudioAnalysis? = mutex.withLock {
        val record = records()[key] ?: return null
        if (sizeBytes != null && record.sizeBytes != sizeBytes) return null
        record.analysis
    }

    suspend fun put(key: String, sizeBytes: Long, analysis: AudioAnalysis) = mutex.withLock {
        val records = records()
        val record = AnalysisRecord(TRACK_ANALYSIS_VERSION, sizeBytes, analysis, Clock.System.now().toEpochMilliseconds())
        records[key] = record
        val evicted = if (records.size > MAX_RECORDS) {
            records.entries.sortedBy { it.value.analysedAtMs }.take(records.size - MAX_RECORDS + EVICT_SLACK).map { it.key }
        } else {
            emptyList()
        }
        evicted.forEach(records::remove)
        cachedAnalyses = records.mapValues { it.value.analysis }
        runCatching {
            store.edit { prefs ->
                prefs[stringPreferencesKey(key)] = json.encodeToString(record)
                evicted.forEach { prefs.remove(stringPreferencesKey(it)) }
            }
        }
        Unit
    }

    /** Loudness of the most recent analyses, for the gain of tracks not measured yet. */
    suspend fun recentLoudness(limit: Int = 50): List<Double> = mutex.withLock {
        records().values.sortedByDescending { it.analysedAtMs }.mapNotNull { it.analysis.integratedLufs }.take(limit)
    }

    private suspend fun records(): MutableMap<String, AnalysisRecord> {
        loaded?.let { return it }
        val prefs = runCatching { store.data.first() }.getOrNull()
        val records = mutableMapOf<String, AnalysisRecord>()
        prefs?.asMap()?.forEach { (key, value) ->
            val record = (value as? String)?.let { runCatching { json.decodeFromString<AnalysisRecord>(it) }.getOrNull() }
            if (record != null && record.version == TRACK_ANALYSIS_VERSION) records[key.name] = record
        }
        loaded = records
        cachedAnalyses = records.mapValues { it.value.analysis }
        return records
    }

    private companion object {
        /** About 250 bytes each: ~1.25 MB at most. */
        const val MAX_RECORDS = 5_000
        const val EVICT_SLACK = 250
    }
}
