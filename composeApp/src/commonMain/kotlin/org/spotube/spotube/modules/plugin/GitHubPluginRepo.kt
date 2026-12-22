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

package org.spotube.spotube.modules.plugin

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import org.spotube.spotube.core.extras.kebabToTitleCase
import org.spotube.spotube.core.network.github.GitHubClient
import org.spotube.spotube.core.network.github.GitHubTtl

@Serializable
data class GitHubRepoSearchResponse(
    @SerialName("total_count") val totalCount: Int,
    @SerialName("incomplete_results") val incompleteResults: Boolean,
    val items: List<GitHubRepo>)

@Serializable
data class GitHubRepo(
    val id: Long,
    @SerialName("full_name") val fullName: String,
    val description: String? = null,
    @SerialName("stargazers_count") val stargazersCount: Int = 0,
    @SerialName("html_url") val htmlUrl: String,
    val owner: GitHubOwner,
    @Transient val socialPreviewUrl: String? = null)

private val OFFICIAL_PLUGIN_OWNERS = setOf("KRTirtho", "team-spotube")
private val VERIFIED_PLUGIN_OWNERS = setOf<String>()

/** Human name for a plugin repo: `spotube-plugin-last-fm` → `Last Fm`. */
val GitHubRepo.pluginDisplayName: String
    get() = fullName.substringAfterLast('/').removePrefix("spotube-plugin-").kebabToTitleCase()

/** Plugin logo URL: the repository's custom social preview image when set, otherwise the owner's avatar. */
val GitHubRepo.logoUrl: String
    get() = socialPreviewUrl ?: owner.avatarUrl

val GitHubRepo.isOfficialPlugin: Boolean get() = owner.login in OFFICIAL_PLUGIN_OWNERS

val GitHubRepo.isVerifiedPlugin: Boolean get() = !isOfficialPlugin && owner.login in VERIFIED_PLUGIN_OWNERS

@Serializable
data class GitHubOwner(
    val login: String,
    @SerialName("avatar_url") val avatarUrl: String)

@Serializable
data class GitHubRelease(
    @SerialName("tag_name") val tagName: String,
    val name: String? = null,
    val body: String? = null,
    val assets: List<GitHubAsset>,
    @SerialName("html_url") val htmlUrl: String,
    val prerelease: Boolean = false,
    val draft: Boolean = false)

@Serializable
data class GitHubAsset(
    val name: String,
    @SerialName("browser_download_url") val browserDownloadUrl: String)

/** Plugin discovery and release lists, through the app-wide [GitHubClient] (cached, rate-limit aware). */
class GitHubPluginRepository(private val github: GitHubClient) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun searchSpotubePlugins(page: Int = 1, perPage: Int = 30, force: Boolean = false): GitHubRepoSearchResponse =
        json.decodeFromString(
            github.get(
                "https://api.github.com/search/repositories", GitHubTtl.SEARCH, force,
                params = listOf(
                    "q" to "topic:spotube-zipline-plugin", "sort" to "stars", "order" to "desc",
                    "page" to page.toString(), "per_page" to perPage.toString()),
            ).successBody(),
        )

    suspend fun getReleases(owner: String, repo: String, perPage: Int = 30, force: Boolean = false): List<GitHubRelease> {
        var apiError: Throwable? = null
        val apiReleases = try {
            json.decodeFromString<List<GitHubRelease>>(
                github.get(
                    "https://api.github.com/repos/$owner/$repo/releases", GitHubTtl.RELEASES, force,
                    params = listOf("per_page" to perPage.toString()),
                ).successBody(),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            apiError = e
            null
        }
        if (!apiReleases.isNullOrEmpty()) return apiReleases

        // Fallback to github.com Atom feed + expanded_assets (does not consume the 60/hr API limit).
        val fallback = try {
            fetchReleasesFromWebFeed(owner, repo, limit = minOf(perPage, MAX_WEB_FALLBACK_RELEASES))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (apiError != null) throw apiError
            throw e
        }
        if (fallback.isNotEmpty()) return fallback
        if (apiError != null) throw apiError
        return emptyList()
    }

    private suspend fun fetchReleasesFromWebFeed(owner: String, repo: String, limit: Int): List<GitHubRelease> {
        val atomXml = github.fetchGitHubWebText("https://github.com/$owner/$repo/releases.atom")
        val entries = parseReleasesAtomEntries(atomXml).take(limit)
        if (entries.isEmpty()) return emptyList()
        val semaphore = Semaphore(4)
        return coroutineScope {
            entries.map { entry ->
                async {
                    semaphore.withPermit {
                        val assetsHtml = runCatching {
                            github.fetchGitHubWebText(
                                "https://github.com/$owner/$repo/releases/expanded_assets/${entry.tagName}"
                            )
                        }.getOrDefault("")
                        val assets = parseExpandedAssetsSmplug(assetsHtml)
                        GitHubRelease(
                            tagName = entry.tagName,
                            name = entry.title,
                            body = null,
                            assets = assets,
                            htmlUrl = "https://github.com/$owner/$repo/releases/tag/${entry.tagName}",
                            prerelease = false,
                            draft = false,
                        )
                    }
                }
            }.awaitAll()
        }
    }

    suspend fun getSocialPreviewUrl(fullName: String, force: Boolean = false): String? {
        val parts = fullName.split("/")
        if (parts.size != 2) return null
        return github.repoSocialPreviewUrl(parts[0], parts[1], force = force)
    }

    companion object {
        private const val MAX_WEB_FALLBACK_RELEASES = 10
        private val ATOM_ENTRY_REGEX = Regex("""<entry>([\s\S]*?)</entry>""", RegexOption.IGNORE_CASE)
        private val ATOM_ID_REGEX = Regex("""<id>([^<]+)</id>""", RegexOption.IGNORE_CASE)
        private val ATOM_TITLE_REGEX = Regex("""<title>([^<]*)</title>""", RegexOption.IGNORE_CASE)
        private val SMPLUG_HREF_REGEX = Regex("""href="(/[^"]+/releases/download/[^"]+\.smplug)"""", RegexOption.IGNORE_CASE)

        internal data class AtomReleaseEntry(val tagName: String, val title: String?)

        internal fun parseReleasesAtomEntries(atomXml: String): List<AtomReleaseEntry> {
            return ATOM_ENTRY_REGEX.findAll(atomXml).mapNotNull { match ->
                val block = match.groupValues[1]
                val id = ATOM_ID_REGEX.find(block)?.groupValues?.get(1)?.trim() ?: return@mapNotNull null
                val tag = id.substringAfterLast('/').trim()
                if (tag.isEmpty()) return@mapNotNull null
                val title = ATOM_TITLE_REGEX.find(block)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
                AtomReleaseEntry(tagName = tag, title = title)
            }.toList()
        }

        internal fun parseExpandedAssetsSmplug(html: String): List<GitHubAsset> {
            return SMPLUG_HREF_REGEX.findAll(html).map { match ->
                val path = match.groupValues[1]
                val name = path.substringAfterLast('/').substringBefore('?')
                GitHubAsset(name = name, browserDownloadUrl = "https://github.com$path")
            }.distinctBy { it.browserDownloadUrl }.toList()
        }
    }
}
