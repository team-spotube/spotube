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

package org.spotube.spotube.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import org.spotube.spotube.core.ui.theming.engine.CompiledTheme

/**
 * What a selected theme looks like to a home screen widget, which the launcher draws (so it can't run
 * Compose or load a theme's font): the card, the text colours, the theme's font and its primary icon button.
 * The widgets draw the card, the buttons and (for the theme's font) their text as bitmaps from this.
 * Null instead of a skin means the plain Millennium look, which keeps the widgets' original glass design.
 */
internal data class WidgetSkin(
    val card: Int,
    val border: Int,
    val cardRadiusDp: Float,
    val text: Int,
    val muted: Int,
    val accent: Int,
    val buttonFill: Int,
    val buttonGlyph: Int,
    val buttonBorder: Int,
    val buttonBorderDp: Float,
    val buttonRadiusDp: Float,
    val regular: Typeface,
    val bold: Typeface,
)

private var fontResolver: FontFamily.Resolver? = null

private fun typeface(context: Context, family: FontFamily?, weight: FontWeight): Typeface = runCatching {
    val resolver = fontResolver ?: createFontFamilyResolver(context.applicationContext).also { fontResolver = it }
    resolver.resolve(family, weight, FontStyle.Normal, FontSynthesis.All).value as? Typeface
}.getOrNull() ?: Typeface.DEFAULT

/** A corner's radius in dp (a pill or circle comes out as large as [maxDp] allows); a non-rounded shape is square. */
private fun Shape.radiusDp(maxDp: Float): Float =
    if (this is CornerBasedShape) minOf(topStart.toPx(Size(100f, 100f), Density(1f)), maxDp) else 0f

internal fun skinOf(context: Context, theme: CompiledTheme): WidgetSkin {
    val c = theme.colors
    val button = theme.components.iconButtonTheme.primary.default
    val family = theme.typography.bodyMedium.fontFamily
    return WidgetSkin(
        card = c.surface.toArgb(),
        border = c.border.toArgb(),
        cardRadiusDp = theme.shapes.large.radiusDp(32f),
        text = c.text.toArgb(),
        muted = c.muted.toArgb(),
        accent = c.accent.toArgb(),
        buttonFill = ((button.background as? SolidColor)?.value ?: c.accent).toArgb(),
        buttonGlyph = (button.foreground ?: c.onAccent).toArgb(),
        buttonBorder = (button.borderColor ?: c.border).toArgb(),
        buttonBorderDp = button.borderWidth.value,
        buttonRadiusDp = button.shape.radiusDp(23f),
        regular = typeface(context, family, FontWeight.Normal),
        bold = typeface(context, family, FontWeight.Bold),
    )
}

/** The card: a flat rounded panel with the theme's border. */
internal fun WidgetSkin.drawCard(canvas: Canvas, w: Int, h: Int, density: Float) {
    val inset = 0.5f * density
    val rect = RectF(inset, inset, w - inset, h - inset)
    val radius = cardRadiusDp * density
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.color = card
    canvas.drawRoundRect(rect, radius, radius, paint)
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 1f * density
    paint.color = border
    canvas.drawRoundRect(rect, radius, radius, paint)
}

internal fun WidgetSkin.cardBitmap(wDp: Int, hDp: Int, density: Float): Bitmap {
    val w = (wDp * density).toInt().coerceAtLeast(1)
    val h = (hDp * density).toInt().coerceAtLeast(1)
    return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { drawCard(Canvas(it), w, h, density) }
}

/** The theme's primary icon button without its glyph (the widget lays the glyph on top). */
internal fun WidgetSkin.buttonBitmap(sizeDp: Int, density: Float): Bitmap {
    val s = (sizeDp * density).toInt().coerceAtLeast(1)
    val out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
    val border = buttonBorderDp * density
    val rect = RectF(border / 2f, border / 2f, s - border / 2f, s - border / 2f)
    val radius = buttonRadiusDp * density
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val canvas = Canvas(out)
    paint.color = buttonFill
    canvas.drawRoundRect(rect, radius, radius, paint)
    if (border > 0f) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = border
        paint.color = buttonBorder
        canvas.drawRoundRect(rect, radius, radius, paint)
    }
    return out
}

/** One text layout in the theme's font; [bold] picks the heavy face. */
internal fun WidgetSkin.layout(
    text: String, sizePx: Float, color: Int, widthPx: Int, maxLines: Int, bold: Boolean = false,
): StaticLayout {
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = if (bold) this@layout.bold else regular
        textSize = sizePx
        this.color = color
    }
    return StaticLayout.Builder.obtain(text, 0, text.length, paint, widthPx.coerceAtLeast(1))
        .setMaxLines(maxLines)
        .setEllipsize(TextUtils.TruncateAt.END)
        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
        .build()
}

internal fun Canvas.drawLayout(layout: StaticLayout, x: Float, y: Float) {
    save()
    translate(x, y)
    layout.draw(this)
    restore()
}

/** Title over artist, in the theme's font, as one bitmap [widthPx] wide (a widget's own text can't take a custom font). */
internal fun WidgetSkin.textBlock(context: Context, title: String, artist: String, widthPx: Int): Bitmap {
    val metrics = context.resources.displayMetrics
    val scale = context.resources.configuration.fontScale
    val d = metrics.density
    val top = layout(title, 16f * d * scale, text, widthPx, 1, bold = true)
    val bottom = layout(artist, 13f * d * scale, muted, widthPx, 1)
    val gap = (2 * d).toInt()
    val out = Bitmap.createBitmap(widthPx.coerceAtLeast(1), top.height + gap + bottom.height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    canvas.drawLayout(top, 0f, 0f)
    canvas.drawLayout(bottom, 0f, (top.height + gap).toFloat())
    return out
}

/** The plain Millennium look for the large Lyrics widget: white text on its dark glass card, [accent] from the cover. */
internal fun plainSkin(accent: Int): WidgetSkin = WidgetSkin(
    card = 0,
    border = 0x59FFFFFF,
    cardRadiusDp = 28f,
    text = 0xFFFFFFFF.toInt(),
    muted = 0xFFF2F6FC.toInt(),
    accent = accent,
    buttonFill = accent,
    buttonGlyph = 0xFFFFFFFF.toInt(),
    buttonBorder = 0,
    buttonBorderDp = 0f,
    buttonRadiusDp = 23f,
    regular = Typeface.create("sans-serif-medium", Typeface.NORMAL),
    bold = Typeface.create("sans-serif-medium", Typeface.BOLD),
)

/**
 * The widget's size in dp as the launcher shows it now. The options hold the smallest size (portrait width, landscape
 * height) and the largest (landscape width, portrait height), so which pair applies depends on the orientation.
 */
internal fun widgetSizeDp(context: Context, manager: AppWidgetManager, id: Int): Pair<Int, Int> {
    val o = manager.getAppWidgetOptions(id)
    fun dp(key: String, default: Int) = o.getInt(key, default).takeIf { it > 0 } ?: default
    return if (context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
        dp(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 250) to dp(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 124)
    } else {
        dp(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250) to dp(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 124)
    }
}
