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

/**
 * 64-bit perceptual difference hash (dHash) for language-agnostic album-cover comparison.
 *
 * YouTube Music `- Topic` uploads almost always share the exact same square album artwork as
 * Spotify/Apple Music/Deezer, even when the track title is translated or romanized into a
 * completely different language. Cropping to the center square before downsampling handles
 * YouTube's 16:9 letterboxed thumbnails cleanly.
 */
internal object ThumbnailDHash {
    const val GRID_WIDTH = 9
    const val GRID_HEIGHT = 8
    const val GRID_SIZE = GRID_WIDTH * GRID_HEIGHT

    /** Maximum Hamming distance (out of 64 bits) considered a visual album-cover match. */
    const val MATCH_MAX_HAMMING = 10

    /**
     * Computes a 64-bit dHash from a 9×8 row-major grayscale luminance array (values 0..255).
     * Each bit records whether `pixel[x] > pixel[x + 1]`.
     */
    fun compute(grayscale9x8: IntArray): Long {
        require(grayscale9x8.size == GRID_SIZE) {
            "Expected $GRID_SIZE grayscale samples (9x8), got ${grayscale9x8.size}"
        }
        var hash = 0L
        var bit = 0
        for (y in 0 until GRID_HEIGHT) {
            val rowOffset = y * GRID_WIDTH
            for (x in 0 until GRID_WIDTH - 1) {
                if (grayscale9x8[rowOffset + x] > grayscale9x8[rowOffset + x + 1]) {
                    hash = hash or (1L shl bit)
                }
                bit++
            }
        }
        return hash
    }

    fun hammingDistance(a: Long, b: Long): Int = (a xor b).countOneBits()

    fun isMatch(a: Long, b: Long, maxDistance: Int = MATCH_MAX_HAMMING): Boolean =
        hammingDistance(a, b) <= maxDistance

    /**
     * Downsamples an arbitrary ARGB pixel buffer to a 9×8 grayscale grid after cropping to
     * its center square (so 16:9 letterboxed YouTube thumbnails align with 1:1 album covers).
     */
    fun centerSquareGrayscale9x8(
        width: Int,
        height: Int,
        argbAt: (x: Int, y: Int) -> Int
    ): IntArray? {
        if (width <= 0 || height <= 0) return null
        val side = minOf(width, height)
        val startX = (width - side) / 2
        val startY = (height - side) / 2
        val grid = IntArray(GRID_SIZE)
        for (gy in 0 until GRID_HEIGHT) {
            val y0 = startY + (gy * side) / GRID_HEIGHT
            val y1 = (startY + ((gy + 1) * side) / GRID_HEIGHT).coerceAtLeast(y0 + 1).coerceAtMost(startY + side)
            for (gx in 0 until GRID_WIDTH) {
                val x0 = startX + (gx * side) / GRID_WIDTH
                val x1 = (startX + ((gx + 1) * side) / GRID_WIDTH).coerceAtLeast(x0 + 1).coerceAtMost(startX + side)
                var sum = 0L
                var count = 0
                for (y in y0 until y1) {
                    for (x in x0 until x1) {
                        val argb = argbAt(x, y)
                        val r = (argb ushr 16) and 0xFF
                        val g = (argb ushr 8) and 0xFF
                        val b = argb and 0xFF
                        // Standard Rec. 601 luminance
                        sum += (r * 299 + g * 587 + b * 114) / 1000
                        count++
                    }
                }
                grid[gy * GRID_WIDTH + gx] = if (count > 0) (sum / count).toInt() else 0
            }
        }
        return grid
    }
}

/** Decodes an image byte array (JPEG/PNG/WebP) into a center-cropped 9×8 grayscale grid, or null if unsupported. */
internal expect fun decodeThumbnailGrayscale9x8(bytes: ByteArray): IntArray?
