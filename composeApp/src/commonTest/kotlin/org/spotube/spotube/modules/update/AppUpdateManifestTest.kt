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

package org.spotube.spotube.modules.update

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppUpdateManifestTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val repo = "https://raw.githubusercontent.com/ejjat0909/spotube-download/main"

    private fun parse(text: String) = json.decodeFromString<AppUpdateManifest>(text)

    private fun offered(current: String, manifest: AppUpdateManifest, ignored: String? = null) =
        AppReleaseSelector.select(
            assertNotNull(AppReleaseSelector.parseTag(current)),
            listOf(GitHubRelease(tagName = manifest.version, body = manifest.notesMarkdown)),
            ignored)?.tagName

    @Test
    fun readsTheRecipixStyleManifestAndOptionalExtras() {
        val plain = parse("""{"version": "6.2.1", "url": "$repo/spotube_6.2.1.apk"}""")
        assertEquals("6.2.1", plain.version)
        assertNull(plain.sha256)
        assertTrue(plain.notes.isEmpty())
        assertNull(plain.notesMarkdown)

        val full = parse("""{"version":"6.2.1","url":"$repo/a.apk","sha256":"ab12","notes":"Fixes","extra":1}""")
        assertEquals("ab12", full.sha256)
        assertEquals(listOf("Fixes"), full.notes)

        val list = parse("""{"version":"6.2.3","url":"$repo/a.apk","notes":["First"," Second ",""]}""")
        assertEquals("- First\n- Second", list.notesMarkdown)
    }

    @Test
    fun onlyTheDownloadRepositoryIsTrusted() {
        assertTrue(parse("""{"version":"6.2.1","url":"$repo/spotube_6.2.1.apk"}""").hasTrustedUrl)
        assertFalse(parse("""{"version":"6.2.1","url":"http://raw.githubusercontent.com/ejjat0909/spotube-download/main/a.apk"}""").hasTrustedUrl)
        assertFalse(parse("""{"version":"6.2.1","url":"https://evil.example/ejjat0909/spotube-download/a.apk"}""").hasTrustedUrl)
        assertFalse(parse("""{"version":"6.2.1","url":"https://raw.githubusercontent.com/someone/else/main/a.apk"}""").hasTrustedUrl)
    }

    @Test
    fun readsItsOwnManifestAndNotTheOneFrozenForOlderApps() {
        assertEquals("$repo/latest.json", APP_UPDATE_MANIFEST_URL)
    }

    @Test
    fun releaseAssetsOfTheDownloadRepositoryAreTrusted() {
        fun trusts(url: String) = parse("""{"version":"6.3.4","url":"$url"}""").hasTrustedUrl

        assertTrue(trusts("https://github.com/ejjat0909/spotube-download/releases/download/v6.3.4/Spotube-6.3.4.apk"))
        assertFalse(trusts("http://github.com/ejjat0909/spotube-download/releases/download/v6.3.4/Spotube-6.3.4.apk"))
        assertFalse(trusts("https://github.com/someone/spotube-download/releases/download/v6.3.4/Spotube-6.3.4.apk"))
        assertFalse(trusts("https://github.com/ejjat0909/other/releases/download/v6.3.4/Spotube-6.3.4.apk"))
    }

    @Test
    fun offersOnlyANewerVersionThatIsNotIgnored() {
        val manifest = parse("""{"version":"6.2.1","url":"$repo/a.apk"}""")
        assertEquals("6.2.1", offered("6.2.0", manifest))
        assertNull(offered("6.2.1", manifest))
        assertNull(offered("6.3.0", manifest))
        assertNull(offered("6.2.0", manifest, ignored = "6.2.1"))
    }
}
