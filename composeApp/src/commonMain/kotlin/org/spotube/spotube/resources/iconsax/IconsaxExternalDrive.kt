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

val Iconsax.IconsaxExternalDrive: ImageVector
    get() {
        if (_IconsaxExternalDrive != null) {
            return _IconsaxExternalDrive!!
        }
        _IconsaxExternalDrive = ImageVector.Builder(
            name = "IconsaxExternalDrive",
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
                moveTo(21f, 6f)
                verticalLineToRelative(7.25f)
                arcToRelative(1f, 1f, 0f, false, true, -1f, 1f)
                horizontalLineTo(5f)
                arcToRelative(1f, 1f, 0f, false, true, -1f, -1f)
                verticalLineTo(6f)
                curveToRelative(0f, -2.21f, 1.79f, -4f, 4f, -4f)
                horizontalLineToRelative(9f)
                curveToRelative(2.21f, 0f, 4f, 1.79f, 4f, 4f)
                close()
            }
            path(fill = SolidColor(Color.White)) {
                moveTo(8f, 12.75f)
                horizontalLineTo(7f)
                curveToRelative(-0.41f, 0f, -0.75f, -0.34f, -0.75f, -0.75f)
                reflectiveCurveToRelative(0.34f, -0.75f, 0.75f, -0.75f)
                horizontalLineToRelative(1f)
                curveToRelative(0.41f, 0f, 0.75f, 0.34f, 0.75f, 0.75f)
                reflectiveCurveToRelative(-0.34f, 0.75f, -0.75f, 0.75f)
                close()
                moveTo(8f, 10.25f)
                horizontalLineTo(7f)
                curveToRelative(-0.41f, 0f, -0.75f, -0.34f, -0.75f, -0.75f)
                reflectiveCurveToRelative(0.34f, -0.75f, 0.75f, -0.75f)
                horizontalLineToRelative(1f)
                curveToRelative(0.41f, 0f, 0.75f, 0.34f, 0.75f, 0.75f)
                reflectiveCurveToRelative(-0.34f, 0.75f, -0.75f, 0.75f)
                close()
                moveTo(8f, 7.75f)
                horizontalLineTo(7f)
                curveToRelative(-0.41f, 0f, -0.75f, -0.34f, -0.75f, -0.75f)
                reflectiveCurveToRelative(0.34f, -0.75f, 0.75f, -0.75f)
                horizontalLineToRelative(1f)
                curveToRelative(0.41f, 0f, 0.75f, 0.34f, 0.75f, 0.75f)
                reflectiveCurveToRelative(-0.34f, 0.75f, -0.75f, 0.75f)
                close()
                moveTo(5f, 15.75f)
                arcToRelative(1f, 1f, 0f, false, false, -1f, 1f)
                verticalLineTo(18f)
                curveToRelative(0f, 2.21f, 1.79f, 4f, 4f, 4f)
                horizontalLineToRelative(9f)
                curveToRelative(2.21f, 0f, 4f, -1.79f, 4f, -4f)
                verticalLineToRelative(-1.25f)
                arcToRelative(1f, 1f, 0f, false, false, -1f, -1f)
                horizontalLineTo(5f)
                close()
                moveToRelative(12.71f, 3.71f)
                curveToRelative(-0.19f, 0.18f, -0.45f, 0.29f, -0.71f, 0.29f)
                curveToRelative(-0.26f, 0f, -0.52f, -0.11f, -0.71f, -0.29f)
                curveToRelative(-0.18f, -0.19f, -0.29f, -0.45f, -0.29f, -0.71f)
                curveToRelative(0f, -0.26f, 0.11f, -0.52f, 0.29f, -0.71f)
                curveToRelative(0.37f, -0.37f, 1.04f, -0.37f, 1.42f, 0f)
                curveToRelative(0.18f, 0.19f, 0.29f, 0.45f, 0.29f, 0.71f)
                curveToRelative(0f, 0.26f, -0.11f, 0.52f, -0.29f, 0.71f)
                close()
            }
        }.build()

        return _IconsaxExternalDrive!!
    }

@Suppress("ObjectPropertyName")
private var _IconsaxExternalDrive: ImageVector? = null
