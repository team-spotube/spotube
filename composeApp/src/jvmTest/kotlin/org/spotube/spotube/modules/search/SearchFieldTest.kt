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

package org.spotube.spotube.modules.search

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.use
import org.spotube.spotube.core.ui.theming.SpotubeTheme
import org.spotube.spotube.modules.settings.UserSettings
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import java.awt.event.KeyEvent as AwtKeyEvent

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class SearchFieldTest {
    @Test
    fun aLateEchoOfTheQueryKeepsWhatWasTypedSince() {
        var shown by mutableStateOf("" to 0)
        val reported = mutableListOf<String>()
        ImageComposeScene(600, 200) {
            SpotubeTheme(UserSettings()) {
                SearchField(shown.first, shown.second, emptyList(), { reported += it }, {}, {}, {})
            }
        }.use { scene ->
            var time = 0L

            fun frames() = repeat(4) { scene.render(time++ * 16_000_000L).close() }

            fun type(char: Char) {
                val typed = AwtKeyEvent(JPanel(), AwtKeyEvent.KEY_TYPED, 0, 0, AwtKeyEvent.VK_UNDEFINED, char)
                scene.sendKeyEvent(KeyEvent(Key.Unknown, KeyEventType.Unknown, char.code, nativeEvent = typed))
                frames()
            }
            frames()
            scene.sendPointerEvent(PointerEventType.Press, Offset(200f, 20f))
            scene.sendPointerEvent(PointerEventType.Release, Offset(200f, 20f))
            frames()
            type('a')
            type('b')
            assertEquals("ab", reported.last())
            shown = "a" to 0
            frames()
            type('c')
            assertEquals("abc", reported.last())
            // A recent search was picked.
            shown = "daft punk" to 1
            frames()
            assertEquals("daft punk", reported.last())
        }
    }
}
