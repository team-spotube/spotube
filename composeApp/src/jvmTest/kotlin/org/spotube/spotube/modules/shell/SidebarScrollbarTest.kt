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

package org.spotube.spotube.modules.shell

import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.spotube.millennium.composables.MillenniumSidebar
import org.spotube.millennium.composables.MillenniumSidebarItem
import org.spotube.spotube.core.ui.theming.ThemeInteractionGallery
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SidebarScrollbarTest {
    /** Whether a scrollbar is drawn along the end edge of a sidebar with six items. */
    private fun hasScrollbar(height: Int, dark: Boolean): Boolean {
        val file = File("build/theme-gallery/sidebar-$height-${if (dark) "dark" else "light"}.png")
        ThemeInteractionGallery.render(theme = null, dark = dark, hover = null, out = file, width = 260, height = height) {
            MillenniumSidebar(Modifier.width(240.dp).fillMaxHeight(), collapsed = false, onCollapsedChange = {}) {
                SidebarMenuArea { repeat(6) { MillenniumSidebarItem(label = "Item $it", onClick = {}) } }
            }
        }
        val image = ImageIO.read(file)
        fun brightness(x: Int) = image.getRGB(x, height / 3).let { (it shr 16 and 255) + (it shr 8 and 255) + (it and 255) }
        // The bar stands out from the sidebar beside it.
        val edge = (228..237).map(::brightness)
        return edge.max() - edge.min() > 60
    }

    @Test
    fun `the scrollbar only shows when the items don't fit`() {
        for (dark in listOf(false, true)) {
            assertFalse(hasScrollbar(height = 700, dark), "room to spare, dark=$dark")
            assertTrue(hasScrollbar(height = 150, dark), "too short, dark=$dark")
        }
    }
}
