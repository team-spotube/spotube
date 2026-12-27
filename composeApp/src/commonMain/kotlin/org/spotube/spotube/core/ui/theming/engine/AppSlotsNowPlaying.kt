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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The artwork's colour washing the top of the Now Playing views. */
@Immutable
data class NowPlayingBackdropProps(
    /** How much of the artwork's colour is mixed into the background; 0 turns the wash off. */
    val tintStrength: Float,
    /** Where the wash has faded out, as a fraction of the height. */
    val fadeStop: Float,
    /** The wash is softened until the text on it reaches this contrast ratio. */
    val minContrast: Float,
    /** Colour change between tracks, in milliseconds. */
    val colorMillis: Int,
)

/** Sizes of the phone view. */
@Immutable
data class NowPlayingLayoutProps(
    val maxContentWidth: Dp,
    /** Below this height the view scrolls instead of shrinking the artwork further. */
    val minPageHeight: Dp,
    /** The same with artwork and controls side by side. */
    val minWidePageHeight: Dp,
    /** How much of the lyrics card shows under the controls when there is room, to say it can be scrolled to. */
    val lyricsPeek: Dp,
    /** Space between the artwork and the controls side by side (landscape). */
    val paneSpacing: Dp,
    /** Share of the width the artwork may take side by side. */
    val paneArtworkFraction: Float,
    /** Pages at least this high give the title a second line instead of the artwork the height. */
    val twoLineTitleHeight: Dp,
    /** How far rows of icon buttons reach past the content, so the icons and not their touch areas line up with it. */
    val iconOverhang: Dp,
)

@Immutable
data class NowPlayingArtworkProps(
    val shadowElevation: Dp,
    val placeholderTint: Color,
    /** Size of the icon shown without artwork, as a fraction of the picture. */
    val placeholderFraction: Float,
)

/** The "Playing from" line above the source's name (which uses `expandedPlayer.root.headerStyle`). */
@Immutable
data class NowPlayingSourceProps(
    val labelStyle: TextStyle,
)

@Immutable
data class NowPlayingTransportProps(
    val playSize: Dp,
    val playShape: Shape,
    val skipSize: Dp,
    val skipIconSize: Dp,
    val skipTint: Color,
)

/** Shuffle and repeat; `selected` is on. */
@Immutable
data class NowPlayingToggleProps(
    val size: Dp,
    val iconSize: Dp,
    val background: Brush?,
    val shape: Shape,
)

/** The row under the transport: audio output, lyrics, queue. */
@Immutable
data class NowPlayingActionsProps(
    val padding: PaddingValues,
    val iconSize: Dp,
    val tint: Color,
)

/** Swiping the artwork or the mini player to skip. */
@Immutable
data class NowPlayingSwipeProps(
    /** Share of the width after which letting go skips. */
    val thresholdFraction: Float,
    /** Opacity left once the content has moved its whole width. */
    val edgeAlpha: Float,
    val exitMillis: Int,
    val enterMillis: Int,
)

@Immutable
data class NowPlayingLyricsProps(
    /** Text size of the preview card, relative to the lyrics view. */
    val previewScale: Float,
)

@Immutable
data class NowPlayingDesktopProps(
    val contentPadding: PaddingValues,
    /** Largest artwork beside lyrics. */
    val artworkMaxSize: Dp,
    /** Largest artwork when it has the window to itself. */
    val soloArtworkMaxSize: Dp,
    val artworkShape: Shape,
    /** Share of the width given to the lyrics. */
    val lyricsFraction: Float,
    val infoPadding: PaddingValues,
    val titleStyle: TextStyle,
    val artistStyle: TextStyle,
    /** The artwork making room for lyrics, and the lyrics fading in, in milliseconds. */
    val arrangeMillis: Int,
)

/** The like button of every player; `selected` is liked. */
@Immutable
data class PlayerHeartProps(
    val size: Dp,
    val iconSize: Dp,
    val tint: Color,
)

@Immutable
data class PlayerArtistsProps(
    val hoverColor: Color,
)

/** What the players draw over the slider: the buffered part and the buffering shimmer. */
@Immutable
data class PlayerSeekBarProps(
    val overlayHeight: Dp,
    val bufferedColor: Color,
    val shimmerColor: Color,
    val shimmerMillis: Int,
)

/** The mini player's progress line. */
@Immutable
data class PlayerProgressLineProps(
    val trackColor: Color,
    val bufferedColor: Color,
    val playedColor: Color,
    val shimmerColor: Color,
    val shimmerMillis: Int,
)

@Immutable
data class FloatingPlayerControlsProps(
    val playSize: Dp,
    val playShape: Shape,
    val playIconSize: Dp,
    /** How much of the artwork's colour washes the mini player from the artwork's side; 0 turns it off. */
    val tintStrength: Float,
    val minContrast: Float,
    val colorMillis: Int,
)

/** Slots of the Now Playing views (phone and desktop) and the mini player's gestures. See AppSlots.kt for the recipe. */
object NowPlayingSlots {
    val Backdrop =
        AppSlot(
            component = "nowPlaying",
            variant = "backdrop",
            defaults = { b, _ ->
                // Colour on white looks heavier than the same share of it on black.
                val strength = if (b.colors.background.luminance() > 0.5f) 0.42f else 0.55f
                NowPlayingBackdropProps(tintStrength = strength, fadeStop = 0.72f, minContrast = 4.6f, colorMillis = 600)
            },
            apply = { p, r ->
                p.copy(
                    tintStrength = r.float("tintStrength", p.tintStrength).coerceIn(0f, 1f),
                    fadeStop = r.float("fadeStop", p.fadeStop).coerceIn(0.05f, 1f),
                    minContrast = r.float("minContrast", p.minContrast).coerceIn(1f, 21f),
                    colorMillis = r.int("colorMillis", p.colorMillis).coerceIn(0, 5000),
                )
            },
        )

    val Layout =
        AppSlot(
            component = "nowPlaying",
            variant = "layout",
            defaults = { _, _ ->
                NowPlayingLayoutProps(
                    maxContentWidth = 480.dp,
                    minPageHeight = 440.dp,
                    minWidePageHeight = 340.dp,
                    lyricsPeek = 60.dp,
                    paneSpacing = 32.dp,
                    paneArtworkFraction = 0.42f,
                    twoLineTitleHeight = 700.dp,
                    iconOverhang = 12.dp,
                )
            },
            apply = { p, r ->
                p.copy(
                    maxContentWidth = r.dp("maxContentWidth", p.maxContentWidth),
                    minPageHeight = r.dp("minPageHeight", p.minPageHeight),
                    minWidePageHeight = r.dp("minWidePageHeight", p.minWidePageHeight),
                    lyricsPeek = r.dp("lyricsPeek", p.lyricsPeek),
                    paneSpacing = r.dp("paneSpacing", p.paneSpacing),
                    paneArtworkFraction = r.float("paneArtworkFraction", p.paneArtworkFraction).coerceIn(0.2f, 0.7f),
                    twoLineTitleHeight = r.dp("twoLineTitleHeight", p.twoLineTitleHeight),
                    iconOverhang = r.dp("iconOverhang", p.iconOverhang),
                )
            },
        )

    val Artwork =
        AppSlot(
            component = "nowPlaying",
            variant = "artwork",
            defaults = { b, _ -> NowPlayingArtworkProps(shadowElevation = 12.dp, placeholderTint = b.colors.muted, placeholderFraction = 0.28f) },
            apply = { p, r ->
                p.copy(
                    shadowElevation = r.dp("shadowElevation", p.shadowElevation),
                    placeholderTint = r.color("placeholderTint", p.placeholderTint) ?: p.placeholderTint,
                    placeholderFraction = r.float("placeholderFraction", p.placeholderFraction).coerceIn(0f, 1f),
                )
            },
        )

    val Source =
        AppSlot(
            component = "nowPlaying",
            variant = "source",
            defaults = { b, _ -> NowPlayingSourceProps(b.typography.labelSmall.copy(color = b.colors.text)) },
            apply = { p, r -> p.copy(labelStyle = r.textStyle("labelStyle", p.labelStyle)) },
        )

    val Transport =
        AppSlot(
            component = "nowPlaying",
            variant = "transport",
            defaults = { b, _ ->
                NowPlayingTransportProps(
                    playSize = 72.dp,
                    playShape = CircleShape,
                    skipSize = 56.dp,
                    skipIconSize = 30.dp,
                    skipTint = b.colors.text,
                )
            },
            apply = { p, r ->
                p.copy(
                    playSize = r.dp("playSize", p.playSize),
                    playShape = r.shape("playShape", p.playShape),
                    skipSize = r.dp("skipSize", p.skipSize),
                    skipIconSize = r.dp("skipIconSize", p.skipIconSize),
                    skipTint = r.color("skipTint", p.skipTint) ?: p.skipTint,
                )
            },
        )

    val Toggle =
        AppSlot(
            component = "nowPlaying",
            variant = "toggle",
            defaults = { b, st ->
                NowPlayingToggleProps(
                    size = 44.dp,
                    iconSize = 20.dp,
                    background = if (st == AppState.Selected) SolidColor(b.colors.accent.copy(alpha = 0.16f)) else null,
                    shape = CircleShape,
                )
            },
            apply = { p, r ->
                p.copy(
                    size = r.dp("size", p.size),
                    iconSize = r.dp("iconSize", p.iconSize),
                    background = r.brush("background", p.background),
                    shape = r.shape("shape", p.shape),
                )
            },
        )

    val Actions =
        AppSlot(
            component = "nowPlaying",
            variant = "actions",
            defaults = { b, _ -> NowPlayingActionsProps(PaddingValues(top = 4.dp, bottom = 8.dp), 20.dp, b.colors.muted) },
            apply = { p, r ->
                p.copy(
                    padding = r.padding("padding", p.padding),
                    iconSize = r.dp("iconSize", p.iconSize),
                    tint = r.color("tint", p.tint) ?: p.tint,
                )
            },
        )

    val Swipe =
        AppSlot(
            component = "nowPlaying",
            variant = "swipe",
            defaults = { _, _ -> NowPlayingSwipeProps(thresholdFraction = 0.28f, edgeAlpha = 0f, exitMillis = 160, enterMillis = 260) },
            apply = { p, r ->
                p.copy(
                    thresholdFraction = r.float("thresholdFraction", p.thresholdFraction).coerceIn(0.05f, 0.9f),
                    edgeAlpha = r.float("edgeAlpha", p.edgeAlpha).coerceIn(0f, 1f),
                    exitMillis = r.int("exitMillis", p.exitMillis).coerceIn(0, 2000),
                    enterMillis = r.int("enterMillis", p.enterMillis).coerceIn(0, 2000),
                )
            },
        )

    val Lyrics =
        AppSlot(
            component = "nowPlaying",
            variant = "lyrics",
            defaults = { _, _ -> NowPlayingLyricsProps(previewScale = 0.68f) },
            apply = { p, r -> p.copy(previewScale = r.float("previewScale", p.previewScale).coerceIn(0.3f, 2f)) },
        )

    val Desktop =
        AppSlot(
            component = "nowPlaying",
            variant = "desktop",
            defaults = { b, _ ->
                NowPlayingDesktopProps(
                    contentPadding = PaddingValues(start = 56.dp, end = 56.dp, bottom = 32.dp),
                    artworkMaxSize = 460.dp,
                    soloArtworkMaxSize = 560.dp,
                    artworkShape = RoundedCornerShape(20.dp),
                    lyricsFraction = 0.56f,
                    infoPadding = PaddingValues(top = 24.dp),
                    titleStyle = b.typography.headlineMedium.copy(color = b.colors.text, fontWeight = FontWeight.SemiBold),
                    artistStyle = b.typography.titleLarge.copy(color = b.colors.muted, fontWeight = FontWeight.Normal),
                    arrangeMillis = 450,
                )
            },
            apply = { p, r ->
                p.copy(
                    contentPadding = r.padding("contentPadding", p.contentPadding),
                    artworkMaxSize = r.dp("artworkMaxSize", p.artworkMaxSize),
                    soloArtworkMaxSize = r.dp("soloArtworkMaxSize", p.soloArtworkMaxSize),
                    artworkShape = r.shape("artworkShape", p.artworkShape),
                    lyricsFraction = r.float("lyricsFraction", p.lyricsFraction).coerceIn(0.3f, 0.75f),
                    infoPadding = r.padding("infoPadding", p.infoPadding),
                    titleStyle = r.textStyle("titleStyle", p.titleStyle),
                    artistStyle = r.textStyle("artistStyle", p.artistStyle),
                    arrangeMillis = r.int("arrangeMillis", p.arrangeMillis).coerceIn(0, 5000),
                )
            },
        )

    val Heart =
        AppSlot(
            component = "playerHeart",
            variant = null,
            defaults = { b, st -> PlayerHeartProps(44.dp, 22.dp, if (st == AppState.Selected) b.colors.accent else b.colors.muted) },
            apply = { p, r ->
                p.copy(
                    size = r.dp("size", p.size),
                    iconSize = r.dp("iconSize", p.iconSize),
                    tint = r.color("tint", p.tint) ?: p.tint,
                )
            },
        )

    val Artists =
        AppSlot(
            component = "playerArtists",
            variant = null,
            defaults = { b, _ -> PlayerArtistsProps(b.colors.accent) },
            apply = { p, r -> p.copy(hoverColor = r.color("hoverColor", p.hoverColor) ?: p.hoverColor) },
        )

    val SeekBar =
        AppSlot(
            component = "playerSeekBar",
            variant = "seek",
            defaults = { b, _ ->
                PlayerSeekBarProps(4.dp, b.colors.muted.copy(alpha = 0.30f), b.colors.accent.copy(alpha = 0.38f), 1200)
            },
            apply = { p, r ->
                p.copy(
                    overlayHeight = r.dp("overlayHeight", p.overlayHeight),
                    bufferedColor = r.color("bufferedColor", p.bufferedColor) ?: p.bufferedColor,
                    shimmerColor = r.color("shimmerColor", p.shimmerColor) ?: p.shimmerColor,
                    shimmerMillis = r.int("shimmerMillis", p.shimmerMillis).coerceIn(100, 10_000),
                )
            },
        )

    val ProgressLine =
        AppSlot(
            component = "playerSeekBar",
            variant = "line",
            defaults = { b, _ ->
                PlayerProgressLineProps(
                    trackColor = b.colors.inset.copy(alpha = 0.45f),
                    bufferedColor = b.colors.muted.copy(alpha = 0.35f),
                    playedColor = b.colors.accent,
                    shimmerColor = b.colors.accent.copy(alpha = 0.38f),
                    shimmerMillis = 1200,
                )
            },
            apply = { p, r ->
                p.copy(
                    trackColor = r.color("trackColor", p.trackColor) ?: p.trackColor,
                    bufferedColor = r.color("bufferedColor", p.bufferedColor) ?: p.bufferedColor,
                    playedColor = r.color("playedColor", p.playedColor) ?: p.playedColor,
                    shimmerColor = r.color("shimmerColor", p.shimmerColor) ?: p.shimmerColor,
                    shimmerMillis = r.int("shimmerMillis", p.shimmerMillis).coerceIn(100, 10_000),
                )
            },
        )

    val FloatingPlayerControls =
        AppSlot(
            component = "floatingPlayer",
            variant = "controls",
            defaults = { _, _ ->
                FloatingPlayerControlsProps(
                    playSize = 44.dp,
                    playShape = CircleShape,
                    playIconSize = 20.dp,
                    tintStrength = 0.34f,
                    minContrast = 4.6f,
                    colorMillis = 600,
                )
            },
            apply = { p, r ->
                p.copy(
                    playSize = r.dp("playSize", p.playSize),
                    playShape = r.shape("playShape", p.playShape),
                    playIconSize = r.dp("playIconSize", p.playIconSize),
                    tintStrength = r.float("tintStrength", p.tintStrength).coerceIn(0f, 1f),
                    minContrast = r.float("minContrast", p.minContrast).coerceIn(1f, 21f),
                    colorMillis = r.int("colorMillis", p.colorMillis).coerceIn(0, 5000),
                )
            },
        )

    val all: List<AppSlot<*>> by lazy {
        listOf(
            Backdrop,
            Layout,
            Artwork,
            Source,
            Transport,
            Toggle,
            Actions,
            Swipe,
            Lyrics,
            Desktop,
            Heart,
            Artists,
            SeekBar,
            ProgressLine,
            FloatingPlayerControls,
        )
    }
}
