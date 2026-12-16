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

import kotlinx.serialization.json.Json
import okio.Path.Companion.toPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

class PluginSecurityTest {
    private val parser = Json { ignoreUnknownKeys = true }

    private fun pluginJson(
        name: String = "PoC Traversal",
        author: String = "poc-author",
        extra: String = "",
    ): String =
        """
        {
          "name": "$name",
          "version": "1.0.0",
          "apiVersion": "$PLUGIN_API_VERSION",
          "description": "Test plugin",
          "author": "$author",
          "capabilities": [],
          "abilities": ["scrobble"],
          "contact": "",
          "repository": "",
          "bugs": "",
          "license": "MIT"$extra
        }
        """.trimIndent()

    @Test
    fun pluginEntryIgnoresAttackerSuppliedIdInJson() {
        val baseline = parser.decodeFromString<PluginEntry>(pluginJson())
        for (forgedId in listOf("../plugins/75ffd0c3", "..", "75ffd0c3", "/etc/passwd")) {
            val decoded = parser.decodeFromString<PluginEntry>(
                pluginJson(extra = """, "id": "$forgedId"""")
            )
            assertEquals(baseline.id, decoded.id)
            assertNotEquals(forgedId, decoded.id)
        }
    }

    @Test
    fun savedPluginStateWithLegacyIdFieldStillDeserializes() {
        val legacyJson = """
            {
              "plugins": [
                ${pluginJson(name = "YouTube Music", author = "Piper Plumber", extra = """, "id": "75ffd0c3"""")}
              ],
              "selectedPlugins": {},
              "generation": 2
            }
        """.trimIndent()

        val state = parser.decodeFromString<PluginManagerStates.Data>(legacyJson)
        assertEquals(1, state.plugins.size)
        assertEquals("75ffd0c3", state.plugins.single().id)
        assertEquals(2L, state.generation)
    }

    @Test
    fun resolvePluginDirAcceptsValidHexIds() {
        val base = "/data/spotube/plugins".toPath()
        assertEquals("/data/spotube/plugins/75ffd0c3".toPath(), resolvePluginDir(base, "75ffd0c3"))
        assertEquals("/data/spotube/plugins/a".toPath(), resolvePluginDir(base, "a"))
        assertEquals("/data/spotube/plugins/deadbeef".toPath(), resolvePluginDir(base, "deadbeef"))
    }

    @Test
    fun resolvePluginDirRejectsTraversalAndNonHexIds() {
        val base = "/data/spotube/plugins".toPath()
        val badIds = listOf(
            "",
            ".",
            "..",
            "../plugins/75ffd0c3",
            "../other",
            "75ffd0c3/..",
            "a/b",
            "a\\b",
            "/etc/passwd",
            "75FFD0C3",
            "123456789",
            "not-hex!",
        )
        for (badId in badIds) {
            assertFailsWith<IllegalArgumentException>("Expected rejection for id=$badId") {
                resolvePluginDir(base, badId)
            }
        }
    }
}
