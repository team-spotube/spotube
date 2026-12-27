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

package org.spotube.spotube.core.ui.theming

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.spotube.millennium.composables.LocalMillenniumIconContent
import org.spotube.millennium.composables.LocalMillenniumIconResolver
import org.spotube.millennium.composables.MillenniumModalBottomSheetTheme
import org.spotube.millennium.composables.MillenniumTooltipHost
import org.spotube.millennium.composables.MillenniumTopAppBarTheme
import org.spotube.millennium.composables.MillenniumTopAppBarThemeProperties
import org.spotube.millennium.composables.defaultMillenniumModalBottomSheetTheme
import org.spotube.millennium.composables.defaultMillenniumTopAppBarTheme
import org.spotube.millennium.theme.LocalMillenniumInteractionStyle
import org.spotube.millennium.theme.LocalMillenniumSurfaceStyle
import org.spotube.millennium.theme.MillenniumColorSchemes
import org.spotube.millennium.theme.MillenniumColors
import org.spotube.millennium.theme.MillenniumDarkThemeComponents
import org.spotube.millennium.theme.MillenniumLightThemeComponents
import org.spotube.millennium.theme.MillenniumPalette
import org.spotube.millennium.theme.MillenniumTheme
import org.spotube.millennium.theme.MillenniumThemeComponents
import org.spotube.millennium.theme.MillenniumThemeConfig
import org.spotube.millennium.theme.millenniumSelectedGelBrush
import org.spotube.millennium.theme.resolve
import org.spotube.spotube.core.ui.misc.LocalReducedMotion
import org.spotube.spotube.core.ui.theming.engine.CompiledTheme
import org.spotube.spotube.core.ui.theming.engine.LoadedTheme
import org.spotube.spotube.core.ui.theming.engine.LocalAppComponents
import org.spotube.spotube.core.ui.theming.engine.LocalThemeEngine
import org.spotube.spotube.core.ui.theming.engine.PrecompiledTheme
import org.spotube.spotube.core.ui.theming.engine.ThemeAssets
import org.spotube.spotube.core.ui.theming.engine.ThemeEngineHandle
import org.spotube.spotube.core.ui.theming.engine.ThemeEnv
import org.spotube.spotube.core.ui.theming.engine.ThemeIcon
import org.spotube.spotube.core.ui.theming.engine.appBevelBrush
import org.spotube.spotube.core.ui.theming.engine.appPanelBrush
import org.spotube.spotube.core.ui.theming.engine.compileTheme
import org.spotube.spotube.core.ui.theming.engine.parseThemeDocument
import org.spotube.spotube.modules.settings.Theme
import org.spotube.spotube.modules.settings.UserSettings

/**
 * Semantic color roles used across the app, resolved from the active Millennium palette.
 *
 * This is not a second palette: every role is derived from [MillenniumColors], so the
 * whole app follows the selected Millennium accent family and light/dark appearance.
 */
@Immutable
data class AppColors(
    val primary: Color,
    val onPrimary: Color,
    val primaryContainer: Color,
    val onPrimaryContainer: Color,
    val secondary: Color,
    val onSecondary: Color,
    val secondaryContainer: Color,
    val onSecondaryContainer: Color,
    val tertiaryContainer: Color,
    val onTertiaryContainer: Color,
    val background: Color,
    val onBackground: Color,
    val surface: Color,
    val onSurface: Color,
    val surfaceVariant: Color,
    val onSurfaceVariant: Color,
    val surfaceContainer: Color,
    val surfaceContainerHigh: Color,
    val surfaceContainerHighest: Color,
    val inverseSurface: Color,
    val inverseOnSurface: Color,
    val outline: Color,
    val outlineVariant: Color,
    val error: Color,
    val onError: Color,
    val errorContainer: Color,
    val onErrorContainer: Color,
    val scrim: Color,
)

/** Maps Millennium's semantic palette onto the app's role names. */
fun appColorsFrom(m: MillenniumColors): AppColors =
    AppColors(
        primary = m.accent,
        onPrimary = m.onAccent,
        primaryContainer = m.raised,
        onPrimaryContainer = m.text,
        secondary = m.accent,
        onSecondary = m.onAccent,
        secondaryContainer = m.raised,
        onSecondaryContainer = m.text,
        tertiaryContainer = m.raised,
        onTertiaryContainer = m.text,
        background = m.background,
        onBackground = m.text,
        surface = m.surface,
        onSurface = m.text,
        surfaceVariant = m.inset,
        onSurfaceVariant = m.muted,
        surfaceContainer = m.surface,
        surfaceContainerHigh = m.raised,
        surfaceContainerHighest = m.raised,
        inverseSurface = m.text,
        inverseOnSurface = m.background,
        outline = m.border,
        outlineVariant = m.border,
        error = m.danger,
        onError = m.background,
        errorContainer = m.danger.copy(alpha = 0.16f),
        onErrorContainer = m.danger,
        scrim = m.scrim,
    )

/** Named text styles used by the app, independent of Material typography. */
@Immutable
data class AppTypography(
    val displaySmall: TextStyle,
    val headlineLarge: TextStyle,
    val headlineMedium: TextStyle,
    val headlineSmall: TextStyle,
    val titleLarge: TextStyle,
    val titleMedium: TextStyle,
    val titleSmall: TextStyle,
    val bodyLarge: TextStyle,
    val bodyMedium: TextStyle,
    val bodySmall: TextStyle,
    val labelLarge: TextStyle,
    val labelMedium: TextStyle,
    val labelSmall: TextStyle,
)

private fun style(
    size: Int,
    lineHeight: Int,
    weight: FontWeight = FontWeight.Normal,
): TextStyle =
    TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = size.sp,
        lineHeight = lineHeight.sp,
        fontWeight = weight,
    )

val AppDefaultTypography =
    AppTypography(
        displaySmall = style(36, 44),
        headlineLarge = style(32, 40),
        headlineMedium = style(28, 36),
        headlineSmall = style(24, 32),
        titleLarge = style(22, 28, FontWeight.Medium),
        titleMedium = style(16, 24, FontWeight.Medium),
        titleSmall = style(14, 20, FontWeight.Medium),
        bodyLarge = style(16, 24),
        bodyMedium = style(14, 20),
        bodySmall = style(12, 16),
        labelLarge = style(14, 20, FontWeight.Medium),
        labelMedium = style(12, 16, FontWeight.Medium),
        labelSmall = style(11, 16, FontWeight.Medium),
    )

/** Corner shapes used by the app. */
@Immutable
data class AppShapes(
    val small: Shape,
    val medium: Shape,
    val large: Shape,
)

val AppDefaultShapes =
    AppShapes(
        small = RoundedCornerShape(8.dp),
        medium = RoundedCornerShape(12.dp),
        large = RoundedCornerShape(16.dp),
    )

val LocalAppColors =
    staticCompositionLocalOf { appColorsFrom(org.spotube.millennium.theme.MillenniumLightColors) }
val LocalAppTypography = staticCompositionLocalOf { AppDefaultTypography }

/** The theme's app-wide background brush (`tokens.app.background`), or null for the flat palette background. */
val LocalAppBackground = staticCompositionLocalOf<Brush?> { null }

/** Paints the app background: the theme's brush if it has one, else the palette background. Use it for screen-sized backdrops. */
@Composable
fun Modifier.appBackground(): Modifier {
    val brush = LocalAppBackground.current
    return if (brush != null) background(brush) else background(MillenniumTheme.colors.background)
}

/** The theme's `tokens.app.panel` / `tokens.app.bevel` fills, or null to derive them from the palette. */
@Immutable
data class AppFills(
    val panel: Brush? = null,
    val bevel: Brush? = null,
)

val LocalAppFills = staticCompositionLocalOf { AppFills() }

/**
 * Fill for the app's own panels, cards and rows. Use it instead of Millennium's `millenniumPanelBrush`, which a theme
 * cannot reach.
 */
@Composable
fun appPanelBrush(): Brush =
    appPanelBrush(
        MillenniumTheme.colors,
        !LocalMillenniumSurfaceStyle.current.glow,
        LocalAppFills.current.panel,
    )

/** Fill for chips, icon boxes and placeholders. Use it instead of Millennium's `millenniumBevelBrush(colors)`. */
@Composable
fun appBevelBrush(): Brush =
    appBevelBrush(
        MillenniumTheme.colors,
        !LocalMillenniumSurfaceStyle.current.glow,
        LocalAppFills.current.bevel,
    )

/**
 * Hover/press wash for rows the app draws itself, [amount] being the animated 0..0.24 level. Follows
 * `tokens.interaction`: the theme's hover/press brush when set, a flat neutral tint when lighting is off, otherwise
 * Millennium's accent gel. Null draws nothing.
 */
@Composable
fun appRowWash(
    amount: Float,
    pressed: Boolean,
): Brush? {
    if (amount <= 0f) return null
    val style = LocalMillenniumInteractionStyle.current
    (if (pressed) style.pressBrush else style.hoverBrush)?.let { return it }
    val colors = MillenniumTheme.colors
    return if (style.enabled) millenniumSelectedGelBrush(colors, amount) else SolidColor(colors.text.copy(alpha = amount * 0.5f))
}

val LocalAppShapes = staticCompositionLocalOf { AppDefaultShapes }

/** Reads the active app theme tokens, all backed by Millennium. */
object AppTheme {
    val colors: AppColors @Composable get() = LocalAppColors.current
    val typography: AppTypography @Composable get() = LocalAppTypography.current
    val shapes: AppShapes @Composable get() = LocalAppShapes.current
}

/**
 * The app's single source of truth for colour, shape, type and icons.
 *
 * [precompiled] is built once per theme/palette selection (see `ThemeRuntime`), so this composable only picks the
 * light or dark half and installs it: no theme compilation happens while composing. Only themes that read live
 * context (`ctx.player.*`, `ctx.env.compact`) are re-evaluated here when that context changes.
 */
@Composable
fun SpotubeTheme(
    settings: UserSettings,
    precompiled: PrecompiledTheme,
    /** Live app facts exposed to JSON themes as `ctx.*`; ignored by themes that don't read them. */
    liveContext: Map<String, Any?> = emptyMap(),
    content: @Composable () -> Unit,
) {
    val isDarkTheme =
        when (settings.theme) {
            Theme.LIGHT -> false
            Theme.DARK -> true
            Theme.SYSTEM -> isSystemDarkTheme()
        }
    val palette = precompiled.palette

    val needsEnv = precompiled.needsLiveContext || precompiled.usesItemContext
    // Window width is only read when a theme actually depends on it, so resizing doesn't touch the theme otherwise.
    val compact =
        if (needsEnv) {
            val windowWidthDp =
                with(LocalDensity.current) {
                    LocalWindowInfo.current.containerSize.width
                        .toDp()
                }
            windowWidthDp < 600.dp
        } else {
            false
        }

    val compiled =
        if (precompiled.needsLiveContext) {
            remember(precompiled, isDarkTheme, compact, liveContext) { precompiled.compileWith(isDarkTheme, compact, liveContext) }
        } else {
            precompiled.forAppearance(isDarkTheme)
        }
    LaunchedEffect(compiled) {
        compiled.problems.forEach { println("[theme] $it") }
    }

    val install: @Composable (CompiledTheme, @Composable () -> Unit) -> Unit =
        remember(isDarkTheme, palette) {
            { theme, inner -> InstallCompiledTheme(theme, isDarkTheme, palette, inner) }
        }
    val handle =
        remember(precompiled, isDarkTheme, compact, liveContext, install) {
            ThemeEngineHandle(
                usesItemContext = precompiled.usesItemContext,
                compile = { item -> precompiled.forItem(isDarkTheme, item, liveContext, compact) },
                install = install,
            )
        }

    InstallCompiledTheme(compiled, isDarkTheme, palette) {
        MillenniumTooltipHost {
            CompositionLocalProvider(
                LocalThemeEngine provides handle,
                LocalReducedMotion provides settings.reducedMotion,
                content = content,
            )
        }
    }
}

/** Convenience for previews and tests: compiles [theme] once (remembered) and applies it. */
@Composable
fun SpotubeTheme(
    settings: UserSettings,
    theme: LoadedTheme? = null,
    liveContext: Map<String, Any?> = emptyMap(),
    content: @Composable () -> Unit,
) {
    val precompiled = remember(theme, settings.palette) { PrecompiledTheme.create(theme, settings.palette) }
    SpotubeTheme(settings, precompiled, liveContext, content)
}

/** Installs [compiled] as Millennium's config plus the app's own colour, type, shape and icon tokens. */
@Composable
private fun InstallCompiledTheme(
    compiled: CompiledTheme,
    dark: Boolean,
    palette: MillenniumPalette,
    content: @Composable () -> Unit,
) {
    // The compiled appearance fills every slot: only the active one is ever read.
    val config =
        remember(compiled, dark, palette) {
            val c = compiled.colors
            MillenniumThemeConfig(
                colorSchemes = MillenniumColorSchemes(c, c, c, c, c, c),
                light = compiled.components,
                dark = compiled.components,
                palette = palette,
            )
        }
    MillenniumTheme(dark = dark, config = config) {
        val colors = MillenniumTheme.colors
        val appColors = remember(colors) { appColorsFrom(colors) }
        val iconContent =
            remember(compiled.icons) {
                { vector: ImageVector ->
                    val icon = compiled.icons[vector.name]
                    if (icon == null || icon is ThemeIcon.Vector) {
                        null
                    } else {
                        @Composable { m: Modifier, tint: Color -> ThemeIconBody(icon, tint, m) }
                    }
                }
            }
        val iconResolver =
            remember(compiled.icons) {
                { vector: ImageVector -> (compiled.icons[vector.name] as? ThemeIcon.Vector)?.image ?: vector }
            }
        val fills = remember(compiled.appPanel, compiled.appBevel) { AppFills(compiled.appPanel, compiled.appBevel) }
        CompositionLocalProvider(
            LocalAppColors provides appColors,
            LocalAppTypography provides compiled.typography,
            LocalAppShapes provides compiled.shapes,
            LocalAppComponents provides compiled.appComponents,
            LocalThemeIcons provides compiled.icons,
            LocalMillenniumInteractionStyle provides compiled.interaction,
            LocalMillenniumSurfaceStyle provides compiled.surface,
            LocalAppBackground provides compiled.appBackground,
            LocalAppFills provides fills,
            // Icons drawn inside Millennium components (sidebar, icon buttons, ticks) go through this.
            LocalMillenniumIconResolver provides iconResolver,
            LocalMillenniumIconContent provides iconContent,
            content = content,
        )
    }
}

/** Library default is 24dp padding + 16dp spacing, which is far too roomy on phones. */
internal fun compactModalBottomSheetTheme(): MillenniumModalBottomSheetTheme {
    val padding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 8.dp)

    fun org.spotube.millennium.composables.MillenniumModalBottomSheetThemeProperties.compact() = copy(contentPadding = padding, contentSpacing = 8.dp)
    val states = defaultMillenniumModalBottomSheetTheme().states
    return MillenniumModalBottomSheetTheme(
        states =
            org.spotube.millennium.theme.MillenniumControlStateProperty(
                default = states.default.compact(),
                hovered = states.hovered.compact(),
                focused = states.focused.compact(),
                pressed = states.pressed.compact(),
                disabled = states.disabled.compact(),
                selected = states.selected.compact(),
                error = states.error.compact(),
            ),
    )
}

/** Whether the active Millennium appearance is light. */
@Composable
fun isLightAppearance(): Boolean = MillenniumTheme.colors.background.luminance() > 0.5f
