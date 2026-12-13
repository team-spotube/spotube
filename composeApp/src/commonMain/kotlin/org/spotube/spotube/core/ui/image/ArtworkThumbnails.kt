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

package org.spotube.spotube.core.ui.image

import coil3.map.Mapper
import coil3.request.Options
import coil3.size.Scale
import coil3.size.Size
import coil3.size.pxOrElse
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.Thumbnail
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack

/** Let Coil choose a provider URL once it knows the artwork's actual pixel constraints. */
internal data class ArtworkThumbnails(val values: List<Thumbnail>)

internal fun List<Thumbnail>?.asArtworkModel(): Any? = when (this?.size) {
    null, 0 -> null
    1 -> first().url.takeIf { it.isNotBlank() }
    else -> ArtworkThumbnails(this)
}

internal fun MetadataTrack.artworkModel(): Any? =
    album?.thumbnails.asArtworkModel() ?: thumbnails.asArtworkModel()

internal object ArtworkThumbnailMapper : Mapper<ArtworkThumbnails, String> {
    override fun map(data: ArtworkThumbnails, options: Options): String? =
        selectArtworkUrl(data.values, options.size, options.scale)
}

internal fun selectArtworkUrl(thumbnails: List<Thumbnail>, size: Size, scale: Scale): String? {
    val width = size.width.pxOrElse { 0 }
    val height = size.height.pxOrElse { 0 }
    val first = thumbnails.firstOrNull { it.url.isNotBlank() }
    if (width == 0 && height == 0) return first?.url

    var sufficient: Thumbnail? = null
    var smallestArea = Long.MAX_VALUE
    var largestFallback: Thumbnail? = null
    var bestCoverage = 0.0
    for (thumbnail in thumbnails) {
        if (thumbnail.width <= 0 || thumbnail.height <= 0 || thumbnail.url.isBlank()) continue
        val coverage = when {
            width == 0 -> thumbnail.height.toDouble() / height
            height == 0 -> thumbnail.width.toDouble() / width
            scale == Scale.FILL -> minOf(thumbnail.width.toDouble() / width, thumbnail.height.toDouble() / height)
            else -> maxOf(thumbnail.width.toDouble() / width, thumbnail.height.toDouble() / height)
        }
        val area = thumbnail.width.toLong() * thumbnail.height
        if (coverage >= 1.0 && area < smallestArea) {
            sufficient = thumbnail
            smallestArea = area
        } else if (coverage < 1.0 && coverage > bestCoverage) {
            largestFallback = thumbnail
            bestCoverage = coverage
        }
    }
    return (sufficient ?: largestFallback ?: first)?.url
}
