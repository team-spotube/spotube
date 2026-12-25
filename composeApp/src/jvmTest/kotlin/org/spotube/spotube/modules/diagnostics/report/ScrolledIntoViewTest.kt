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

package org.spotube.spotube.modules.diagnostics.report

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ScrolledIntoViewTest {
    @Test
    fun scrollsUpToWhatAppearsAboveTheVisiblePart() {
        val scroll = ScrollState(1_500)
        var issue by mutableStateOf<String?>(null)
        var time = 0L
        ImageComposeScene(400, 400) {
            Column(Modifier.verticalScroll(scroll)) {
                issue?.let { ScrolledIntoView(it) { Box(Modifier.size(100.dp)) } }
                Box(Modifier.height(2_000.dp))
            }
        }.use { scene ->
            fun settle() = repeat(100) { scene.render(time++ * 16_000_000L) }
            settle()
            assertTrue(scroll.value > 1_000)
            issue = "#7"
            settle()
            assertEquals(0, scroll.value)
        }
    }
}
