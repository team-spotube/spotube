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

import co.touchlab.kermit.Logger
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.head
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.request
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.contentLength
import io.ktor.http.decodeURLPart
import io.ktor.http.isSuccess
import io.ktor.utils.io.readBuffer
import io.ktor.utils.io.readRemaining
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.io.readByteArray
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.ExperimentalTime

/** How long callers may reuse a cached GitHub answer before asking again. Persisted, so these hold across restarts. */
object GitHubTtl {
    /** Repository searches (plugin and theme discovery). */
    val SEARCH = 6.hours

    /** Release lists the user is looking at (install pickers, manual "check for updates"). */
    val RELEASES = 1.hours

    /** Automatic update checks (app, selected theme, plugins through the host HTTP bridge). */
    val UPDATE_CHECK = 24.hours

    /** Other API reads plugins make through the host HTTP bridge. */
    val PLUGIN_OTHER = 1.hours

    /** Repository social preview image URLs (from github.com/<owner>/<repo>, not API-billed). */
    val SOCIAL_PREVIEW = 24.hours

    /** A forced refresh closer than this to the last answer is served from the cache (refresh-button spam). */
    val MIN_FORCE_INTERVAL = 2.minutes
}

/** GitHub refused, or would refuse, the request because the rate limit is spent; nothing usable was cached. */
class GitHubRateLimitedException(
    val retryAfterSeconds: Long,
) : Exception("GitHub rate limit, retry in ${retryAfterSeconds}s")

/** GitHub answered with a non-success status (and nothing usable was cached). */
class GitHubHttpException(
    val status: Int,
) : Exception("GitHub answered $status")

/** One rate-limit bucket (`core` or `search`) as GitHub last reported it. Times are epoch seconds. */
data class GitHubRateLimit(
    val limit: Int? = null,
    val remaining: Int? = null,
    val resetAt: Long? = null,
    /** Set after a refusal: no request goes out for this bucket before then. */
    val blockedUntil: Long? = null,
)

/** A cached or fresh answer. [stale] is true when it is an expired copy served because GitHub could not be asked. */
data class GitHubResponse(
    val status: Int,
    val body: String,
    val etag: String?,
    val stale: Boolean = false,
) {
    val isSuccess: Boolean get() = status in 200..299

    /** The body of a successful answer; throws [GitHubHttpException] for any other status. */
    fun successBody(): String = if (isSuccess) body else throw GitHubHttpException(status)
}

/**
 * The single client for GitHub's REST API (`api.github.com`). Every API read in the app (plugin and theme discovery,
 * release lists, app/theme update checks, and the GETs plugins make through the host HTTP bridge) goes through one
 * instance (Koin single), so they share one connection, one cache and one view of the rate limit. Unauthenticated
 * clients get only 60 core requests and 10 searches per hour per IP, so:
 *
 * - **Persistent cache.** Answers (including 404s) are kept on disk by URL with the time they were fetched; a caller
 *   passes the TTL it can live with ([GitHubTtl]). Within it, nothing is sent, even after a restart.
 * - **Revalidation.** Expired entries are re-requested with `If-None-Match`; a `304` just refreshes the timestamp.
 * - **Single flight.** Concurrent requests for the same URL wait for one network call.
 * - **Rate-limit tracking.** `X-RateLimit-*` headers are recorded per bucket ([rateLimits], persisted). After a
 *   403/429 refusal nothing goes out for that bucket until it resets. [background] requests (automatic update checks)
 *   also stop while the bucket is down to its reserve, so the user's own browsing still has requests left.
 * - **Stale on failure.** Whenever a request is refused, held back or fails, an expired copy is served if there is one;
 *   otherwise [GitHubRateLimitedException] / the network error is thrown.
 *
 * [httpClient] is a plain client (no JSON plugin, `expectSuccess = false`); callers decode the body text themselves.
 */
@OptIn(ExperimentalTime::class)
class GitHubClient(
    private val httpClient: HttpClient,
    private val store: GitHubCacheStore,
    private val userAgent: String = "Spotube",
    private val clock: Clock = Clock.System,
) {
    private val logger = Logger.withTag("GitHubClient")

    private val memory = HashMap<String, GitHubCacheEntry>()
    private val memoryLock = Mutex()
    private val keyLocks = HashMap<String, Mutex>()

    private val _rateLimits = MutableStateFlow<Map<String, GitHubRateLimit>>(emptyMap())

    /** Last known state of each rate-limit bucket (`core`, `search`). */
    val rateLimits: StateFlow<Map<String, GitHubRateLimit>> = _rateLimits.asStateFlow()
    private var rateLimitsLoaded = false
    private val rateLimitLock = Mutex()

    /**
     * GETs [url] (an `https://api.github.com/...` URL; [params] are appended as query parameters).
     *
     * @param ttl how old a cached answer may be and still be returned without asking GitHub.
     * @param force the user asked to refresh: ignore [ttl] (still not more often than [GitHubTtl.MIN_FORCE_INTERVAL]).
     * @param background an automatic request nobody is waiting on; it leaves the bucket's reserve to the user.
     */
    suspend fun get(
        url: String,
        ttl: Duration,
        force: Boolean = false,
        background: Boolean = false,
        params: List<Pair<String, String>> = emptyList(),
    ): GitHubResponse {
        val key = cacheKey(url, params)
        require(isApiUrl(key)) { "not a GitHub API URL" }
        ensureRateLimitsLoaded()
        return lockFor(key).withLock { fetch(key, ttl, force, background) }
    }

    /** Downloads a release asset from `https://github.com/...` (asset downloads don't count against the API limit). */
    suspend fun download(
        url: String,
        maxBytes: Long,
    ): ByteArray {
        require(isGitHubAssetUrl(url)) { "not a GitHub release asset" }
        val response = httpClient.get(url) { header(HttpHeaders.UserAgent, userAgent) }
        if (!response.status.isSuccess()) throw GitHubHttpException(response.status.value)
        if ((response.contentLength() ?: 0L) > maxBytes) error("download is too large")
        val bytes = response.bodyAsChannel().readRemaining(maxBytes + 1).readByteArray()
        if (bytes.size > maxBytes) error("download is too large")
        return bytes
    }

    /**
     * Fetches the custom social preview image URL (`repository-images.githubusercontent.com`) for
     * `https://github.com/[owner]/[repo]`, or `null` if the repo has no custom social preview or the
     * page cannot be read. Cached persistently and does not count against the REST API rate limit.
     */
    suspend fun repoSocialPreviewUrl(
        owner: String,
        repo: String,
        ttl: Duration = GitHubTtl.SOCIAL_PREVIEW,
        force: Boolean = false,
    ): String? {
        if (!isSafeRepoSegment(owner) || !isSafeRepoSegment(repo)) return null
        val pageUrl = "https://github.com/$owner/$repo"
        val key = "social-preview:$owner/$repo"
        return lockFor(key).withLock {
            val now = clock.now()
            val entry = cached(key)
            val age = entry?.let { now.toEpochMilliseconds() - it.fetchedAt }
            if (entry != null && age != null && age >= 0) {
                val fresh = age < ttl.inWholeMilliseconds
                val forceTooSoon = age < GitHubTtl.MIN_FORCE_INTERVAL.inWholeMilliseconds
                if ((fresh && !force) || (force && forceTooSoon)) {
                    return@withLock entry.body.takeIf { it.isNotEmpty() }
                }
            }

            try {
                httpClient
                    .prepareGet(pageUrl) {
                        header(HttpHeaders.Accept, "text/html")
                        header(HttpHeaders.UserAgent, userAgent)
                    }.execute { response ->
                        when {
                            response.status.isSuccess() -> {
                                val head =
                                    response
                                        .bodyAsChannel()
                                        .readBuffer(MAX_SOCIAL_PREVIEW_HEAD_BYTES)
                                        .readByteArray()
                                        .decodeToString()
                                val previewUrl = extractGitHubSocialPreviewUrl(head)
                                remember(
                                    key,
                                    GitHubCacheEntry(
                                        url = key,
                                        status = response.status.value,
                                        body = previewUrl.orEmpty(),
                                        fetchedAt = clock.now().toEpochMilliseconds(),
                                    ),
                                )
                                previewUrl
                            }

                            response.status == HttpStatusCode.NotFound -> {
                                remember(
                                    key,
                                    GitHubCacheEntry(
                                        url = key,
                                        status = response.status.value,
                                        body = "",
                                        fetchedAt = clock.now().toEpochMilliseconds(),
                                    ),
                                )
                                null
                            }

                            else -> {
                                entry?.body?.takeIf { it.isNotEmpty() }
                            }
                        }
                    }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                logger.w { "GitHub social preview fetch failed for $owner/$repo (${e.message})" }
                entry?.body?.takeIf { it.isNotEmpty() }
            }
        }
    }

    /**
     * Resolves the latest release tag and its downloadable assets via `github.com` web pages
     * (`/releases/latest` + `/releases/expanded_assets/<tag>`), which do not count against the
     * `api.github.com` rate limit. Returns `null` when the repository has no releases or the pages
     * cannot be read.
     */
    suspend fun latestReleaseWeb(
        owner: String,
        repo: String,
    ): GitHubWebRelease? {
        if (!isSafeRepoSegment(owner) || !isSafeRepoSegment(repo)) return null
        return try {
            val latestResponse =
                httpClient.head("https://github.com/$owner/$repo/releases/latest") {
                    header(HttpHeaders.UserAgent, userAgent)
                }
            val resolvedUrl = latestResponse.headers[HttpHeaders.Location] ?: latestResponse.request.url.toString()
            val tag = extractGitHubReleaseTag(resolvedUrl) ?: return null
            val assetsResponse =
                httpClient.get("https://github.com/$owner/$repo/releases/expanded_assets/$tag") {
                    header(HttpHeaders.Accept, "text/html")
                    header(HttpHeaders.UserAgent, userAgent)
                }
            if (!assetsResponse.status.isSuccess()) return null
            val html =
                assetsResponse
                    .bodyAsChannel()
                    .readBuffer(MAX_EXPANDED_ASSETS_BYTES)
                    .readByteArray()
                    .decodeToString()
            val assets = extractGitHubReleaseAssets(html, tag)
            if (assets.isEmpty()) return null
            GitHubWebRelease(
                tagName = tag.decodeURLPart(),
                htmlUrl = "https://github.com/$owner/$repo/releases/tag/$tag",
                assets = assets,
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.w { "GitHub web latest-release fallback failed for $owner/$repo (${e.message})" }
            null
        }
    }

    private suspend fun fetch(
        key: String,
        ttl: Duration,
        force: Boolean,
        background: Boolean,
    ): GitHubResponse {
        val now = clock.now()
        val entry = cached(key)
        val age = entry?.let { now.toEpochMilliseconds() - it.fetchedAt }
        if (entry != null && age != null && age >= 0) {
            val fresh = age < ttl.inWholeMilliseconds
            val forceTooSoon = age < GitHubTtl.MIN_FORCE_INTERVAL.inWholeMilliseconds
            if ((fresh && !force) || (force && forceTooSoon)) return entry.toResponse(stale = false)
        }

        val bucket = bucketOf(key)
        holdBackSeconds(bucket, background, now.epochSeconds)?.let { wait ->
            return entry?.toResponse(stale = true) ?: throw GitHubRateLimitedException(wait)
        }

        val response =
            try {
                httpClient.get(key) {
                    header(HttpHeaders.Accept, "application/vnd.github+json")
                    header("X-GitHub-Api-Version", "2022-11-28")
                    header(HttpHeaders.UserAgent, userAgent)
                    entry?.etag?.let { header(HttpHeaders.IfNoneMatch, it) }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                logger.w { "GitHub request failed (${e.message}); ${if (entry != null) "serving cached copy" else "nothing cached"}" }
                return entry?.toResponse(stale = true) ?: throw e
            }
        recordRateLimit(bucket, response)

        val status = response.status
        return when {
            status == HttpStatusCode.NotModified && entry != null -> {
                val refreshed = entry.copy(fetchedAt = clock.now().toEpochMilliseconds())
                remember(key, refreshed)
                refreshed.toResponse(stale = false)
            }

            status == HttpStatusCode.Forbidden || status == HttpStatusCode.TooManyRequests -> {
                val wait = rateLimitWaitSeconds(response)
                if (wait != null) {
                    // A primary limit (`X-RateLimit-Remaining: 0`) is per bucket; secondary limits (`Retry-After`,
                    // 429) apply to the whole IP, so they pause everything.
                    val secondary = response.headers["X-RateLimit-Remaining"] != "0" || response.headers[HttpHeaders.RetryAfter] != null
                    block(if (secondary) BUCKETS else listOf(bucket), clock.now().epochSeconds + wait)
                    logger.w { "GitHub rate limit hit for '$bucket'; holding requests for ${wait}s" }
                    entry?.toResponse(stale = true) ?: throw GitHubRateLimitedException(wait)
                } else {
                    entry?.toResponse(stale = true) ?: GitHubResponse(status.value, response.bodyAsText(), null)
                }
            }

            // Success and "no such thing" (e.g. `releases/latest` of a repo without releases) are both answers worth
            // keeping; server errors are not.
            status.isSuccess() || status == HttpStatusCode.NotFound -> {
                val fresh =
                    GitHubCacheEntry(
                        url = key,
                        status = status.value,
                        body = response.bodyAsText(),
                        etag = response.headers[HttpHeaders.ETag],
                        fetchedAt = clock.now().toEpochMilliseconds(),
                    )
                remember(key, fresh)
                fresh.toResponse(stale = false)
            }

            else -> {
                entry?.toResponse(stale = true) ?: GitHubResponse(status.value, response.bodyAsText(), null)
            }
        }
    }

    // ---- cache ------------------------------------------------------------------------------------------------------

    private suspend fun cached(key: String): GitHubCacheEntry? {
        memoryLock.withLock { memory[key] }?.let { return it }
        val loaded = runCatching { store.read(key) }.getOrNull()?.takeIf { it.url == key } ?: return null
        memoryLock.withLock { memory[key] = loaded }
        return loaded
    }

    private suspend fun remember(
        key: String,
        entry: GitHubCacheEntry,
    ) {
        memoryLock.withLock { memory[key] = entry }
        runCatching { store.write(key, entry) }.onFailure { logger.w(it) { "Failed to persist GitHub cache entry" } }
    }

    private suspend fun lockFor(key: String): Mutex = memoryLock.withLock { keyLocks.getOrPut(key) { Mutex() } }

    // ---- rate limits ------------------------------------------------------------------------------------------------

    private suspend fun ensureRateLimitsLoaded() {
        if (rateLimitsLoaded) return
        rateLimitLock.withLock {
            if (rateLimitsLoaded) return
            val persisted = runCatching { store.readRateLimits() }.getOrNull().orEmpty()
            _rateLimits.update { persisted + it }
            rateLimitsLoaded = true
        }
    }

    /** Seconds to hold a request for [bucket] back, or null when it may go out. */
    private fun holdBackSeconds(
        bucket: String,
        background: Boolean,
        nowSeconds: Long,
    ): Long? {
        val state = _rateLimits.value[bucket] ?: return null
        state.blockedUntil?.let { if (it > nowSeconds) return it - nowSeconds }
        val reset = state.resetAt ?: return null
        if (reset <= nowSeconds) return null
        val remaining = state.remaining ?: return null
        val reserve = if (background) backgroundReserve(bucket) else 0
        return if (remaining <= reserve) reset - nowSeconds else null
    }

    private suspend fun recordRateLimit(
        bucket: String,
        response: HttpResponse,
    ) {
        val h = response.headers
        val remaining = h["X-RateLimit-Remaining"]?.toIntOrNull() ?: return
        val limit = h["X-RateLimit-Limit"]?.toIntOrNull()
        val reset = h["X-RateLimit-Reset"]?.toLongOrNull()
        val resource = h["X-RateLimit-Resource"] ?: bucket
        _rateLimits.update { it + (resource to (it[resource] ?: GitHubRateLimit()).copy(limit = limit, remaining = remaining, resetAt = reset)) }
        persistRateLimits()
    }

    private suspend fun block(
        buckets: List<String>,
        untilSeconds: Long,
    ) {
        _rateLimits.update { limits ->
            limits + buckets.map { b -> b to (limits[b] ?: GitHubRateLimit()).copy(blockedUntil = untilSeconds, remaining = 0) }
        }
        persistRateLimits()
    }

    private suspend fun persistRateLimits() {
        runCatching { store.writeRateLimits(_rateLimits.value) }.onFailure { logger.w(it) { "Failed to persist GitHub rate limits" } }
    }

    /** Seconds to wait when [response] is a rate-limit refusal, null when it is some other 403. */
    private fun rateLimitWaitSeconds(response: HttpResponse): Long? {
        response.headers[HttpHeaders.RetryAfter]?.toLongOrNull()?.let { return it.coerceIn(1, MAX_BLOCK_SECONDS) }
        if (response.headers["X-RateLimit-Remaining"] != "0") {
            return if (response.status == HttpStatusCode.TooManyRequests) DEFAULT_BLOCK_SECONDS else null
        }
        val reset = response.headers["X-RateLimit-Reset"]?.toLongOrNull() ?: return DEFAULT_BLOCK_SECONDS
        return (reset - clock.now().epochSeconds).coerceIn(1, MAX_BLOCK_SECONDS)
    }

    companion object {
        const val API_HOST = "api.github.com"
        const val DEFAULT_BLOCK_SECONDS = 60L
        const val MAX_BLOCK_SECONDS = 3600L
        private val BUCKETS = listOf("core", "search")

        /** Requests of each bucket that background work leaves for the user (of 60 core / 10 search per hour). */
        fun backgroundReserve(bucket: String): Int = if (bucket == "search") 3 else 15

        fun isApiUrl(url: String): Boolean =
            runCatching {
                val u = Url(url)
                u.protocol.name == "https" && u.host == API_HOST
            }.getOrDefault(false)

        /** The rate-limit bucket GitHub bills a request to. */
        fun bucketOf(url: String): String = if (Url(url).encodedPath.startsWith("/search/")) "search" else "core"

        /** The URL with [params] appended; also the cache key, so equal requests share an entry. */
        fun cacheKey(
            url: String,
            params: List<Pair<String, String>>,
        ): String =
            if (params.isEmpty()) {
                url
            } else {
                URLBuilder(url).apply { params.forEach { (k, v) -> parameters.append(k, v) } }.buildString()
            }
    }
}

/** Release assets are only downloaded from github.com (which redirects to GitHub's own asset hosts). */
fun isGitHubAssetUrl(url: String): Boolean = url.startsWith("https://github.com/") && url.none { it.isWhitespace() || it.code < 0x20 }

private const val REPO_IMAGES_PREFIX = "https://repository-images.githubusercontent.com/"
private const val MAX_SOCIAL_PREVIEW_HEAD_BYTES = 96L * 1024L
private const val MAX_EXPANDED_ASSETS_BYTES = 256L * 1024L
private val META_TAG_REGEX = Regex("""<meta\b[^>]*>""", RegexOption.IGNORE_CASE)
private val OG_IMAGE_PROP_REGEX = Regex("""\bproperty\s*=\s*["']og:image["']""", RegexOption.IGNORE_CASE)
private val CONTENT_ATTR_REGEX = Regex("""\bcontent\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
private val RELEASE_TAG_REGEX = Regex("""/releases/tag/([^/?#]+)""")
private val RELEASE_ASSET_HREF_REGEX = Regex("""href\s*=\s*["'](/[^"'?#]+/releases/download/([^/"'?#]+)/([^/"'?#]+))["']""")
private val SAFE_REPO_SEGMENT = Regex("""^[A-Za-z0-9._-]+$""")

/** A release discovered through `github.com`'s web pages when the REST API rate limit is exhausted. */
data class GitHubWebRelease(
    val tagName: String,
    val htmlUrl: String,
    val assets: List<GitHubWebAsset>,
)

data class GitHubWebAsset(
    val name: String,
    val downloadUrl: String,
)

internal fun extractGitHubReleaseTag(url: String): String? =
    RELEASE_TAG_REGEX
        .find(url)
        ?.groupValues
        ?.get(1)
        ?.takeIf { it.isNotEmpty() }

internal fun extractGitHubReleaseAssets(
    html: String,
    expectedTag: String,
): List<GitHubWebAsset> {
    val seen = LinkedHashSet<String>()
    return buildList {
        for (match in RELEASE_ASSET_HREF_REGEX.findAll(html)) {
            val path = match.groupValues[1]
            val tag = match.groupValues[2]
            val rawName = match.groupValues[3]
            if (tag != expectedTag) continue
            val downloadUrl = "https://github.com$path"
            if (!isGitHubAssetUrl(downloadUrl) || !seen.add(downloadUrl)) continue
            add(GitHubWebAsset(name = rawName.decodeURLPart(), downloadUrl = downloadUrl))
        }
    }
}

/** Custom GitHub repository social preview images are always hosted on `repository-images.githubusercontent.com`. */
fun isGitHubSocialPreviewUrl(url: String): Boolean = url.startsWith(REPO_IMAGES_PREFIX) && url.none { it.isWhitespace() || it.code < 0x20 }

private fun isSafeRepoSegment(segment: String): Boolean = segment.isNotEmpty() && segment != "." && segment != ".." && SAFE_REPO_SEGMENT.matches(segment)

/** Extracts a custom `repository-images.githubusercontent.com` `og:image` URL from a GitHub repo page's HTML. */
internal fun extractGitHubSocialPreviewUrl(html: String): String? {
    for (match in META_TAG_REGEX.findAll(html)) {
        val tag = match.value
        if (!OG_IMAGE_PROP_REGEX.containsMatchIn(tag)) continue
        val url =
            CONTENT_ATTR_REGEX
                .find(tag)
                ?.groupValues
                ?.get(1)
                ?.trim() ?: continue
        if (isGitHubSocialPreviewUrl(url)) return url
    }
    return null
}

private fun GitHubCacheEntry.toResponse(stale: Boolean) = GitHubResponse(status, body, etag, stale)
