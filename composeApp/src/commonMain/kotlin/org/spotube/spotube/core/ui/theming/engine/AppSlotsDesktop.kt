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
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// Slots of the desktop shell: side panel, sidebar collections, mini window. See AppSlots.kt for the recipe.

// ---- side panel ------------------------------------------------------------------------------

@Immutable
data class SidePanelRootProps(
    val background: Brush,
    /** Width until the user drags the edge, and the limits of dragging. */
    val width: Dp,
    val minWidth: Dp,
    val maxWidth: Dp,
    /** The page never gets narrower than this: with less room the panel floats over it. */
    val minPageWidth: Dp,
    val contentPadding: PaddingValues,
    /** Only while it floats. */
    val floatingElevation: Dp,
    val floatingScrim: Color,
    val transitionMillis: Int,
)

/** `selected` is the open tab. */
@Immutable
data class SidePanelTabProps(
    val background: Brush?,
    val shape: Shape,
    val height: Dp,
    val padding: PaddingValues,
    val textStyle: TextStyle,
    val borderColor: Color,
    val borderWidth: Dp,
    val headerPadding: PaddingValues,
    val spacing: Dp,
)

/** The edge the panel is resized by. */
@Immutable
data class SidePanelHandleProps(
    val hitWidth: Dp,
    val lineWidth: Dp,
    val color: Color,
    val keyboardStep: Dp,
)

@Immutable
data class SidePanelTrackProps(
    val contentPadding: PaddingValues,
    val artworkShape: Shape,
    val artworkBackground: Color,
    val artworkElevation: Dp,
    val artworkMaxSize: Dp,
    val spacing: Dp,
    val sectionSpacing: Dp,
    val titleStyle: TextStyle,
    val artistStyle: TextStyle,
    val albumStyle: TextStyle,
    val sectionTitleStyle: TextStyle,
    val labelStyle: TextStyle,
    val valueStyle: TextStyle,
    val rowSpacing: Dp,
)

@Immutable
data class SidePanelLyricsProps(
    /** Multiplies the user's lyrics size, which is meant for a whole page. */
    val textScale: Float,
    val messageStyle: TextStyle,
    val messagePadding: PaddingValues,
)

// ---- queue -----------------------------------------------------------------------------------

/** The "Now playing" / "Next up" headings of the queue. */
@Immutable
data class PlayerQueueSectionProps(
    val textStyle: TextStyle,
    val padding: PaddingValues,
)

// ---- player bar ------------------------------------------------------------------------------

@Immutable
data class LargePlayerControlsProps(
    val centerWeight: Float,
    /** The lyrics and queue buttons; `selected` while their panel is open. */
    val actionTint: Color,
    val actionBackground: Brush?,
    val menuWidth: Dp,
    val menuMaxHeight: Dp,
)

// ---- sidebar collections ---------------------------------------------------------------------

// ---- mini window -----------------------------------------------------------------------------

@Immutable
data class MiniPlayerRootProps(
    val background: Brush,
    val width: Dp,
    val height: Dp,
    val contentPadding: PaddingValues,
    val spacing: Dp,
    /** How much of the artwork's own colour washes the window; 0 turns it off. */
    val artworkColorStrength: Float,
    val transitionMillis: Int,
)

@Immutable
data class MiniPlayerArtworkProps(
    val size: Dp,
    val shape: Shape,
    val background: Brush,
    val elevation: Dp,
    val placeholderSize: Dp,
    val placeholderTint: Color,
)

@Immutable
data class MiniPlayerInfoProps(
    val titleStyle: TextStyle,
    val artistStyle: TextStyle,
    val spacing: Dp,
)

@Immutable
data class MiniPlayerTransportProps(
    val controlSize: Dp,
    val playSize: Dp,
    val playIconSize: Dp,
    val controlSpacing: Dp,
    val timelineHeight: Dp,
    val timeStyle: TextStyle,
    val volumeWidth: Dp,
)

object DesktopSlots {
    val SidePanelRoot =
        AppSlot(
            component = "sidePanel",
            variant = "root",
            defaults = { b, _ ->
                SidePanelRootProps(
                    background = SolidColor(b.colors.surface),
                    width = 360.dp,
                    minWidth = 300.dp,
                    maxWidth = 520.dp,
                    minPageWidth = 500.dp,
                    contentPadding = PaddingValues(bottom = 4.dp),
                    floatingElevation = 16.dp,
                    floatingScrim = b.colors.scrim.copy(alpha = 0.25f),
                    transitionMillis = 220,
                )
            },
            apply = { p, r ->
                val minWidth = r.dp("minWidth", p.minWidth)
                p.copy(
                    background = r.brush("background", p.background) ?: p.background,
                    width = r.dp("width", p.width),
                    minWidth = minWidth,
                    maxWidth = r.dp("maxWidth", p.maxWidth).coerceAtLeast(minWidth),
                    minPageWidth = r.dp("minPageWidth", p.minPageWidth),
                    contentPadding = r.padding("contentPadding", p.contentPadding),
                    floatingElevation = r.dp("floatingElevation", p.floatingElevation),
                    floatingScrim = r.color("floatingScrim", p.floatingScrim) ?: p.floatingScrim,
                    transitionMillis = r.int("transitionMillis", p.transitionMillis).coerceIn(0, 2000),
                )
            },
        )

    val SidePanelTab =
        AppSlot(
            component = "sidePanel",
            variant = "tab",
            defaults = { b, st ->
                val c = b.colors
                SidePanelTabProps(
                    background =
                        when (st) {
                            AppState.Selected -> b.bevel
                            AppState.Hovered, AppState.Pressed -> SolidColor(c.text.copy(alpha = 0.06f))
                            else -> null
                        },
                    shape = b.shapes.small,
                    height = 34.dp,
                    padding = PaddingValues(horizontal = 12.dp),
                    textStyle =
                        b.typography.labelLarge.copy(color = if (st == AppState.Default || st == AppState.Disabled) c.muted else c.text),
                    borderColor =
                        when (st) {
                            AppState.Focused -> c.accent
                            AppState.Selected -> c.border
                            else -> c.border.copy(alpha = 0f)
                        },
                    borderWidth = if (st == AppState.Focused) 2.dp else 1.dp,
                    headerPadding = PaddingValues(start = 12.dp, top = 10.dp, end = 8.dp, bottom = 6.dp),
                    spacing = 4.dp,
                )
            },
            apply = { p, r ->
                p.copy(
                    background = r.brush("background", p.background),
                    shape = r.shape("shape", p.shape),
                    height = r.dp("height", p.height),
                    padding = r.padding("padding", p.padding),
                    textStyle = r.textStyle("textStyle", p.textStyle),
                    borderColor = r.color("borderColor", p.borderColor) ?: p.borderColor,
                    borderWidth = r.dp("borderWidth", p.borderWidth),
                    headerPadding = r.padding("headerPadding", p.headerPadding),
                    spacing = r.dp("spacing", p.spacing),
                )
            },
        )

    val SidePanelHandle =
        AppSlot(
            component = "sidePanel",
            variant = "handle",
            defaults = { b, st ->
                val active = st == AppState.Hovered || st == AppState.Focused || st == AppState.Pressed
                SidePanelHandleProps(
                    hitWidth = 8.dp,
                    lineWidth = if (active) 3.dp else 1.dp,
                    color = if (active) b.colors.accent else b.colors.border,
                    keyboardStep = 24.dp,
                )
            },
            apply = { p, r ->
                p.copy(
                    hitWidth = r.dp("hitWidth", p.hitWidth),
                    lineWidth = r.dp("lineWidth", p.lineWidth),
                    color = r.color("color", p.color) ?: p.color,
                    keyboardStep = r.dp("keyboardStep", p.keyboardStep),
                )
            },
        )

    val SidePanelTrack =
        AppSlot(
            component = "sidePanel",
            variant = "track",
            defaults = { b, _ ->
                val c = b.colors
                SidePanelTrackProps(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    artworkShape = b.shapes.medium,
                    artworkBackground = c.raised,
                    artworkElevation = 6.dp,
                    artworkMaxSize = 420.dp,
                    spacing = 4.dp,
                    sectionSpacing = 24.dp,
                    titleStyle = b.typography.titleLarge.copy(color = c.text),
                    artistStyle = b.typography.bodyLarge.copy(color = c.muted),
                    albumStyle = b.typography.bodyMedium.copy(color = c.muted),
                    sectionTitleStyle = b.typography.titleSmall.copy(color = c.text),
                    labelStyle = b.typography.bodySmall.copy(color = c.muted),
                    valueStyle = b.typography.bodySmall.copy(color = c.text),
                    rowSpacing = 8.dp,
                )
            },
            apply = { p, r ->
                p.copy(
                    contentPadding = r.padding("contentPadding", p.contentPadding),
                    artworkShape = r.shape("artworkShape", p.artworkShape),
                    artworkBackground = r.color("artworkBackground", p.artworkBackground) ?: p.artworkBackground,
                    artworkElevation = r.dp("artworkElevation", p.artworkElevation),
                    artworkMaxSize = r.dp("artworkMaxSize", p.artworkMaxSize),
                    spacing = r.dp("spacing", p.spacing),
                    sectionSpacing = r.dp("sectionSpacing", p.sectionSpacing),
                    titleStyle = r.textStyle("titleStyle", p.titleStyle),
                    artistStyle = r.textStyle("artistStyle", p.artistStyle),
                    albumStyle = r.textStyle("albumStyle", p.albumStyle),
                    sectionTitleStyle = r.textStyle("sectionTitleStyle", p.sectionTitleStyle),
                    labelStyle = r.textStyle("labelStyle", p.labelStyle),
                    valueStyle = r.textStyle("valueStyle", p.valueStyle),
                    rowSpacing = r.dp("rowSpacing", p.rowSpacing),
                )
            },
        )

    val SidePanelLyrics =
        AppSlot(
            component = "sidePanel",
            variant = "lyrics",
            defaults = { b, st ->
                SidePanelLyricsProps(
                    textScale = 0.72f,
                    messageStyle = b.typography.bodyMedium.copy(color = if (st == AppState.Error) b.colors.danger else b.colors.muted),
                    messagePadding = PaddingValues(24.dp),
                )
            },
            apply = { p, r ->
                p.copy(
                    textScale = r.float("textScale", p.textScale).coerceIn(0.3f, 2f),
                    messageStyle = r.textStyle("messageStyle", p.messageStyle),
                    messagePadding = r.padding("messagePadding", p.messagePadding),
                )
            },
        )

    val PlayerQueueSection =
        AppSlot(
            component = "playerQueue",
            variant = "section",
            defaults = { b, _ ->
                PlayerQueueSectionProps(
                    textStyle = b.typography.labelMedium.copy(color = b.colors.muted, fontWeight = FontWeight.SemiBold),
                    padding = PaddingValues(start = 12.dp, top = 14.dp, end = 12.dp, bottom = 6.dp),
                )
            },
            apply = { p, r ->
                p.copy(textStyle = r.textStyle("textStyle", p.textStyle), padding = r.padding("padding", p.padding))
            },
        )

    val LargePlayerControls =
        AppSlot(
            component = "largePlayer",
            variant = "controls",
            defaults = { b, st ->
                LargePlayerControlsProps(
                    centerWeight = 1.1f,
                    actionTint = if (st == AppState.Selected) b.colors.accent else b.colors.text,
                    actionBackground = if (st == AppState.Selected) SolidColor(b.colors.accent.copy(alpha = 0.16f)) else null,
                    menuWidth = 220.dp,
                    menuMaxHeight = 560.dp,
                )
            },
            apply = { p, r ->
                p.copy(
                    centerWeight = r.float("centerWeight", p.centerWeight).coerceIn(0.5f, 4f),
                    actionTint = r.color("actionTint", p.actionTint) ?: p.actionTint,
                    actionBackground = r.brush("actionBackground", p.actionBackground),
                    menuWidth = r.dp("menuWidth", p.menuWidth),
                    menuMaxHeight = r.dp("menuMaxHeight", p.menuMaxHeight),
                )
            },
        )

    val MiniPlayerRoot =
        AppSlot(
            component = "miniPlayer",
            variant = "root",
            defaults = { b, _ ->
                MiniPlayerRootProps(
                    background = SolidColor(b.colors.surface),
                    width = 400.dp,
                    height = 148.dp,
                    contentPadding = PaddingValues(12.dp),
                    spacing = 14.dp,
                    artworkColorStrength = 0.18f,
                    transitionMillis = 400,
                )
            },
            apply = { p, r ->
                p.copy(
                    background = r.brush("background", p.background) ?: p.background,
                    width = r.dp("width", p.width),
                    height = r.dp("height", p.height),
                    contentPadding = r.padding("contentPadding", p.contentPadding),
                    spacing = r.dp("spacing", p.spacing),
                    artworkColorStrength = r.float("artworkColorStrength", p.artworkColorStrength).coerceIn(0f, 1f),
                    transitionMillis = r.int("transitionMillis", p.transitionMillis).coerceIn(0, 2000),
                )
            },
        )

    val MiniPlayerArtwork =
        AppSlot(
            component = "miniPlayer",
            variant = "artwork",
            defaults = { b, _ ->
                MiniPlayerArtworkProps(
                    size = 124.dp,
                    shape = b.shapes.medium,
                    background = b.bevel,
                    elevation = 4.dp,
                    placeholderSize = 40.dp,
                    placeholderTint = b.colors.muted,
                )
            },
            apply = { p, r ->
                p.copy(
                    size = r.dp("size", p.size),
                    shape = r.shape("shape", p.shape),
                    background = r.brush("background", p.background) ?: p.background,
                    elevation = r.dp("elevation", p.elevation),
                    placeholderSize = r.dp("placeholderSize", p.placeholderSize),
                    placeholderTint = r.color("placeholderTint", p.placeholderTint) ?: p.placeholderTint,
                )
            },
        )

    val MiniPlayerInfo =
        AppSlot(
            component = "miniPlayer",
            variant = "info",
            defaults = { b, _ ->
                MiniPlayerInfoProps(
                    titleStyle = b.typography.titleSmall.copy(color = b.colors.text),
                    artistStyle = b.typography.bodySmall.copy(color = b.colors.muted),
                    spacing = 1.dp,
                )
            },
            apply = { p, r ->
                p.copy(
                    titleStyle = r.textStyle("titleStyle", p.titleStyle),
                    artistStyle = r.textStyle("artistStyle", p.artistStyle),
                    spacing = r.dp("spacing", p.spacing),
                )
            },
        )

    val MiniPlayerTransport =
        AppSlot(
            component = "miniPlayer",
            variant = "transport",
            defaults = { b, _ ->
                MiniPlayerTransportProps(
                    controlSize = 34.dp,
                    playSize = 40.dp,
                    playIconSize = 18.dp,
                    controlSpacing = 4.dp,
                    timelineHeight = 20.dp,
                    timeStyle = b.typography.labelSmall.copy(color = b.colors.muted),
                    volumeWidth = 72.dp,
                )
            },
            apply = { p, r ->
                p.copy(
                    controlSize = r.dp("controlSize", p.controlSize),
                    playSize = r.dp("playSize", p.playSize),
                    playIconSize = r.dp("playIconSize", p.playIconSize),
                    controlSpacing = r.dp("controlSpacing", p.controlSpacing),
                    timelineHeight = r.dp("timelineHeight", p.timelineHeight),
                    timeStyle = r.textStyle("timeStyle", p.timeStyle),
                    volumeWidth = r.dp("volumeWidth", p.volumeWidth),
                )
            },
        )

    val all: List<AppSlot<*>> by lazy {
        listOf(
            SidePanelRoot,
            SidePanelTab,
            SidePanelHandle,
            SidePanelTrack,
            SidePanelLyrics,
            PlayerQueueSection,
            LargePlayerControls,
            MiniPlayerRoot,
            MiniPlayerArtwork,
            MiniPlayerInfo,
            MiniPlayerTransport,
        )
    }
}
