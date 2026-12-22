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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GitHubPluginRepoTest {
    @Test
    fun parsesReleasesAtomFeedAndExpandedAssets() {
        val atomXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <entry>
                <id>tag:github.com,2008:Repository/1035804560/1.1.0</id>
                <title>1.1.0</title>
              </entry>
              <entry>
                <id>tag:github.com,2008:Repository/1035804560/v1.0.1</id>
                <title>Release 1.0.1</title>
              </entry>
            </feed>
        """.trimIndent()

        val entries = GitHubPluginRepository.parseReleasesAtomEntries(atomXml)
        assertEquals(2, entries.size)
        assertEquals("1.1.0", entries[0].tagName)
        assertEquals("1.1.0", entries[0].title)
        assertEquals("v1.0.1", entries[1].tagName)
        assertEquals("Release 1.0.1", entries[1].title)

        val assetsHtml = """
            <ul>
              <li><a href="/sonic-liberation/spotube-plugin-spotify/releases/download/1.1.0/plugin.smplug">plugin.smplug</a></li>
              <li><a href="/sonic-liberation/spotube-plugin-spotify/archive/refs/tags/1.1.0.zip">Source code</a></li>
              <li><a href="/sonic-liberation/spotube-plugin-spotify/releases/download/1.1.0/plugin.smplug">duplicate</a></li>
            </ul>
        """.trimIndent()

        val assets = GitHubPluginRepository.parseExpandedAssetsSmplug(assetsHtml)
        assertEquals(1, assets.size)
        assertEquals("plugin.smplug", assets[0].name)
        assertEquals(
            "https://github.com/sonic-liberation/spotube-plugin-spotify/releases/download/1.1.0/plugin.smplug",
            assets[0].browserDownloadUrl,
        )
        assertTrue(assets[0].name.endsWith(".smplug"))
    }
}
