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

val Iconsax.IconsaxMonitor: ImageVector
    get() {
        if (_IconsaxMonitor != null) {
            return _IconsaxMonitor!!
        }
        _IconsaxMonitor = ImageVector.Builder(
            name = "IconsaxMonitor",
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
                moveTo(21.97f, 6.41f)
                verticalLineToRelative(6.5f)
                horizontalLineTo(2f)
                verticalLineToRelative(-6.5f)
                curveTo(2f, 3.98f, 3.98f, 2f, 6.41f, 2f)
                horizontalLineToRelative(11.15f)
                curveToRelative(2.43f, 0f, 4.41f, 1.98f, 4.41f, 4.41f)
                close()
            }
            path(fill = SolidColor(Color.White)) {
                moveTo(2f, 12.922f)
                verticalLineToRelative(0.2f)
                arcToRelative(4.41f, 4.41f, 0f, false, false, 4.41f, 4.41f)
                horizontalLineToRelative(3.84f)
                curveToRelative(0.55f, 0f, 1f, 0.45f, 1f, 1f)
                verticalLineToRelative(0.97f)
                curveToRelative(0f, 0.55f, -0.45f, 1f, -1f, 1f)
                horizontalLineTo(7.83f)
                arcToRelative(0.749f, 0.749f, 0f, true, false, 0f, 1.5f)
                horizontalLineToRelative(8.35f)
                curveToRelative(0.41f, 0f, 0.75f, -0.34f, 0.75f, -0.75f)
                reflectiveCurveToRelative(-0.34f, -0.75f, -0.75f, -0.75f)
                horizontalLineToRelative(-2.42f)
                curveToRelative(-0.55f, 0f, -1f, -0.45f, -1f, -1f)
                verticalLineToRelative(-0.97f)
                curveToRelative(0f, -0.55f, 0.45f, -1f, 1f, -1f)
                horizontalLineToRelative(3.81f)
                arcToRelative(4.41f, 4.41f, 0f, false, false, 4.41f, -4.41f)
                verticalLineToRelative(-0.2f)
                horizontalLineTo(2f)
                close()
            }
        }.build()

        return _IconsaxMonitor!!
    }

@Suppress("ObjectPropertyName")
private var _IconsaxMonitor: ImageVector? = null
