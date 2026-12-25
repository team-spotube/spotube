package org.spotube.spotube.core.ui.image

import coil3.size.Dimension
import coil3.size.Scale
import coil3.size.Size
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.Thumbnail
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ArtworkThumbnailsTest {
    @Test
    fun choosesTheSmallestImageThatCoversTheTargetRegardlessOfProviderOrder() {
        val thumbnails = listOf(
            Thumbnail("large", 640, 640),
            Thumbnail("small", 64, 64),
            Thumbnail("medium", 300, 300)
        )

        assertEquals("small", selectArtworkUrl(thumbnails, Size(48, 48), Scale.FILL))
        assertEquals("medium", selectArtworkUrl(thumbnails, Size(96, 96), Scale.FILL))
        assertEquals("large", selectArtworkUrl(thumbnails, Size(800, 800), Scale.FILL))
    }

    @Test
    fun fillAccountsForBothDimensionsButFitOnlyNeedsTheLimitingDimension() {
        val thumbnails = listOf(Thumbnail("wide", 240, 60), Thumbnail("square", 200, 200))

        assertEquals("square", selectArtworkUrl(thumbnails, Size(160, 100), Scale.FILL))
        assertEquals("wide", selectArtworkUrl(thumbnails, Size(160, 100), Scale.FIT))
        assertEquals("wide", selectArtworkUrl(thumbnails, Size(Dimension(160), Dimension.Undefined), Scale.FIT))
    }

    @Test
    fun supportsPluginsThatDoNotReportDimensions() {
        val thumbnails = listOf(Thumbnail("", 640, 640), Thumbnail("original", 0, 0))

        assertEquals("original", selectArtworkUrl(thumbnails, Size(48, 48), Scale.FILL))
        assertEquals("original", selectArtworkUrl(thumbnails, Size.ORIGINAL, Scale.FIT))
        assertNull(selectArtworkUrl(emptyList(), Size(48, 48), Scale.FILL))
    }
}
