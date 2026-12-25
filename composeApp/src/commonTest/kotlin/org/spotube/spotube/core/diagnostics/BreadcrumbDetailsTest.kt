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

package org.spotube.spotube.core.diagnostics

import org.spotube.spotube.core.audioplayer.describeTrack
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.core.navigation.routeName
import org.spotube.spotube.core.server.urlSummary
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** What breadcrumbs say about private things. */
class BreadcrumbDetailsTest {
    @Test
    fun screensHaveNoArguments() {
        assertEquals("Home", routeName(Routes.Home))
        assertEquals("LocalFolder", routeName(Routes.LocalFolder("/home/sam/Music (old)")))
    }

    @Test
    fun localTracksDoNotTellTheirPath() {
        assertEquals(listOf<Pair<String, Any?>>("source" to "local"), describeTrack("/home/sam/Music/a.mp3", "YouTube").toList())
        assertEquals(
            listOf<Pair<String, Any?>>("track" to "abc", "source" to "YouTube"),
            describeTrack("http://127.0.0.1:8080/stream/abc", "YouTube").toList())
    }

    @Test
    fun streamAddressesLoseTheirSignature() {
        val signed = "https://cdn.example.com/audio/file.mpd?token=s3cret&sig=s3cret"
        assertEquals("url=cdn.example.com/audio/file.mpd", urlSummary(signed))
        assertFalse("s3cret" in urlSummary("::not a url::?token=s3cret"))
    }
}
