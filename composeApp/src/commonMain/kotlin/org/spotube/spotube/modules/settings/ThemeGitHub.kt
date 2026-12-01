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

import kotlinx.serialization.json.Json
import net.swiftzer.semver.SemVer
import org.spotube.spotube.core.network.github.GitHubClient
import org.spotube.spotube.core.network.github.GitHubTtl
import org.spotube.spotube.core.network.github.isGitHubAssetUrl
import org.spotube.spotube.core.ui.theming.engine.ThemeLimits
import org.spotube.spotube.core.ui.theming.engine.ThemeUpdateSource
import org.spotube.spotube.modules.plugin.GitHubRelease
import org.spotube.spotube.modules.plugin.GitHubRepoSearchResponse

/** The GitHub topics theme authors tag their repositories with so people can find them. */
const val THEME_DISCOVERY_TOPIC = "spotube-theme"
const val THEME_DISCOVERY_QUERY = "topic:spotube topic:$THEME_DISCOVERY_TOPIC fork:false"

/**
 * Theme discovery, release lists and downloads. Caching, persistence and rate limiting are [GitHubClient]'s job (the
 * app-wide GitHub client), so this only picks endpoints and TTLs.
 */
class ThemeGitHubRepository(private val github: GitHubClient) {
    private val json = Json { ignoreUnknownKeys = true }

    /** Non-fork repositories tagged `spotube` and `spotube-theme`, most starred first. [force] revalidates a cached page. */
    suspend fun searchThemes(page: Int = 1, perPage: Int = 30, force: Boolean = false): GitHubRepoSearchResponse =
        json.decodeFromString(
            github.get(
                "https://api.github.com/search/repositories", GitHubTtl.SEARCH, force,
                params = listOf("q" to THEME_DISCOVERY_QUERY, "sort" to "stars", "order" to "desc", "page" to page.toString(), "per_page" to perPage.toString()),
            ).successBody(),
        )

    /**
     * Releases of [owner]/[repo]. [background] marks an automatic update check: it reuses answers up to a day old and
     * leaves the rate-limit reserve to the user.
     */
    suspend fun releases(owner: String, repo: String, perPage: Int = 30, force: Boolean = false, background: Boolean = false): List<GitHubRelease> =
        json.decodeFromString(
            github.get(
                "https://api.github.com/repos/$owner/$repo/releases",
                ttl = if (background) GitHubTtl.UPDATE_CHECK else GitHubTtl.RELEASES,
                force = force,
                background = background,
                params = listOf("per_page" to perPage.toString()),
            ).successBody(),
        )

    /** Downloads a release asset, refusing anything that is not a GitHub URL or is larger than a theme package may be. */
    suspend fun download(url: String): ByteArray = github.download(url, ThemeLimits.MAX_ARCHIVE_BYTES.toLong())
}

/** `v1.2.3` and `1.2.3` are both versions; anything else is not. */
internal fun parseReleaseVersion(tag: String): SemVer? = try {
    SemVer.parse(tag.trim().removePrefix("v").removePrefix("V"))
} catch (_: Exception) {
    null
}

/** A newer release of an installed theme that carries the declared archive. */
data class ThemeUpdate(val version: String, val tag: String, val assetUrl: String, val notes: String = "")

/**
 * The newest release that is a published (not draft, not pre-release) semantic version with the [source]'s archive,
 * if it is newer than [installedVersion]. Releases whose tag isn't semver, or without the archive, are ignored.
 */
fun latestThemeUpdate(installedVersion: String?, releases: List<GitHubRelease>, source: ThemeUpdateSource): ThemeUpdate? {
    val installed = installedVersion?.let(::parseReleaseVersion)
    val best = releases.asSequence()
        .filter { !it.draft && !it.prerelease }
        .mapNotNull { release ->
            val version = parseReleaseVersion(release.tagName) ?: return@mapNotNull null
            val asset = release.assets.firstOrNull { it.name == source.asset && isGitHubAssetUrl(it.browserDownloadUrl) }
                ?: return@mapNotNull null
            Triple(version, release, asset)
        }
        .maxByOrNull { it.first } ?: return null
    if (installed != null && best.first <= installed) return null
    return ThemeUpdate(best.first.toString(), best.second.tagName, best.third.browserDownloadUrl, best.second.body.orEmpty())
}
