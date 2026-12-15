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

package org.spotube.spotube.core.network.github

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One cached GitHub API answer. [fetchedAt] is epoch milliseconds (wall clock, so it survives restarts). */
@Serializable
data class GitHubCacheEntry(
    val url: String,
    val status: Int,
    val body: String,
    val etag: String? = null,
    val fetchedAt: Long,
)

@Serializable
private data class PersistedRateLimit(val limit: Int? = null, val remaining: Int? = null, val resetAt: Long? = null, val blockedUntil: Long? = null)

/**
 * Keeps answers and rate-limit state in [Database.githubCacheDataStore][org.spotube.spotube.core.db.Database.githubCacheDataStore]:
 * one JSON string per URL plus one for the rate limits. Bounded: answers larger than [MAX_ENTRY_CHARS] stay in memory
 * only, and past [MAX_ENTRIES] the least recently fetched are dropped. Unreadable values are treated as missing.
 */
class GitHubCacheStore(private val dataStore: DataStore<Preferences>) {
    private val json = Json { ignoreUnknownKeys = true }

    private fun keyFor(url: String) = stringPreferencesKey("$ENTRY_PREFIX$url")

    suspend fun read(key: String): GitHubCacheEntry? {
        val text = dataStore.data.first()[keyFor(key)] ?: return null
        return runCatching { json.decodeFromString<GitHubCacheEntry>(text) }.getOrNull()
    }

    suspend fun write(key: String, entry: GitHubCacheEntry) {
        val text = json.encodeToString(GitHubCacheEntry.serializer(), entry)
        if (text.length > MAX_ENTRY_CHARS) return
        dataStore.edit { prefs ->
            prefs[keyFor(key)] = text
            val entries = prefs.asMap().keys.filter { it.name.startsWith(ENTRY_PREFIX) }
            if (entries.size > MAX_ENTRIES) {
                entries
                    .sortedBy { k -> (prefs[k] as? String)?.let { runCatching { json.decodeFromString<GitHubCacheEntry>(it).fetchedAt }.getOrNull() } ?: 0L }
                    .take(entries.size - MAX_ENTRIES)
                    .forEach { prefs.remove(it) }
            }
        }
    }

    suspend fun readRateLimits(): Map<String, GitHubRateLimit> {
        val text = dataStore.data.first()[RATE_LIMITS_KEY] ?: return emptyMap()
        return runCatching {
            json.decodeFromString<Map<String, PersistedRateLimit>>(text)
                .mapValues { (_, v) -> GitHubRateLimit(v.limit, v.remaining, v.resetAt, v.blockedUntil) }
        }.getOrDefault(emptyMap())
    }

    suspend fun writeRateLimits(limits: Map<String, GitHubRateLimit>) {
        val persisted = limits.mapValues { (_, v) -> PersistedRateLimit(v.limit, v.remaining, v.resetAt, v.blockedUntil) }
        dataStore.edit { it[RATE_LIMITS_KEY] = json.encodeToString(persisted) }
    }

    private companion object {
        const val ENTRY_PREFIX = "entry:"
        val RATE_LIMITS_KEY = stringPreferencesKey("rate_limits")
        const val MAX_ENTRIES = 150
        const val MAX_ENTRY_CHARS = 512 * 1024
    }
}
