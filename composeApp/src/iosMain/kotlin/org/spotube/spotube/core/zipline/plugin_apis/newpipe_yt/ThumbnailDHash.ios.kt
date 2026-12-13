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

package org.spotube.spotube.core.zipline.plugin_apis.newpipe_yt

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGColorSpaceCreateDeviceGray
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextDrawImage
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageCreateWithImageInRect
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageGetWidth
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSData
import platform.Foundation.create
import platform.UIKit.UIImage

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal actual fun decodeThumbnailGrayscale9x8(bytes: ByteArray): IntArray? = runCatching {
    if (bytes.isEmpty()) return null
    val data = bytes.usePinned { pinned ->
        NSData.create(bytes = pinned.addressOf(0), length = bytes.size.toULong())
    }
    val cgImage = UIImage(data = data)?.CGImage ?: return null
    val imgWidth = CGImageGetWidth(cgImage).toInt()
    val imgHeight = CGImageGetHeight(cgImage).toInt()
    if (imgWidth <= 0 || imgHeight <= 0) return null

    // Center-square crop so 16:9 letterboxed YouTube Topic thumbnails align with 1:1 album covers.
    val side = minOf(imgWidth, imgHeight)
    val startX = (imgWidth - side) / 2.0
    val startY = (imgHeight - side) / 2.0
    val cropped = CGImageCreateWithImageInRect(
        cgImage,
        CGRectMake(startX, startY, side.toDouble(), side.toDouble())
    ) ?: return null

    val colorSpace = CGColorSpaceCreateDeviceGray() ?: run {
        CGImageRelease(cropped)
        return null
    }

    val w = ThumbnailDHash.GRID_WIDTH
    val h = ThumbnailDHash.GRID_HEIGHT
    val pixels = ByteArray(ThumbnailDHash.GRID_SIZE)
    try {
        val drew = pixels.usePinned { pinned ->
            val context = CGBitmapContextCreate(
                data = pinned.addressOf(0),
                width = w.toULong(),
                height = h.toULong(),
                bitsPerComponent = 8u,
                bytesPerRow = w.toULong(),
                space = colorSpace,
                bitmapInfo = CGImageAlphaInfo.kCGImageAlphaNone.value
            ) ?: return@usePinned false
            try {
                CGContextDrawImage(
                    context,
                    CGRectMake(0.0, 0.0, w.toDouble(), h.toDouble()),
                    cropped
                )
                true
            } finally {
                CGContextRelease(context)
            }
        }
        if (!drew) return null
        IntArray(ThumbnailDHash.GRID_SIZE) { i -> pixels[i].toInt() and 0xFF }
    } finally {
        CGColorSpaceRelease(colorSpace)
        CGImageRelease(cropped)
    }
}.getOrNull()
