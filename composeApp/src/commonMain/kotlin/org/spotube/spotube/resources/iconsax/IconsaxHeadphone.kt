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

package org.spotube.spotube.resources.iconsax

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

val Iconsax.IconsaxHeadphone: ImageVector
    get() {
        if (_IconsaxHeadphone != null) {
            return _IconsaxHeadphone!!
        }
        _IconsaxHeadphone = ImageVector.Builder(
            name = "IconsaxHeadphone",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            path(
                fill = SolidColor(Color.White),
                fillAlpha = 0.4f,
                strokeAlpha = 0.4f
            ) {
                moveTo(2.75f, 18.65f)
                curveToRelative(-0.41f, 0f, -0.75f, -0.34f, -0.75f, -0.75f)
                verticalLineToRelative(-5.7f)
                curveToRelative(-0.05f, -2.71f, 0.96f, -5.27f, 2.84f, -7.19f)
                curveToRelative(1.88f, -1.91f, 4.4f, -2.96f, 7.11f, -2.96f)
                curveTo(17.49f, 2.05f, 22f, 6.56f, 22f, 12.1f)
                verticalLineToRelative(5.7f)
                curveToRelative(0f, 0.41f, -0.34f, 0.75f, -0.75f, 0.75f)
                reflectiveCurveToRelative(-0.75f, -0.34f, -0.75f, -0.75f)
                verticalLineToRelative(-5.7f)
                curveToRelative(0f, -4.71f, -3.83f, -8.55f, -8.55f, -8.55f)
                curveToRelative(-2.31f, 0f, -4.45f, 0.89f, -6.04f, 2.51f)
                curveToRelative(-1.6f, 1.63f, -2.45f, 3.8f, -2.41f, 6.12f)
                verticalLineToRelative(5.71f)
                curveToRelative(0f, 0.42f, -0.33f, 0.76f, -0.75f, 0.76f)
                close()
            }
            path(fill = SolidColor(Color.White)) {
                moveTo(5.94f, 12.45f)
                horizontalLineToRelative(-0.13f)
                curveToRelative(-2.1f, 0f, -3.81f, 1.71f, -3.81f, 3.81f)
                verticalLineToRelative(1.88f)
                curveToRelative(0f, 2.1f, 1.71f, 3.81f, 3.81f, 3.81f)
                horizontalLineToRelative(0.13f)
                curveToRelative(2.1f, 0f, 3.81f, -1.71f, 3.81f, -3.81f)
                verticalLineToRelative(-1.88f)
                curveToRelative(0f, -2.1f, -1.71f, -3.81f, -3.81f, -3.81f)
                close()
                moveTo(18.19f, 12.45f)
                horizontalLineToRelative(-0.13f)
                curveToRelative(-2.1f, 0f, -3.81f, 1.71f, -3.81f, 3.81f)
                verticalLineToRelative(1.88f)
                curveToRelative(0f, 2.1f, 1.71f, 3.81f, 3.81f, 3.81f)
                horizontalLineToRelative(0.13f)
                curveToRelative(2.1f, 0f, 3.81f, -1.71f, 3.81f, -3.81f)
                verticalLineToRelative(-1.88f)
                curveToRelative(0f, -2.1f, -1.71f, -3.81f, -3.81f, -3.81f)
                close()
            }
        }.build()

        return _IconsaxHeadphone!!
    }

@Suppress("ObjectPropertyName")
private var _IconsaxHeadphone: ImageVector? = null
