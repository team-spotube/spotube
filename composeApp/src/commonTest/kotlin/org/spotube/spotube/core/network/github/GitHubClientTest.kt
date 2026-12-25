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

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.SYSTEM
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

@OptIn(ExperimentalTime::class)
class TestClock(
    var instant: Instant = Instant.fromEpochSeconds(1_800_000_000),
) : Clock {
    override fun now(): Instant = instant

    fun advance(d: Duration) {
        instant += d
    }
}

/** The app gets 60 unauthenticated GitHub requests an hour; these guard how few it spends. */
@OptIn(ExperimentalTime::class)
class GitHubClientTest {
    private val url = "https://api.github.com/repos/o/r/releases"
    private val clock = TestClock()
    private val requests = mutableListOf<HttpRequestData>()

    private fun TestScope.client(
        store: GitHubCacheStore = testGitHubCacheStore(),
        remaining: () -> Int = { 50 },
        status: () -> HttpStatusCode = { HttpStatusCode.OK },
    ) = GitHubClient(
        HttpClient(
            MockEngine { req ->
                requests += req
                respond(
                    "[]",
                    status(),
                    headersOf(
                        "X-RateLimit-Remaining" to listOf(remaining().toString()),
                        "X-RateLimit-Limit" to listOf("60"),
                        "X-RateLimit-Reset" to listOf((clock.instant.epochSeconds + 1800).toString()),
                    ),
                )
            },
        ),
        store,
        clock = clock,
    )

    @Test
    fun theCacheSurvivesARestart() =
        runTest {
            val (dataStore, file) = testGitHubDataStore()
            client(GitHubCacheStore(dataStore)).get(url, 1.hours)
            assertTrue(FileSystem.SYSTEM.exists(file))
            // A new client (as after a restart) with an empty memory: nothing is sent within the TTL.
            val restarted = client(GitHubCacheStore(dataStore))
            assertEquals("[]", restarted.get(url, 1.hours).body)
            assertEquals(1, requests.size)
            clock.advance(2.hours)
            restarted.get(url, 1.hours)
            assertEquals(2, requests.size)
            FileSystem.SYSTEM.deleteRecursively(file.parent!!)
        }

    @Test
    fun eachCallerPicksItsOwnTtlForTheSameEntry() =
        runTest {
            val c = client()
            c.get(url, GitHubTtl.RELEASES)
            clock.advance(3.hours)
            c.get(url, GitHubTtl.UPDATE_CHECK) // a day-old answer is fine for an update check
            assertEquals(1, requests.size)
            c.get(url, GitHubTtl.RELEASES) // but not for the release picker
            assertEquals(2, requests.size)
        }

    @Test
    fun forcedRefreshesAreRateLimitedToo() =
        runTest {
            val c = client()
            c.get(url, 1.hours)
            repeat(5) { c.get(url, 1.hours, force = true) }
            assertEquals(1, requests.size)
            clock.advance(GitHubTtl.MIN_FORCE_INTERVAL + 1.seconds)
            c.get(url, 1.hours, force = true)
            assertEquals(2, requests.size)
        }

    @Test
    fun concurrentRequestsForOneUrlShareOneCall() =
        runTest {
            val c = client()
            (1..5).map { async { c.get(url, 1.hours) } }.awaitAll()
            assertEquals(1, requests.size)
        }

    @Test
    fun notFoundIsCachedLikeAnyAnswer() =
        runTest {
            val c = client(status = { HttpStatusCode.NotFound })
            repeat(3) { assertEquals(404, c.get("$url/latest", 1.hours).status) }
            assertEquals(1, requests.size)
        }

    @Test
    fun backgroundChecksLeaveTheReserveToTheUser() =
        runTest {
            var left = 50
            val c = client(remaining = { left })
            left = GitHubClient.backgroundReserve("core")
            c.get(url, 10.minutes) // GitHub reports the bucket is down to the reserve (it resets in 30 min)
            // An update check for another repo is held back (nothing cached -> rate-limited)...
            assertFailsWith<GitHubRateLimitedException> { c.get("https://api.github.com/repos/o/other/releases", 1.hours, background = true) }
            // ...a stale cached answer is served instead of asking...
            clock.advance(20.minutes)
            assertTrue(c.get(url, 10.minutes, background = true).stale)
            assertEquals(1, requests.size)
            // ...while the user's own request still goes out.
            c.get("https://api.github.com/repos/o/other/releases", 1.hours)
            assertEquals(2, requests.size)
        }

    @Test
    fun searchAndCoreAreSeparateBuckets() =
        runTest {
            val c = client(remaining = { 0 })
            c.get(url, 1.hours)
            clock.advance(1.minutes)
            assertFailsWith<GitHubRateLimitedException> { c.get("https://api.github.com/repos/o/x/releases", 1.hours) }
            // `search` has its own budget; the core bucket being empty doesn't stop it.
            c.get("https://api.github.com/search/repositories", 1.hours, params = listOf("q" to "topic:spotube"))
            assertEquals(2, requests.size)
        }

    @Test
    fun theBridgeAndTheRepositoriesShareCacheKeys() {
        assertEquals(
            "https://api.github.com/repos/o/r/releases?per_page=30",
            GitHubClient.cacheKey("https://api.github.com/repos/o/r/releases", listOf("per_page" to "30")),
        )
        assertTrue(GitHubClient.isApiUrl("https://api.github.com/repos/o/r"))
        assertTrue(!GitHubClient.isApiUrl("http://api.github.com/repos/o/r"))
        assertTrue(!GitHubClient.isApiUrl("https://api.github.com.evil.example/repos"))
    }

    @Test
    fun extractSocialPreviewAcceptsOnlyCustomRepositoryImages() {
        val custom = "https://repository-images.githubusercontent.com/1035804560/f2c5fd58-eccd-4231-ab28-6a5bc14c994f"
        assertEquals(
            custom,
            extractGitHubSocialPreviewUrl("""<head><meta property="og:image" content="$custom" /></head>"""),
        )
        assertEquals(
            custom,
            extractGitHubSocialPreviewUrl("""<meta content='$custom' property='og:image'>"""),
        )
        // Default generated GitHub card is ignored so callers fall back to the owner avatar.
        assertNull(
            extractGitHubSocialPreviewUrl(
                """<meta property="og:image" content="https://opengraph.githubassets.com/abc123/owner/repo" />""",
            ),
        )
        // og:image:alt must not match og:image.
        assertNull(
            extractGitHubSocialPreviewUrl("""<meta property="og:image:alt" content="$custom" />"""),
        )
    }

    @Test
    fun repoSocialPreviewUrlIsCachedAndValidatesSegments() =
        runTest {
            val custom = "https://repository-images.githubusercontent.com/12345/abcd-efgh"
            val htmlByPath =
                mapOf(
                    "/team-spotube/plugin-a" to """<html><head><meta property="og:image" content="$custom" /></head></html>""",
                    "/team-spotube/plugin-b" to """<html><head><meta property="og:image" content="https://opengraph.githubassets.com/hash/team-spotube/plugin-b" /></head></html>""",
                )
            val c =
                GitHubClient(
                    HttpClient(
                        MockEngine { req ->
                            requests += req
                            val body = htmlByPath[req.url.encodedPath] ?: ""
                            respond(body, if (body.isNotEmpty()) HttpStatusCode.OK else HttpStatusCode.NotFound)
                        },
                    ),
                    testGitHubCacheStore(),
                    clock = clock,
                )

            assertEquals(custom, c.repoSocialPreviewUrl("team-spotube", "plugin-a"))
            assertEquals(custom, c.repoSocialPreviewUrl("team-spotube", "plugin-a"))
            assertEquals(1, requests.size)

            // Repos without a custom social preview are negatively cached too.
            assertNull(c.repoSocialPreviewUrl("team-spotube", "plugin-b"))
            assertNull(c.repoSocialPreviewUrl("team-spotube", "plugin-b"))
            assertEquals(2, requests.size)

            // Unsafe segments never trigger network calls.
            assertNull(c.repoSocialPreviewUrl("../evil", "repo"))
            assertNull(c.repoSocialPreviewUrl("owner", "a/b"))
            assertEquals(2, requests.size)
        }

    @Test
    fun latestReleaseWebResolvesTagAndAssetsWithoutApi() =
        runTest {
            val clock = TestClock()
            val c =
                GitHubClient(
                    HttpClient(
                        MockEngine { req ->
                            when (req.url.encodedPath) {
                                "/team-spotube/plugin-a/releases/latest" -> {
                                    respond(
                                        "",
                                        HttpStatusCode.Found,
                                        headersOf(HttpHeaders.Location, "https://github.com/team-spotube/plugin-a/releases/tag/v1.2.3"),
                                    )
                                }

                                "/team-spotube/plugin-a/releases/expanded_assets/v1.2.3" -> {
                                    respond(
                                        """
                                        <ul>
                                          <li><a href="/team-spotube/plugin-a/releases/download/v1.2.3/plugin.smplug">plugin.smplug</a></li>
                                          <li><a href="/team-spotube/plugin-a/releases/download/v1.2.3/plugin.smplug">dup</a></li>
                                          <li><a href="/team-spotube/plugin-a/releases/download/v1.0.0/old.smplug">old</a></li>
                                        </ul>
                                        """.trimIndent(),
                                        HttpStatusCode.OK,
                                    )
                                }

                                "/team-spotube/no-releases/releases/latest" -> {
                                    respond(
                                        "",
                                        HttpStatusCode.Found,
                                        headersOf(HttpHeaders.Location, "https://github.com/team-spotube/no-releases/releases"),
                                    )
                                }

                                else -> {
                                    respond("", HttpStatusCode.NotFound)
                                }
                            }
                        },
                    ),
                    testGitHubCacheStore(),
                    clock = clock,
                )

            val release = c.latestReleaseWeb("team-spotube", "plugin-a")
            assertEquals("v1.2.3", release?.tagName)
            assertEquals("https://github.com/team-spotube/plugin-a/releases/tag/v1.2.3", release?.htmlUrl)
            assertEquals(
                listOf(
                    GitHubWebAsset(
                        name = "plugin.smplug",
                        downloadUrl = "https://github.com/team-spotube/plugin-a/releases/download/v1.2.3/plugin.smplug",
                    ),
                ),
                release?.assets,
            )

            assertNull(c.latestReleaseWeb("team-spotube", "no-releases"))
            assertNull(c.latestReleaseWeb("../evil", "plugin-a"))
        }
}
