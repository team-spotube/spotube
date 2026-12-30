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

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import com.composeunstyled.Text
import org.jetbrains.skia.EncodedImageFormat
import org.spotube.millennium.composables.MillenniumSidebarGroup
import org.spotube.millennium.composables.MillenniumSidebarHeader
import org.spotube.spotube.core.ui.theming.SpotubeTheme
import org.spotube.spotube.core.ui.theming.appBackground
import org.spotube.spotube.modules.settings.UserSettings
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxHome
import org.spotube.spotube.resources.iconsax.IconsaxSearch
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SidebarRailTest {
    private val bounds = mutableMapOf<String, Rect>()

    private fun Modifier.track(key: String) = onGloballyPositioned { bounds[key] = it.boundsInWindow() }

    /** Every frame of collapsing and then expanding a sidebar, as the bounds of its parts. */
    private fun frames(): Pair<List<Map<String, Rect>>, List<Map<String, Rect>>> {
        var expanded by mutableStateOf(true)
        ImageComposeScene(600, 500) {
            SpotubeTheme(UserSettings()) {
                Box(Modifier.fillMaxSize().appBackground()) {
                    RailSidebar(expanded, { expanded = it }, Modifier.track("shell")) { rail ->
                        val icon = remember { Iconsax.IconsaxHome }
                        MillenniumSidebarHeader(Modifier.track("header")) {
                            RailHeader(rail, { Text("Spotube app", maxLines = 1) }, { Box(Modifier.size(44.dp).track("toggle")) })
                        }
                        Box(Modifier.track("home")) { RailItem(rail, "Home", icon, {}, selected = true) }
                        Box(Modifier.track("long")) { RailItem(rail, "A label of many words", Iconsax.IconsaxSearch, {}) }
                        MillenniumSidebarGroup(expanded = true, collapsible = true, onExpandedChange = {}) {
                            Box(Modifier.track("group")) { RailGroupLabel(rail, "On your device") }
                        }
                        Box(Modifier.track("live")) { RailItem(rail, "Devices", icon, {}, status = "Playing on Krtx") }
                    }
                }
            }
        }.use { scene ->
            var time = 0L

            fun record(name: String) =
                List(70) { frame ->
                    val image = scene.render(time)
                    time += 16_000_000L
                    if (frame in listOf(6, 12, 69)) {
                        File("build/theme-gallery/sidebar-rail-$name-$frame.png")
                            .apply { parentFile.mkdirs() }
                            .writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
                    }
                    bounds.toMap()
                }
            record("start")
            expanded = false
            val collapsing = record("collapse")
            expanded = true
            return collapsing to record("expand")
        }
    }

    @Test
    fun `nothing moves up or down while the sidebar changes width`() {
        val (collapsing, expanding) = frames()
        for (part in listOf("header", "home", "long", "group", "live")) {
            val rows = (collapsing + expanding).map { it.getValue(part).run { top to bottom } }.distinct()
            assertEquals(1, rows.size, "$part moved: $rows")
        }
    }

    @Test
    fun `the width goes straight to its goal and the toggle ends up centred`() {
        val (collapsing, expanding) = frames()

        fun widths(frames: List<Map<String, Rect>>) = frames.map { it.getValue("shell").width }
        assertTrue(widths(collapsing).zipWithNext().all { (a, b) -> b <= a }, "overshoots while collapsing")
        assertTrue(widths(expanding).zipWithNext().all { (a, b) -> b >= a }, "overshoots while expanding")

        fun toggles(frames: List<Map<String, Rect>>) = frames.map { it.getValue("toggle").left }
        assertTrue(toggles(collapsing).zipWithNext().all { (a, b) -> b <= a }, "the toggle turns back while collapsing")
        assertTrue(toggles(expanding).zipWithNext().all { (a, b) -> b >= a }, "the toggle turns back while expanding")
        assertEquals(264f, widths(expanding).last())
        val rail = collapsing.last()
        assertEquals(76f, rail.getValue("shell").width)
        assertEquals(38f, rail.getValue("toggle").center.x, 1f)
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun `sidebar press tracking does not consume item clicks`() {
        var clicks = 0
        ImageComposeScene(600, 500) {
            SpotubeTheme(UserSettings()) {
                Box(Modifier.fillMaxSize()) {
                    RailSidebar(true, {}) { rail ->
                        Box(Modifier.track("settings")) {
                            RailItem(rail, "Settings", Iconsax.IconsaxHome, { clicks++ })
                        }
                    }
                }
            }
        }.use { scene ->
            repeat(3) { scene.render(it * 16_000_000L).close() }
            val at = bounds.getValue("settings").center
            scene.sendPointerEvent(PointerEventType.Move, at)
            scene.sendPointerEvent(PointerEventType.Press, at)
            scene.sendPointerEvent(PointerEventType.Release, at)
            repeat(3) { scene.render((it + 3) * 16_000_000L).close() }
        }
        assertEquals(1, clicks)
    }
}
