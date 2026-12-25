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
package org.spotube.spotube.modules.diagnostics.report

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.spotube.spotube.core.network.github.GitHubClient
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

data class ExistingIssue(val number: Int, val title: String, val isOpen: Boolean) {
    /** Built here instead of taken from the answer, so it can only lead to the project's issues. */
    val url: String get() = "https://github.com/team-spotube/spotube/issues/$number"
}

/**
 * Looks for an issue about the same crash. This asks GitHub, so only call it once the user has chosen to report.
 * Only the crash signature is sent.
 */
class ExistingIssueFinder(private val github: GitHubClient, private val timeout: Duration = 5.seconds) {
    private val json = Json { ignoreUnknownKeys = true }

    /** Null when there is none, or when GitHub can't tell in time: reporting must work without this. */
    suspend fun find(signature: String): ExistingIssue? {
        if (!SIGNATURE.matches(signature)) return null
        return try {
            withTimeoutOrNull(timeout) {
                val body = github.get(
                    url = "https://api.github.com/search/issues",
                    ttl = CACHE_TIME,
                    params = listOf("q" to "repo:team-spotube/spotube is:issue in:body \"$signature\"", "per_page" to "10")
                ).successBody()
                json.decodeFromString<SearchAnswer>(body).items
                    // The search is fuzzy, and an open issue is more useful than a closed one
                    .filter { signature in it.body.orEmpty() }
                    .map { ExistingIssue(it.number, it.title, it.state == "open") }
                    .maxWithOrNull(compareBy({ it.isOpen }, { it.number }))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    @Serializable
    private data class SearchAnswer(val items: List<Item> = emptyList())

    @Serializable
    private data class Item(
        val number: Int,
        val title: String = "",
        val state: String = "",
        val body: String? = null,
    )

    private companion object {
        val SIGNATURE = Regex("[0-9a-f]{8}")
        val CACHE_TIME = 10.minutes
    }
}
