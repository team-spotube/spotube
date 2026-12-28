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

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import org.spotube.spotube.core.extras.kebabToTitleCase
import org.spotube.spotube.core.network.github.GitHubClient
import org.spotube.spotube.core.network.github.GitHubRateLimitedException
import org.spotube.spotube.core.network.github.GitHubTtl

@Serializable
data class GitHubRepoSearchResponse(
    @SerialName("total_count") val totalCount: Int,
    @SerialName("incomplete_results") val incompleteResults: Boolean,
    val items: List<GitHubRepo>,
)

@Serializable
data class GitHubRepo(
    val id: Long,
    @SerialName("full_name") val fullName: String,
    val description: String? = null,
    @SerialName("stargazers_count") val stargazersCount: Int = 0,
    @SerialName("html_url") val htmlUrl: String,
    val owner: GitHubOwner,
    @Transient val socialPreviewUrl: String? = null,
)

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
    @SerialName("avatar_url") val avatarUrl: String,
)

@Serializable
data class GitHubRelease(
    @SerialName("tag_name") val tagName: String,
    val name: String? = null,
    val body: String? = null,
    val assets: List<GitHubAsset>,
    @SerialName("html_url") val htmlUrl: String,
    val prerelease: Boolean = false,
    val draft: Boolean = false,
)

@Serializable
data class GitHubAsset(
    val name: String,
    @SerialName("browser_download_url") val browserDownloadUrl: String,
)

/** Plugin discovery and release lists, through the app-wide [GitHubClient] (cached, rate-limit aware). */
class GitHubPluginRepository(
    private val github: GitHubClient,
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun searchSpotubePlugins(
        page: Int = 1,
        perPage: Int = 30,
        force: Boolean = false,
    ): GitHubRepoSearchResponse =
        json.decodeFromString(
            github
                .get(
                    "https://api.github.com/search/repositories",
                    GitHubTtl.SEARCH,
                    force,
                    params =
                        listOf(
                            "q" to "topic:spotube-zipline-plugin",
                            "sort" to "stars",
                            "order" to "desc",
                            "page" to page.toString(),
                            "per_page" to perPage.toString(),
                        ),
                ).successBody(),
        )

    suspend fun getReleases(
        owner: String,
        repo: String,
        perPage: Int = 30,
        force: Boolean = false,
    ): List<GitHubRelease> =
        try {
            json.decodeFromString(
                github
                    .get(
                        "https://api.github.com/repos/$owner/$repo/releases",
                        GitHubTtl.RELEASES,
                        force,
                        params = listOf("per_page" to perPage.toString()),
                    ).successBody(),
            )
        } catch (e: GitHubRateLimitedException) {
            github.latestReleaseWeb(owner, repo)?.let { latest ->
                listOf(
                    GitHubRelease(
                        tagName = latest.tagName,
                        name = latest.tagName,
                        assets = latest.assets.map { GitHubAsset(it.name, it.downloadUrl) },
                        htmlUrl = latest.htmlUrl,
                    ),
                )
            } ?: throw e
        }

    suspend fun getSocialPreviewUrl(
        fullName: String,
        force: Boolean = false,
    ): String? {
        val parts = fullName.split("/")
        if (parts.size != 2) return null
        return github.repoSocialPreviewUrl(parts[0], parts[1], force = force)
    }
}
