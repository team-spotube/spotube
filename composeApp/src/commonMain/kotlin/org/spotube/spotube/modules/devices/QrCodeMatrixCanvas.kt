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

package org.spotube.spotube.modules.devices

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.spotube.millennium.theme.MillenniumTheme
import org.spotube.spotube.core.ui.theming.AppTheme
import qrcode.QRCode
import qrcode.raw.ErrorCorrectionLevel
import kotlin.math.ceil

/**
 * Pure Compose Canvas QR code renderer backed by `qrcode-kotlin`'s boolean matrix
 * (zero `java.awt.BufferedImage`, safe for headless Linux and GraalVM native images).
 *
 * Deliberately renders a high-contrast quiet zone (`Color.White` background + `Color.Black`
 * modules framed by `MillenniumTheme.colors.border`) ONLY on the QR area so phone cameras
 * scan reliably in both Light and Dark themes.
 */
@Composable
fun QrCodeMatrixCanvas(
    data: String,
    modifier: Modifier = Modifier,
    size: Dp = 200.dp,
    quietZoneModules: Int = 2,
) {
    val matrix = remember(data) {
        if (data.isBlank()) {
            null
        } else {
            runCatching {
                QRCode.ofSquares()
                    .withErrorCorrectionLevel(ErrorCorrectionLevel.MEDIUM)
                    .build(data)
                    .rawData
            }.getOrNull()
        }
    }

    Box(
        modifier = modifier
            .size(size)
            .clip(AppTheme.shapes.medium)
            .background(Color.White)
            .border(1.dp, MillenniumTheme.colors.border, AppTheme.shapes.medium)
            .padding(8.dp)
    ) {
        if (matrix != null && matrix.isNotEmpty()) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val rows = matrix.size
                val cols = matrix[0].size
                val totalModulesX = cols + quietZoneModules * 2
                val totalModulesY = rows + quietZoneModules * 2
                val moduleW = this.size.width / totalModulesX
                val moduleH = this.size.height / totalModulesY
                val drawW = ceil(moduleW)
                val drawH = ceil(moduleH)

                for (r in 0 until rows) {
                    val row = matrix[r]
                    for (c in 0 until row.size) {
                        if (row[c].dark) {
                            drawRect(
                                color = Color.Black,
                                topLeft = Offset(
                                    x = (c + quietZoneModules) * moduleW,
                                    y = (r + quietZoneModules) * moduleH,
                                ),
                                size = Size(drawW, drawH),
                            )
                        }
                    }
                }
            }
        }
    }
}
