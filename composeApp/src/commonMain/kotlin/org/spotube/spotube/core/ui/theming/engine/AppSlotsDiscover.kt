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

// Slots of Home, Search and Library. See AppSlots.kt for the recipe.

/** The "recently played" block at the top of Home. */
@Immutable
data class RecentGridProps(
    val compactColumns: Int,
    val mediumColumns: Int,
    val expandedColumns: Int,
    val spacing: Dp,
    /** Space between the block's title and the tiles. */
    val titleSpacing: Dp,
)

/** One recently played collection. `selected` is the one in the player. */
@Immutable
data class RecentTileProps(
    val background: Brush,
    /** Faded in over [background] while hovered, focused or pressed; null adds nothing. */
    val highlightBackground: Brush?,
    val shape: Shape,
    val borderColor: Color,
    val borderWidth: Dp,
    val height: Dp,
    val artworkShape: Shape,
    /** Space between the artwork, the title and the play button. */
    val spacing: Dp,
    val titleStyle: TextStyle,
    val titleMaxLines: Int,
    val playSize: Dp,
    val playIconSize: Dp,
    val transitionMillis: Int,
)

/** What sits beside and under a section's title (the title itself is `section.header`). */
@Immutable
data class SectionActionProps(
    /** Space between the title and the line under it. */
    val textSpacing: Dp,
    val actionStyle: TextStyle,
    val actionPadding: PaddingValues,
    val actionShape: Shape,
    val actionHeight: Dp,
)

/** The strip of genres that switches Home's rows. */
@Immutable
data class GenreTabsProps(
    val padding: PaddingValues,
    val spacing: Dp,
)

/** Home's "set up a source" card, shown under the local history. */
@Immutable
data class SetupCardProps(
    val background: Brush,
    val shape: Shape,
    val borderColor: Color,
    val borderWidth: Dp,
    val margin: Dp,
    val padding: Dp,
    val spacing: Dp,
    val textSpacing: Dp,
    val iconSize: Dp,
    val iconTint: Color,
    val titleStyle: TextStyle,
    val descriptionStyle: TextStyle,
)

/** A full page of cards: "See all" of a Home row, and Search's result pages. */
@Immutable
data class BrowseGridProps(
    val minCellSize: Dp,
    val padding: Dp,
    val spacing: Dp,
    /** The "couldn't load more" line, here and at the end of Home. */
    val statusStyle: TextStyle,
    val statusSpacing: Dp,
)

/** Search's page: the field, the tabs under it and the results. */
@Immutable
data class SearchPageProps(
    val fieldPadding: PaddingValues,
    val fieldMaxWidth: Dp,
    val tabsPadding: PaddingValues,
    val tabsSpacing: Dp,
    /** Space between the blocks of the landing page and of the "All" tab. */
    val sectionSpacing: Dp,
    /** Space between "Top result" and its card. */
    val titleSpacing: Dp,
    val horizontalPadding: Dp,
)

/** What sits inside Search's field; its box and text follow the `textField` component. */
@Immutable
data class SearchFieldProps(
    val height: Dp,
    /** Space before the first icon and between the icons and the text. */
    val spacing: Dp,
    val iconSize: Dp,
    val iconTint: Color,
    val clearSize: Dp,
    val clearIconSize: Dp,
)

/** One recent search on Search's landing page. */
@Immutable
data class RecentSearchRowProps(
    val height: Dp,
    val shape: Shape,
    val padding: PaddingValues,
    val spacing: Dp,
    val textStyle: TextStyle,
    val iconSize: Dp,
    val iconTint: Color,
    val removeSize: Dp,
    val removeIconSize: Dp,
    val removeTint: Color,
)

/** A genre or category tile on Search's landing page. */
@Immutable
data class SearchCategoryProps(
    val background: Brush,
    val shape: Shape,
    val borderColor: Color,
    val borderWidth: Dp,
    val height: Dp,
    val minWidth: Dp,
    val spacing: Dp,
    val padding: PaddingValues,
    val textStyle: TextStyle,
)

/** The best match, first on Search's "All" tab. */
@Immutable
data class TopResultProps(
    val background: Brush,
    val shape: Shape,
    val borderColor: Color,
    val borderWidth: Dp,
    val maxWidth: Dp,
    val padding: Dp,
    val spacing: Dp,
    val textSpacing: Dp,
    val artworkSize: Dp,
    val artworkShape: Shape,
    val titleStyle: TextStyle,
    val subtitleStyle: TextStyle,
    val playSize: Dp,
    val playIconSize: Dp,
)

/** The grid and list of the Library's Playlists, Albums and Artists tabs. */
@Immutable
data class LibraryCollectionProps(
    val minCellSize: Dp,
    val gridSpacing: Dp,
    val listSpacing: Dp,
    val verticalPadding: Dp,
    val horizontalPadding: Dp,
    val tabsPadding: PaddingValues,
    val tabsSpacing: Dp,
)

/** The Library's title bar: the filter field, the menus and the icon buttons. */
@Immutable
data class LibraryToolbarProps(
    /** Of an icon button, on touch layouts and in a wide window. */
    val actionSize: Dp,
    /** The same in a narrow desktop window, where the window controls need room too. */
    val narrowActionSize: Dp,
    val controlHeight: Dp,
    /** Space above and under the controls. */
    val controlSpacing: Dp,
    val fieldWidth: Dp,
    /** While file actions share the bar. */
    val narrowFieldWidth: Dp,
    val fieldPadding: PaddingValues,
    val menuPadding: PaddingValues,
    val menuIconSize: Dp,
    val menuMinWidth: Dp,
)

/** The quiet notices above the Library's items: sign in, or how far a sort reaches. */
@Immutable
data class LibraryNoticeProps(
    val background: Brush,
    val shape: Shape,
    val borderColor: Color,
    val borderWidth: Dp,
    val padding: PaddingValues,
    val spacing: Dp,
    val iconSize: Dp,
    val iconTint: Color,
    val textStyle: TextStyle,
)

/** The mark on a pinned playlist or album, at the corner of its artwork. */
@Immutable
data class PinMarkProps(
    val background: Brush,
    val shape: Shape,
    val size: Dp,
    val iconSize: Dp,
    val iconTint: Color,
    val margin: Dp,
)

object DiscoverSlots {
    private fun AppState.isLit() = this == AppState.Hovered || this == AppState.Focused || this == AppState.Pressed

    val RecentGrid =
        AppSlot(
            component = "recentGrid",
            variant = "root",
            defaults = { _, _ ->
                RecentGridProps(compactColumns = 2, mediumColumns = 3, expandedColumns = 4, spacing = 8.dp, titleSpacing = 12.dp)
            },
            apply = { p, r ->
                p.copy(
                    compactColumns = r.int("compactColumns", p.compactColumns).coerceIn(1, 4),
                    mediumColumns = r.int("mediumColumns", p.mediumColumns).coerceIn(1, 6),
                    expandedColumns = r.int("expandedColumns", p.expandedColumns).coerceIn(1, 8),
                    spacing = r.dp("spacing", p.spacing),
                    titleSpacing = r.dp("titleSpacing", p.titleSpacing),
                )
            },
        )

    val RecentTile =
        AppSlot(
            component = "recentGrid",
            variant = "tile",
            defaults = { b, st ->
                val c = b.colors
                RecentTileProps(
                    background = SolidColor(c.surface),
                    highlightBackground = if (st.isLit()) SolidColor(c.raised) else null,
                    shape = RoundedCornerShape(8.dp),
                    borderColor = if (st == AppState.Focused) c.accent else c.border.copy(alpha = c.border.alpha * 0.6f),
                    borderWidth = if (st == AppState.Focused) 2.dp else 1.dp,
                    height = 56.dp,
                    artworkShape = RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp),
                    spacing = 10.dp,
                    titleStyle =
                        b.typography.labelLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                            color = if (st == AppState.Selected) c.accent else c.text,
                        ),
                    titleMaxLines = 2,
                    playSize = 36.dp,
                    playIconSize = 18.dp,
                    transitionMillis = 140,
                )
            },
            apply = { p, r ->
                p.copy(
                    background = r.brush("background", p.background) ?: p.background,
                    highlightBackground = r.brush("highlightBackground", p.highlightBackground),
                    shape = r.shape("shape", p.shape),
                    borderColor = r.color("borderColor", p.borderColor) ?: p.borderColor,
                    borderWidth = r.dp("borderWidth", p.borderWidth),
                    height = r.dp("height", p.height),
                    artworkShape = r.shape("artworkShape", p.artworkShape),
                    spacing = r.dp("spacing", p.spacing),
                    titleStyle = r.textStyle("titleStyle", p.titleStyle),
                    titleMaxLines = r.int("titleMaxLines", p.titleMaxLines).coerceIn(1, 4),
                    playSize = r.dp("playSize", p.playSize),
                    playIconSize = r.dp("playIconSize", p.playIconSize),
                    transitionMillis = r.int("transitionMillis", p.transitionMillis).coerceIn(0, 2000),
                )
            },
        )

    val SectionAction =
        AppSlot(
            component = "section",
            variant = "action",
            defaults = { b, _ ->
                SectionActionProps(
                    textSpacing = 2.dp,
                    actionStyle = b.typography.labelLarge.copy(color = b.colors.muted, fontWeight = FontWeight.SemiBold),
                    actionPadding = PaddingValues(horizontal = 8.dp),
                    actionShape = RoundedCornerShape(8.dp),
                    actionHeight = 44.dp,
                )
            },
            apply = { p, r ->
                p.copy(
                    textSpacing = r.dp("textSpacing", p.textSpacing),
                    actionStyle = r.textStyle("actionStyle", p.actionStyle),
                    actionPadding = r.padding("actionPadding", p.actionPadding),
                    actionShape = r.shape("actionShape", p.actionShape),
                    actionHeight = r.dp("actionHeight", p.actionHeight),
                )
            },
        )

    val GenreTabs =
        AppSlot(
            component = "genreTabs",
            variant = null,
            defaults = { _, _ -> GenreTabsProps(PaddingValues(horizontal = 16.dp), 8.dp) },
            apply = { p, r -> p.copy(padding = r.padding("padding", p.padding), spacing = r.dp("spacing", p.spacing)) },
        )

    val SetupCard =
        AppSlot(
            component = "setupCard",
            variant = null,
            defaults = { b, _ ->
                val c = b.colors
                SetupCardProps(
                    background = b.panel,
                    shape = RoundedCornerShape(12.dp),
                    borderColor = c.border,
                    borderWidth = 1.dp,
                    margin = 16.dp,
                    padding = 20.dp,
                    spacing = 16.dp,
                    textSpacing = 4.dp,
                    iconSize = 28.dp,
                    iconTint = c.muted,
                    titleStyle = b.typography.titleMedium.copy(color = c.text, fontWeight = FontWeight.SemiBold),
                    descriptionStyle = b.typography.bodyMedium.copy(color = c.muted),
                )
            },
            apply = { p, r ->
                p.copy(
                    background = r.brush("background", p.background) ?: p.background,
                    shape = r.shape("shape", p.shape),
                    borderColor = r.color("borderColor", p.borderColor) ?: p.borderColor,
                    borderWidth = r.dp("borderWidth", p.borderWidth),
                    margin = r.dp("margin", p.margin),
                    padding = r.dp("padding", p.padding),
                    spacing = r.dp("spacing", p.spacing),
                    textSpacing = r.dp("textSpacing", p.textSpacing),
                    iconSize = r.dp("iconSize", p.iconSize),
                    iconTint = r.color("iconTint", p.iconTint) ?: p.iconTint,
                    titleStyle = r.textStyle("titleStyle", p.titleStyle),
                    descriptionStyle = r.textStyle("descriptionStyle", p.descriptionStyle),
                )
            },
        )

    val BrowseGrid =
        AppSlot(
            component = "browseGrid",
            variant = null,
            defaults = { b, _ ->
                BrowseGridProps(
                    minCellSize = 160.dp,
                    padding = 16.dp,
                    spacing = 16.dp,
                    statusStyle = b.typography.bodyMedium.copy(color = b.colors.muted),
                    statusSpacing = 12.dp,
                )
            },
            apply = { p, r ->
                p.copy(
                    minCellSize = r.dp("minCellSize", p.minCellSize),
                    padding = r.dp("padding", p.padding),
                    spacing = r.dp("spacing", p.spacing),
                    statusStyle = r.textStyle("statusStyle", p.statusStyle),
                    statusSpacing = r.dp("statusSpacing", p.statusSpacing),
                )
            },
        )

    val SearchPage =
        AppSlot(
            component = "searchPage",
            variant = "root",
            defaults = { _, _ ->
                SearchPageProps(
                    fieldPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    fieldMaxWidth = 720.dp,
                    tabsPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                    tabsSpacing = 8.dp,
                    sectionSpacing = 24.dp,
                    titleSpacing = 16.dp,
                    horizontalPadding = 16.dp,
                )
            },
            apply = { p, r ->
                p.copy(
                    fieldPadding = r.padding("fieldPadding", p.fieldPadding),
                    fieldMaxWidth = r.dp("fieldMaxWidth", p.fieldMaxWidth),
                    tabsPadding = r.padding("tabsPadding", p.tabsPadding),
                    tabsSpacing = r.dp("tabsSpacing", p.tabsSpacing),
                    sectionSpacing = r.dp("sectionSpacing", p.sectionSpacing),
                    titleSpacing = r.dp("titleSpacing", p.titleSpacing),
                    horizontalPadding = r.dp("horizontalPadding", p.horizontalPadding),
                )
            },
        )

    val SearchField =
        AppSlot(
            component = "searchPage",
            variant = "field",
            defaults = { b, _ ->
                SearchFieldProps(
                    height = 52.dp,
                    spacing = 12.dp,
                    iconSize = 20.dp,
                    iconTint = b.colors.muted,
                    clearSize = 44.dp,
                    clearIconSize = 18.dp,
                )
            },
            apply = { p, r ->
                p.copy(
                    height = r.dp("height", p.height),
                    spacing = r.dp("spacing", p.spacing),
                    iconSize = r.dp("iconSize", p.iconSize),
                    iconTint = r.color("iconTint", p.iconTint) ?: p.iconTint,
                    clearSize = r.dp("clearSize", p.clearSize),
                    clearIconSize = r.dp("clearIconSize", p.clearIconSize),
                )
            },
        )

    val RecentSearchRow =
        AppSlot(
            component = "searchPage",
            variant = "recentSearch",
            defaults = { b, _ ->
                RecentSearchRowProps(
                    height = 48.dp,
                    shape = RoundedCornerShape(8.dp),
                    padding = PaddingValues(start = 12.dp),
                    spacing = 14.dp,
                    textStyle = b.typography.bodyLarge.copy(color = b.colors.text),
                    iconSize = 18.dp,
                    iconTint = b.colors.muted,
                    removeSize = 44.dp,
                    removeIconSize = 16.dp,
                    removeTint = b.colors.muted,
                )
            },
            apply = { p, r ->
                p.copy(
                    height = r.dp("height", p.height),
                    shape = r.shape("shape", p.shape),
                    padding = r.padding("padding", p.padding),
                    spacing = r.dp("spacing", p.spacing),
                    textStyle = r.textStyle("textStyle", p.textStyle),
                    iconSize = r.dp("iconSize", p.iconSize),
                    iconTint = r.color("iconTint", p.iconTint) ?: p.iconTint,
                    removeSize = r.dp("removeSize", p.removeSize),
                    removeIconSize = r.dp("removeIconSize", p.removeIconSize),
                    removeTint = r.color("removeTint", p.removeTint) ?: p.removeTint,
                )
            },
        )

    val SearchCategory =
        AppSlot(
            component = "searchPage",
            variant = "category",
            defaults = { b, st ->
                val c = b.colors
                SearchCategoryProps(
                    background = SolidColor(if (st.isLit()) c.raised else c.raised.copy(alpha = c.raised.alpha * 0.6f)),
                    shape = RoundedCornerShape(10.dp),
                    borderColor = if (st == AppState.Focused) c.accent else c.border.copy(alpha = c.border.alpha * 0.6f),
                    borderWidth = if (st == AppState.Focused) 2.dp else 1.dp,
                    height = 64.dp,
                    minWidth = 160.dp,
                    spacing = 10.dp,
                    padding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    textStyle = b.typography.titleSmall.copy(color = c.text, fontWeight = FontWeight.SemiBold),
                )
            },
            apply = { p, r ->
                p.copy(
                    background = r.brush("background", p.background) ?: p.background,
                    shape = r.shape("shape", p.shape),
                    borderColor = r.color("borderColor", p.borderColor) ?: p.borderColor,
                    borderWidth = r.dp("borderWidth", p.borderWidth),
                    height = r.dp("height", p.height),
                    minWidth = r.dp("minWidth", p.minWidth),
                    spacing = r.dp("spacing", p.spacing),
                    padding = r.padding("padding", p.padding),
                    textStyle = r.textStyle("textStyle", p.textStyle),
                )
            },
        )

    val TopResult =
        AppSlot(
            component = "searchPage",
            variant = "topResult",
            defaults = { b, st ->
                val c = b.colors
                TopResultProps(
                    background = if (st.isLit()) SolidColor(c.raised) else b.panel,
                    shape = RoundedCornerShape(12.dp),
                    borderColor = if (st == AppState.Focused) c.accent else c.border,
                    borderWidth = if (st == AppState.Focused) 2.dp else 1.dp,
                    maxWidth = 560.dp,
                    padding = 16.dp,
                    spacing = 16.dp,
                    textSpacing = 4.dp,
                    artworkSize = 96.dp,
                    artworkShape = RoundedCornerShape(8.dp),
                    titleStyle =
                        b.typography.titleLarge.copy(color = if (st == AppState.Selected) c.accent else c.text, fontWeight = FontWeight.Bold),
                    subtitleStyle = b.typography.bodyMedium.copy(color = c.muted),
                    playSize = 48.dp,
                    playIconSize = 22.dp,
                )
            },
            apply = { p, r ->
                p.copy(
                    background = r.brush("background", p.background) ?: p.background,
                    shape = r.shape("shape", p.shape),
                    borderColor = r.color("borderColor", p.borderColor) ?: p.borderColor,
                    borderWidth = r.dp("borderWidth", p.borderWidth),
                    maxWidth = r.dp("maxWidth", p.maxWidth),
                    padding = r.dp("padding", p.padding),
                    spacing = r.dp("spacing", p.spacing),
                    textSpacing = r.dp("textSpacing", p.textSpacing),
                    artworkSize = r.dp("artworkSize", p.artworkSize),
                    artworkShape = r.shape("artworkShape", p.artworkShape),
                    titleStyle = r.textStyle("titleStyle", p.titleStyle),
                    subtitleStyle = r.textStyle("subtitleStyle", p.subtitleStyle),
                    playSize = r.dp("playSize", p.playSize),
                    playIconSize = r.dp("playIconSize", p.playIconSize),
                )
            },
        )

    val LibraryCollection =
        AppSlot(
            component = "libraryPage",
            variant = "root",
            defaults = { _, _ ->
                LibraryCollectionProps(
                    minCellSize = 160.dp,
                    gridSpacing = 16.dp,
                    listSpacing = 8.dp,
                    verticalPadding = 16.dp,
                    horizontalPadding = 12.dp,
                    tabsPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    tabsSpacing = 8.dp,
                )
            },
            apply = { p, r ->
                p.copy(
                    minCellSize = r.dp("minCellSize", p.minCellSize),
                    gridSpacing = r.dp("gridSpacing", p.gridSpacing),
                    listSpacing = r.dp("listSpacing", p.listSpacing),
                    verticalPadding = r.dp("verticalPadding", p.verticalPadding),
                    horizontalPadding = r.dp("horizontalPadding", p.horizontalPadding),
                    tabsPadding = r.padding("tabsPadding", p.tabsPadding),
                    tabsSpacing = r.dp("tabsSpacing", p.tabsSpacing),
                )
            },
        )

    val LibraryToolbar =
        AppSlot(
            component = "libraryPage",
            variant = "toolbar",
            defaults = { _, _ ->
                LibraryToolbarProps(
                    actionSize = 44.dp,
                    narrowActionSize = 32.dp,
                    controlHeight = 36.dp,
                    controlSpacing = 4.dp,
                    fieldWidth = 280.dp,
                    narrowFieldWidth = 160.dp,
                    fieldPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    menuPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    menuIconSize = 16.dp,
                    menuMinWidth = 220.dp,
                )
            },
            apply = { p, r ->
                p.copy(
                    actionSize = r.dp("actionSize", p.actionSize),
                    narrowActionSize = r.dp("narrowActionSize", p.narrowActionSize),
                    controlHeight = r.dp("controlHeight", p.controlHeight),
                    controlSpacing = r.dp("controlSpacing", p.controlSpacing),
                    fieldWidth = r.dp("fieldWidth", p.fieldWidth),
                    narrowFieldWidth = r.dp("narrowFieldWidth", p.narrowFieldWidth),
                    fieldPadding = r.padding("fieldPadding", p.fieldPadding),
                    menuPadding = r.padding("menuPadding", p.menuPadding),
                    menuIconSize = r.dp("menuIconSize", p.menuIconSize),
                    menuMinWidth = r.dp("menuMinWidth", p.menuMinWidth),
                )
            },
        )

    val LibraryNotice =
        AppSlot(
            component = "libraryPage",
            variant = "notice",
            defaults = { b, _ ->
                LibraryNoticeProps(
                    background = b.panel,
                    shape = RoundedCornerShape(10.dp),
                    borderColor = b.colors.border,
                    borderWidth = 1.dp,
                    padding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    spacing = 10.dp,
                    iconSize = 16.dp,
                    iconTint = b.colors.muted,
                    textStyle = b.typography.bodySmall.copy(color = b.colors.muted),
                )
            },
            apply = { p, r ->
                p.copy(
                    background = r.brush("background", p.background) ?: p.background,
                    shape = r.shape("shape", p.shape),
                    borderColor = r.color("borderColor", p.borderColor) ?: p.borderColor,
                    borderWidth = r.dp("borderWidth", p.borderWidth),
                    padding = r.padding("padding", p.padding),
                    spacing = r.dp("spacing", p.spacing),
                    iconSize = r.dp("iconSize", p.iconSize),
                    iconTint = r.color("iconTint", p.iconTint) ?: p.iconTint,
                    textStyle = r.textStyle("textStyle", p.textStyle),
                )
            },
        )

    val PinMark =
        AppSlot(
            component = "libraryPage",
            variant = "pinMark",
            defaults = { b, _ ->
                PinMarkProps(
                    background = SolidColor(b.colors.surface),
                    shape = CircleShape,
                    size = 22.dp,
                    iconSize = 12.dp,
                    iconTint = b.colors.text,
                    margin = 6.dp,
                )
            },
            apply = { p, r ->
                p.copy(
                    background = r.brush("background", p.background) ?: p.background,
                    shape = r.shape("shape", p.shape),
                    size = r.dp("size", p.size),
                    iconSize = r.dp("iconSize", p.iconSize),
                    iconTint = r.color("iconTint", p.iconTint) ?: p.iconTint,
                    margin = r.dp("margin", p.margin),
                )
            },
        )

    val all: List<AppSlot<*>> by lazy {
        listOf(
            RecentGrid,
            RecentTile,
            SectionAction,
            GenreTabs,
            SetupCard,
            BrowseGrid,
            SearchPage,
            SearchField,
            RecentSearchRow,
            SearchCategory,
            TopResult,
            LibraryCollection,
            LibraryToolbar,
            LibraryNotice,
            PinMark,
        )
    }
}
