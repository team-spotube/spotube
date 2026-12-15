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

val Iconsax.IconsaxAirdrop: ImageVector
    get() {
        if (_IconsaxAirdrop != null) {
            return _IconsaxAirdrop!!
        }
        _IconsaxAirdrop = ImageVector.Builder(
            name = "IconsaxAirdrop",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            path(fill = SolidColor(Color.White)) {
                moveTo(14.13f, 11.339f)
                arcToRelative(2.206f, 2.206f, 0f, false, false, -2.68f, -2.68f)
                curveToRelative(-0.77f, 0.19f, -1.4f, 0.82f, -1.59f, 1.59f)
                arcToRelative(2.206f, 2.206f, 0f, false, false, 2.68f, 2.68f)
                curveToRelative(0.78f, -0.19f, 1.41f, -0.82f, 1.59f, -1.59f)
                close()
            }
            path(
                fill = SolidColor(Color.White),
                fillAlpha = 0.4f,
                strokeAlpha = 0.4f
            ) {
                moveTo(6.02f, 17.97f)
                curveToRelative(-0.18f, 0f, -0.37f, -0.07f, -0.51f, -0.2f)
                arcToRelative(9.545f, 9.545f, 0f, false, true, -3.05f, -6.98f)
                curveToRelative(0f, -5.26f, 4.28f, -9.54f, 9.54f, -9.54f)
                curveToRelative(5.26f, 0f, 9.54f, 4.28f, 9.54f, 9.54f)
                curveToRelative(0f, 2.66f, -1.07f, 5.12f, -3.01f, 6.95f)
                curveToRelative(-0.3f, 0.28f, -0.78f, 0.27f, -1.06f, -0.03f)
                curveToRelative(-0.28f, -0.3f, -0.27f, -0.78f, 0.03f, -1.06f)
                arcToRelative(7.938f, 7.938f, 0f, false, false, 2.54f, -5.85f)
                curveToRelative(0f, -4.43f, -3.61f, -8.04f, -8.04f, -8.04f)
                reflectiveCurveTo(3.96f, 6.37f, 3.96f, 10.8f)
                curveToRelative(0f, 2.26f, 0.91f, 4.34f, 2.57f, 5.88f)
                curveToRelative(0.3f, 0.28f, 0.32f, 0.76f, 0.04f, 1.06f)
                arcToRelative(0.78f, 0.78f, 0f, false, true, -0.55f, 0.23f)
                close()
            }
            path(
                fill = SolidColor(Color.White),
                fillAlpha = 0.4f,
                strokeAlpha = 0.4f
            ) {
                moveTo(16f, 15.299f)
                arcToRelative(0.746f, 0.746f, 0f, false, true, -0.54f, -1.26f)
                curveToRelative(0.83f, -0.88f, 1.29f, -2.04f, 1.29f, -3.24f)
                curveToRelative(0f, -2.62f, -2.13f, -4.74f, -4.74f, -4.74f)
                arcToRelative(4.75f, 4.75f, 0f, false, false, -4.74f, 4.74f)
                curveToRelative(0f, 1.21f, 0.46f, 2.36f, 1.29f, 3.24f)
                curveToRelative(0.28f, 0.3f, 0.27f, 0.78f, -0.03f, 1.06f)
                curveToRelative(-0.3f, 0.29f, -0.78f, 0.27f, -1.06f, -0.03f)
                arcToRelative(6.229f, 6.229f, 0f, false, true, -1.7f, -4.27f)
                curveToRelative(0f, -3.44f, 2.8f, -6.24f, 6.24f, -6.24f)
                curveToRelative(3.44f, 0f, 6.24f, 2.8f, 6.24f, 6.24f)
                curveToRelative(0f, 1.59f, -0.6f, 3.11f, -1.7f, 4.27f)
                arcToRelative(0.78f, 0.78f, 0f, false, true, -0.55f, 0.23f)
                close()
            }
            path(fill = SolidColor(Color.White)) {
                moveToRelative(10.3f, 16.661f)
                lineToRelative(-1.44f, 1.79f)
                curveToRelative(-1.14f, 1.43f, -0.13f, 3.54f, 1.7f, 3.54f)
                horizontalLineToRelative(2.87f)
                curveToRelative(1.83f, 0f, 2.85f, -2.12f, 1.7f, -3.54f)
                lineToRelative(-1.44f, -1.79f)
                curveToRelative(-0.86f, -1.09f, -2.52f, -1.09f, -3.39f, 0f)
                close()
            }
        }.build()

        return _IconsaxAirdrop!!
    }

@Suppress("ObjectPropertyName")
private var _IconsaxAirdrop: ImageVector? = null
