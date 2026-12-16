/* Copyright (C) 2026 Kingkor Roy Tirtho and Spotube Contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.spotube.spotube.core.deeplink

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class OpenedAudioFileTest {
    @Test
    fun `content uris are kept as they are even without an extension`() {
        val uri = "content://media/external/audio/media/42"
        assertEquals(uri, openedAudioLocation(uri))
    }

    @Test
    fun `file uris become decoded paths`() {
        assertEquals("/Users/a b/Song 1.mp3", openedAudioLocation("file:///Users/a%20b/Song%201.mp3"))
    }

    @Test
    fun `plain unix and windows paths are accepted`() {
        assertEquals("/music/x.FLAC", openedAudioLocation("/music/x.FLAC"))
        assertEquals("C:\\Music\\x.opus", openedAudioLocation("C:\\Music\\x.opus"))
    }

    @Test
    fun `things that are not music files are ignored`() {
        assertNull(openedAudioLocation("spotube://open/playlist/1"))
        assertNull(openedAudioLocation("https://example.com/a.mp3"))
        assertNull(openedAudioLocation("/documents/report.pdf"))
        assertNull(openedAudioLocation("--verbose"))
        assertNull(openedAudioLocation(""))
    }
}
