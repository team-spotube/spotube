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

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.TextUnit
import com.mikepenz.markdown.compose.Markdown
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.compose.elements.MarkdownCheckBox
import com.mikepenz.markdown.model.DefaultMarkdownColors
import com.mikepenz.markdown.model.DefaultMarkdownTypography
import com.mikepenz.markdown.model.MarkdownColors
import com.mikepenz.markdown.model.MarkdownTypography
import com.mikepenz.markdown.model.markdownAlertColors
import org.spotube.millennium.composables.MillenniumCheckbox
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.core.ui.theming.isLightAppearance

/**
 * Renders Markdown styled with [AppTheme] tokens so text, code blocks, links,
 * alerts and checkboxes follow the active theme and light/dark appearance.
 */
@Composable
fun AppMarkdown(
    content: String,
    modifier: Modifier = Modifier.fillMaxWidth(),
) {
    Markdown(
        content = content,
        colors = appMarkdownColors(),
        typography = appMarkdownTypography(),
        modifier = modifier,
        components =
            markdownComponents(
                checkbox = { model ->
                    MarkdownCheckBox(
                        content = model.content,
                        node = model.node,
                        style = model.typography.text,
                        checkedIndicator = { checked, indicatorModifier ->
                            MillenniumCheckbox(
                                checked = checked,
                                onCheckedChange = {},
                                label = "",
                                enabled = false,
                                modifier = indicatorModifier,
                            )
                        },
                    )
                },
            ),
    )
}

@Composable
internal fun appMarkdownColors(): MarkdownColors {
    val colors = AppTheme.colors
    val darkTheme = !isLightAppearance()
    val codeBackground = colors.onSurface.copy(alpha = 0.1f)
    return DefaultMarkdownColors(
        text = colors.onSurface,
        codeBackground = codeBackground,
        inlineCodeBackground = codeBackground,
        dividerColor = colors.outlineVariant,
        tableBackground = colors.onSurface.copy(alpha = 0.04f),
        alert = markdownAlertColors(darkTheme = darkTheme),
        highlightText = colors.onSecondaryContainer,
        highlightBackground = colors.secondaryContainer,
    )
}

@Composable
internal fun appMarkdownTypography(): MarkdownTypography {
    val typography = AppTheme.typography
    val colors = AppTheme.colors
    return DefaultMarkdownTypography(
        h1 = typography.headlineLarge,
        h2 = typography.headlineMedium,
        h3 = typography.headlineSmall,
        h4 = typography.titleLarge,
        h5 = typography.titleMedium,
        h6 = typography.titleSmall,
        text = typography.bodyMedium,
        code = typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
        inlineCode =
            typography.bodyMedium.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = TextUnit.Unspecified,
            ),
        quote = typography.bodyMedium.copy(fontStyle = FontStyle.Italic),
        paragraph = typography.bodyMedium,
        ordered = typography.bodyMedium,
        bullet = typography.bodyMedium,
        list = typography.bodyMedium,
        textLink =
            TextLinkStyles(
                style =
                    typography.bodyMedium
                        .copy(
                            color = colors.primary,
                            fontWeight = FontWeight.SemiBold,
                            textDecoration = TextDecoration.Underline,
                        ).toSpanStyle(),
            ),
        table = typography.bodyMedium,
        alertTitle = typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
    )
}
