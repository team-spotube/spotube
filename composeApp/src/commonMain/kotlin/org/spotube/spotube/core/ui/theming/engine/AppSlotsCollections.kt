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

package org.spotube.spotube.core.ui.theming.engine

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// ---- collection pages (album, playlist, liked songs, artist) ---------------------------------

/** The artwork-coloured wash behind the top of a collection page. */
@Immutable
data class CollectionBackdropProps(
    /** How much of the artwork's colour is mixed into the page, 0..1. 0 turns it off. */
    val strength: Float,
    val height: Dp,
    val compactHeight: Dp,
    /** Used for artwork without a colour of its own. */
    val neutralColor: Color,
    val fadeMillis: Int,
)

/** Layout and typography of the header that `collectionHeader` doesn't cover. */
@Immutable
data class CollectionPageHeaderProps(
    val maxWidth: Dp,
    val padding: PaddingValues,
    val compactPadding: PaddingValues,
    /** Between artwork, text and the action row. */
    val contentSpacing: Dp,
    val artworkElevation: Dp,
    /** Artist pictures. */
    val roundArtworkShape: Shape,
    /** "Album", "Playlist"... above the title. */
    val typeStyle: TextStyle,
    /** Year, song count, length. */
    val metaStyle: TextStyle,
    /** Owner and artist names. */
    val linkStyle: TextStyle,
    val titleMaxLines: Int,
    val descriptionMaxLines: Int,
    val playHeight: Dp,
    val compactPlaySize: Dp,
    val actionSize: Dp,
    val actionIconSize: Dp,
    val actionTint: Color,
    /** A switched-on action: the filled heart. */
    val activeActionTint: Color,
    val actionSpacing: Dp,
    /** Between the sections of the artist page. */
    val sectionSpacing: Dp,
    val sectionTitleStyle: TextStyle,
    /** Line length of the artist's biography. */
    val aboutMaxWidth: Dp,
)

/** The bar with title and Play that stays once the header has scrolled away. */
@Immutable
data class CollectionBarProps(
    val background: Brush,
    val playSize: Dp,
    val fadeMillis: Int,
)

// ---- track lists -----------------------------------------------------------------------------

@Immutable
data class ExplicitBadgeProps(
    val size: Dp,
    val shape: Shape,
    val background: Color,
    val textStyle: TextStyle,
    val spacing: Dp,
)

/** The bars that mark what is playing, in track rows, on cards and in page headers. */
@Immutable
data class PlayingIndicatorProps(
    val color: Color,
    val barWidth: Dp,
    val gap: Dp,
    val height: Dp,
    val bars: Int,
    val periodMillis: Int,
)

@Immutable
data class DiscHeaderProps(
    val textStyle: TextStyle,
    val padding: PaddingValues,
    val iconSize: Dp,
    val iconTint: Color,
    val spacing: Dp,
)

/** The surface track rows sit on: nothing by default, a theme can bring back a panel. */
@Immutable
data class TrackSurfaceProps(
    val background: Brush?,
    val shape: Shape,
    val borderColor: Color,
    val borderWidth: Dp,
    /** Line between rows; transparent draws none. */
    val separatorColor: Color,
    /** Strength of the hover/focus and press washes on a row, 0..0.24. */
    val hoverWash: Float,
    val pressWash: Float,
    /** Width of a row's menu on large screens. */
    val menuWidth: Dp,
    /** Height at which that menu starts to scroll; short windows cap it further. */
    val menuMaxHeight: Dp,
    val horizontalPadding: Dp,
    val compactHorizontalPadding: Dp,
    val maxWidth: Dp,
)

/** Filter, sort and select above a track list. */
@Immutable
data class TrackToolbarProps(
    val padding: PaddingValues,
    val spacing: Dp,
    val fieldMaxWidth: Dp,
)

/** The floating bar shown while tracks are selected. */
@Immutable
data class SelectionBarProps(
    val background: Brush,
    val shape: Shape,
    val borderColor: Color,
    val borderWidth: Dp,
    val shadowElevation: Dp,
    val padding: PaddingValues,
    val margin: Dp,
    val maxWidth: Dp,
    val textStyle: TextStyle,
    val spacing: Dp,
)

/** The shapes that stand in for content while it loads. */
@Immutable
data class SkeletonProps(
    val background: Brush,
)

// ---- errors ----------------------------------------------------------------------------------

@Immutable
data class ErrorLogProps(
    val background: Brush,
    val shape: Shape,
    val borderColor: Color,
    val borderWidth: Dp,
    /** Width of the message, buttons and details. */
    val maxWidth: Dp,
)

/** Slots of collection pages, track rows and error displays. See AppSlots.kt for the recipe. */
object CollectionsSlots {
    val Backdrop =
        AppSlot(
            component = "collectionPage",
            variant = "backdrop",
            defaults = { b, _ ->
                CollectionBackdropProps(
                    strength = if (b.flat) 0.22f else 0.34f,
                    height = 420.dp,
                    compactHeight = 520.dp,
                    neutralColor = b.colors.text.copy(alpha = 0.06f),
                    fadeMillis = 400,
                )
            },
            apply = { p, r ->
                p.copy(
                    strength = r.float("strength", p.strength).coerceIn(0f, 1f),
                    height = r.dp("height", p.height),
                    compactHeight = r.dp("compactHeight", p.compactHeight),
                    neutralColor = r.color("neutralColor", p.neutralColor) ?: p.neutralColor,
                    fadeMillis = r.int("fadeMillis", p.fadeMillis).coerceIn(0, 2000),
                )
            },
        )

    val PageHeader =
        AppSlot(
            component = "collectionPage",
            variant = "header",
            defaults = { b, _ ->
                val t = b.typography
                val c = b.colors
                CollectionPageHeaderProps(
                    maxWidth = 1280.dp,
                    padding = PaddingValues(start = 12.dp, end = 12.dp, top = 16.dp, bottom = 8.dp),
                    compactPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 16.dp, bottom = 0.dp),
                    contentSpacing = 16.dp,
                    artworkElevation = if (b.flat) 0.dp else 16.dp,
                    roundArtworkShape = CircleShape,
                    typeStyle = t.labelMedium.copy(color = c.muted, fontWeight = FontWeight.SemiBold),
                    metaStyle = t.bodyMedium.copy(color = c.muted),
                    linkStyle = t.bodyMedium.copy(color = c.text, fontWeight = FontWeight.SemiBold),
                    titleMaxLines = 2,
                    descriptionMaxLines = 2,
                    playHeight = 48.dp,
                    compactPlaySize = 56.dp,
                    actionSize = 44.dp,
                    actionIconSize = 22.dp,
                    actionTint = c.muted,
                    activeActionTint = c.accent,
                    actionSpacing = 4.dp,
                    sectionSpacing = 28.dp,
                    sectionTitleStyle = t.titleLarge.copy(fontWeight = FontWeight.Bold),
                    aboutMaxWidth = 720.dp,
                )
            },
            apply = { p, r ->
                p.copy(
                    maxWidth = r.dp("maxWidth", p.maxWidth),
                    padding = r.padding("padding", p.padding),
                    compactPadding = r.padding("compactPadding", p.compactPadding),
                    contentSpacing = r.dp("contentSpacing", p.contentSpacing),
                    artworkElevation = r.dp("artworkElevation", p.artworkElevation),
                    roundArtworkShape = r.shape("roundArtworkShape", p.roundArtworkShape),
                    typeStyle = r.textStyle("typeStyle", p.typeStyle),
                    metaStyle = r.textStyle("metaStyle", p.metaStyle),
                    linkStyle = r.textStyle("linkStyle", p.linkStyle),
                    titleMaxLines = r.int("titleMaxLines", p.titleMaxLines).coerceIn(1, 6),
                    descriptionMaxLines = r.int("descriptionMaxLines", p.descriptionMaxLines).coerceIn(0, 12),
                    playHeight = r.dp("playHeight", p.playHeight),
                    compactPlaySize = r.dp("compactPlaySize", p.compactPlaySize),
                    actionSize = r.dp("actionSize", p.actionSize),
                    actionIconSize = r.dp("actionIconSize", p.actionIconSize),
                    actionTint = r.color("actionTint", p.actionTint) ?: p.actionTint,
                    activeActionTint = r.color("activeActionTint", p.activeActionTint) ?: p.activeActionTint,
                    actionSpacing = r.dp("actionSpacing", p.actionSpacing),
                    sectionSpacing = r.dp("sectionSpacing", p.sectionSpacing),
                    sectionTitleStyle = r.textStyle("sectionTitleStyle", p.sectionTitleStyle),
                    aboutMaxWidth = r.dp("aboutMaxWidth", p.aboutMaxWidth),
                )
            },
        )

    val CollapsedBar =
        AppSlot(
            component = "collectionPage",
            variant = "bar",
            defaults = { b, _ -> CollectionBarProps(background = b.panel, playSize = 40.dp, fadeMillis = 180) },
            apply = { p, r ->
                p.copy(
                    background = r.brush("background", p.background) ?: p.background,
                    playSize = r.dp("playSize", p.playSize),
                    fadeMillis = r.int("fadeMillis", p.fadeMillis).coerceIn(0, 2000),
                )
            },
        )

    val ExplicitBadge =
        AppSlot(
            component = "trackExtras",
            variant = "badge",
            defaults = { b, _ ->
                ExplicitBadgeProps(
                    size = 15.dp,
                    shape = RoundedCornerShape(3.dp),
                    background = b.colors.text.copy(alpha = 0.12f),
                    textStyle =
                        b.typography.labelSmall.copy(
                            color = b.colors.muted,
                            fontSize = 10.sp,
                            lineHeight = 12.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                    spacing = 6.dp,
                )
            },
            apply = { p, r ->
                p.copy(
                    size = r.dp("size", p.size),
                    shape = r.shape("shape", p.shape),
                    background = r.color("background", p.background) ?: p.background,
                    textStyle = r.textStyle("textStyle", p.textStyle),
                    spacing = r.dp("spacing", p.spacing),
                )
            },
        )

    val PlayingIndicator =
        AppSlot(
            component = "trackExtras",
            variant = "indicator",
            defaults = { b, _ ->
                PlayingIndicatorProps(
                    color = b.colors.accent,
                    barWidth = 3.dp,
                    gap = 2.dp,
                    height = 14.dp,
                    bars = 3,
                    periodMillis = 900,
                )
            },
            apply = { p, r ->
                p.copy(
                    color = r.color("color", p.color) ?: p.color,
                    barWidth = r.dp("barWidth", p.barWidth),
                    gap = r.dp("gap", p.gap),
                    height = r.dp("height", p.height),
                    bars = r.int("bars", p.bars).coerceIn(1, 8),
                    periodMillis = r.int("periodMillis", p.periodMillis).coerceIn(200, 5000),
                )
            },
        )

    val DiscHeader =
        AppSlot(
            component = "trackExtras",
            variant = "disc",
            defaults = { b, _ ->
                DiscHeaderProps(
                    textStyle = b.typography.titleSmall.copy(color = b.colors.muted),
                    padding = PaddingValues(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 8.dp),
                    iconSize = 18.dp,
                    iconTint = b.colors.muted,
                    spacing = 10.dp,
                )
            },
            apply = { p, r ->
                p.copy(
                    textStyle = r.textStyle("textStyle", p.textStyle),
                    padding = r.padding("padding", p.padding),
                    iconSize = r.dp("iconSize", p.iconSize),
                    iconTint = r.color("iconTint", p.iconTint) ?: p.iconTint,
                    spacing = r.dp("spacing", p.spacing),
                )
            },
        )

    val TrackSurface =
        AppSlot(
            component = "trackExtras",
            variant = "list",
            defaults = { b, _ ->
                TrackSurfaceProps(
                    background = null,
                    shape = b.shapes.medium,
                    borderColor = b.colors.border.copy(alpha = 0f),
                    borderWidth = 0.dp,
                    separatorColor = Color.Transparent,
                    hoverWash = 0.10f,
                    pressWash = 0.18f,
                    menuWidth = 248.dp,
                    menuMaxHeight = 520.dp,
                    horizontalPadding = 16.dp,
                    compactHorizontalPadding = 4.dp,
                    maxWidth = 1280.dp,
                )
            },
            apply = { p, r ->
                p.copy(
                    background = r.brush("background", p.background),
                    shape = r.shape("shape", p.shape),
                    borderColor = r.color("borderColor", p.borderColor) ?: p.borderColor,
                    borderWidth = r.dp("borderWidth", p.borderWidth),
                    separatorColor = r.color("separatorColor", p.separatorColor) ?: p.separatorColor,
                    hoverWash = r.float("hoverWash", p.hoverWash).coerceIn(0f, 0.24f),
                    pressWash = r.float("pressWash", p.pressWash).coerceIn(0f, 0.24f),
                    menuWidth = r.dp("menuWidth", p.menuWidth),
                    menuMaxHeight = r.dp("menuMaxHeight", p.menuMaxHeight),
                    horizontalPadding = r.dp("horizontalPadding", p.horizontalPadding),
                    compactHorizontalPadding = r.dp("compactHorizontalPadding", p.compactHorizontalPadding),
                    maxWidth = r.dp("maxWidth", p.maxWidth),
                )
            },
        )

    val TrackToolbar =
        AppSlot(
            component = "trackExtras",
            variant = "toolbar",
            defaults = { _, _ ->
                TrackToolbarProps(
                    padding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    spacing = 4.dp,
                    fieldMaxWidth = 320.dp,
                )
            },
            apply = { p, r ->
                p.copy(
                    padding = r.padding("padding", p.padding),
                    spacing = r.dp("spacing", p.spacing),
                    fieldMaxWidth = r.dp("fieldMaxWidth", p.fieldMaxWidth),
                )
            },
        )

    val SelectionBar =
        AppSlot(
            component = "trackExtras",
            variant = "selection",
            defaults = { b, _ ->
                SelectionBarProps(
                    background = b.panel,
                    shape = b.shapes.large,
                    borderColor = b.colors.border,
                    borderWidth = 1.dp,
                    shadowElevation = if (b.flat) 2.dp else 10.dp,
                    padding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    margin = 12.dp,
                    maxWidth = 640.dp,
                    textStyle = b.typography.titleSmall.copy(color = b.colors.text),
                    spacing = 4.dp,
                )
            },
            apply = { p, r ->
                p.copy(
                    background = r.brush("background", p.background) ?: p.background,
                    shape = r.shape("shape", p.shape),
                    borderColor = r.color("borderColor", p.borderColor) ?: p.borderColor,
                    borderWidth = r.dp("borderWidth", p.borderWidth),
                    shadowElevation = r.dp("shadowElevation", p.shadowElevation),
                    padding = r.padding("padding", p.padding),
                    margin = r.dp("margin", p.margin),
                    maxWidth = r.dp("maxWidth", p.maxWidth),
                    textStyle = r.textStyle("textStyle", p.textStyle),
                    spacing = r.dp("spacing", p.spacing),
                )
            },
        )

    val ErrorLog =
        AppSlot(
            component = "errorExtras",
            variant = "log",
            defaults = { b, _ ->
                ErrorLogProps(
                    background = b.bevel,
                    shape = b.shapes.medium,
                    borderColor = b.colors.border,
                    borderWidth = 1.dp,
                    maxWidth = 480.dp,
                )
            },
            apply = { p, r ->
                p.copy(
                    background = r.brush("background", p.background) ?: p.background,
                    shape = r.shape("shape", p.shape),
                    borderColor = r.color("borderColor", p.borderColor) ?: p.borderColor,
                    borderWidth = r.dp("borderWidth", p.borderWidth),
                    maxWidth = r.dp("maxWidth", p.maxWidth),
                )
            },
        )

    val Skeleton =
        AppSlot(
            component = "skeleton",
            variant = "fill",
            defaults = { b, _ -> SkeletonProps(background = SolidColor(b.colors.text.copy(alpha = 0.12f))) },
            apply = { p, r -> p.copy(background = r.brush("background", p.background) ?: p.background) },
        )

    val all: List<AppSlot<*>> by lazy {
        listOf(
            Backdrop,
            PageHeader,
            CollapsedBar,
            ExplicitBadge,
            PlayingIndicator,
            DiscHeader,
            TrackSurface,
            TrackToolbar,
            SelectionBar,
            ErrorLog,
            Skeleton,
        )
    }
}
