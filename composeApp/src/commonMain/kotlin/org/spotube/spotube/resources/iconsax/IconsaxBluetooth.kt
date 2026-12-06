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

val Iconsax.IconsaxBluetooth: ImageVector
    get() {
        if (_IconsaxBluetooth != null) {
            return _IconsaxBluetooth!!
        }
        _IconsaxBluetooth = ImageVector.Builder(
            name = "IconsaxBluetooth",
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
                moveTo(16.19f, 2f)
                horizontalLineTo(7.82f)
                curveTo(4.18f, 2f, 2.01f, 4.17f, 2.01f, 7.81f)
                verticalLineToRelative(8.37f)
                curveToRelative(0f, 3.64f, 2.17f, 5.81f, 5.81f, 5.81f)
                horizontalLineToRelative(8.37f)
                curveToRelative(3.64f, 0f, 5.81f, -2.17f, 5.81f, -5.81f)
                verticalLineTo(7.81f)
                curveTo(22f, 4.17f, 19.83f, 2f, 16.19f, 2f)
                close()
            }
            path(fill = SolidColor(Color.White)) {
                moveTo(12.71f, 19.03f)
                curveToRelative(-0.23f, 0f, -0.41f, -0.06f, -0.51f, -0.11f)
                curveToRelative(-0.23f, -0.11f, -0.77f, -0.47f, -0.77f, -1.45f)
                verticalLineToRelative(-3.42f)
                lineToRelative(-2.92f, 2.68f)
                curveToRelative(-0.3f, 0.28f, -0.78f, 0.26f, -1.06f, -0.05f)
                arcToRelative(0.746f, 0.746f, 0f, false, true, 0.05f, -1.06f)
                lineToRelative(3.93f, -3.6f)
                verticalLineToRelative(-0.08f)
                lineTo(7.5f, 8.38f)
                arcToRelative(0.746f, 0.746f, 0f, false, true, -0.05f, -1.06f)
                curveToRelative(0.28f, -0.3f, 0.76f, -0.33f, 1.06f, -0.05f)
                lineToRelative(2.92f, 2.68f)
                verticalLineTo(6.53f)
                curveToRelative(0f, -0.98f, 0.54f, -1.34f, 0.77f, -1.45f)
                curveToRelative(0.23f, -0.11f, 0.85f, -0.29f, 1.6f, 0.34f)
                lineToRelative(2.42f, 2.02f)
                curveToRelative(0.33f, 0.27f, 0.52f, 0.67f, 0.53f, 1.08f)
                curveToRelative(0.01f, 0.41f, -0.16f, 0.81f, -0.48f, 1.1f)
                lineToRelative(-2.61f, 2.39f)
                lineToRelative(2.61f, 2.39f)
                curveToRelative(0.31f, 0.29f, 0.49f, 0.69f, 0.48f, 1.1f)
                curveToRelative(-0.01f, 0.41f, -0.2f, 0.8f, -0.53f, 1.08f)
                lineTo(13.8f, 18.6f)
                curveToRelative(-0.42f, 0.34f, -0.8f, 0.43f, -1.09f, 0.43f)
                close()
                moveToRelative(0.22f, -5.73f)
                verticalLineToRelative(4.06f)
                lineToRelative(2.33f, -1.95f)
                lineToRelative(-2.33f, -2.11f)
                close()
                moveToRelative(0f, -6.66f)
                verticalLineToRelative(4f)
                lineToRelative(2.33f, -2.14f)
                lineToRelative(-2.33f, -1.86f)
                close()
            }
        }.build()

        return _IconsaxBluetooth!!
    }

@Suppress("ObjectPropertyName")
private var _IconsaxBluetooth: ImageVector? = null
