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

package org.spotube.spotube.core.ui.component

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.use
import com.mikepenz.markdown.model.MarkdownColors
import com.mikepenz.markdown.model.MarkdownTypography
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.core.ui.theming.SpotubeTheme
import org.spotube.spotube.modules.settings.Theme
import org.spotube.spotube.modules.settings.UserSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class)
class AppMarkdownTest {
    private data class Snapshot(
        val colors: MarkdownColors,
        val typography: MarkdownTypography,
        val onSurface: Color,
        val primary: Color,
    )

    private fun renderFor(theme: Theme): Snapshot {
        var captured: Snapshot? = null
        ImageComposeScene(width = 480, height = 320).use { scene ->
            scene.setContent {
                SpotubeTheme(settings = UserSettings(theme = theme)) {
                    captured =
                        Snapshot(
                            colors = appMarkdownColors(),
                            typography = appMarkdownTypography(),
                            onSurface = AppTheme.colors.onSurface,
                            primary = AppTheme.colors.primary,
                        )
                    AppMarkdown(
                        content =
                            """
                            # Heading

                            Body with `code`, [link](https://example.com) and
                            - [x] Done
                            """.trimIndent(),
                    )
                }
            }
            scene.render()
        }
        return assertNotNull(captured)
    }

    @Test
    fun darkModeUsesLightTextColorFromAppTheme() {
        val snapshot = renderFor(Theme.DARK)
        assertEquals(snapshot.onSurface, snapshot.colors.text)
        assertTrue(
            snapshot.colors.text.luminance() > 0.5f,
            "Expected light text in dark mode, got luminance=${snapshot.colors.text.luminance()}",
        )
        assertEquals(
            snapshot.primary,
            snapshot.typography.textLink.style
                ?.color,
        )
    }

    @Test
    fun lightModeUsesDarkTextColorFromAppTheme() {
        val snapshot = renderFor(Theme.LIGHT)
        assertEquals(snapshot.onSurface, snapshot.colors.text)
        assertTrue(
            snapshot.colors.text.luminance() < 0.5f,
            "Expected dark text in light mode, got luminance=${snapshot.colors.text.luminance()}",
        )
        assertEquals(
            snapshot.primary,
            snapshot.typography.textLink.style
                ?.color,
        )
    }
}
