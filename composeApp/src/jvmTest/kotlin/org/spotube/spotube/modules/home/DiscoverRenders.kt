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

package org.spotube.spotube.modules.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import org.jetbrains.skia.Image
import org.spotube.plugin_interfaces.plugin_apis.metadata.album.MetadataAlbum
import org.spotube.plugin_interfaces.plugin_apis.metadata.album.MetadataAlbumType
import org.spotube.plugin_interfaces.plugin_apis.metadata.artist.MetadataArtist
import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseGenre
import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseItem
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.Thumbnail
import org.spotube.plugin_interfaces.plugin_apis.metadata.playlist.MetadataPlaylist
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.plugin_interfaces.plugin_apis.metadata.user.MetadataUser
import org.spotube.spotube.core.ui.component.cards.AvatarCard
import org.spotube.spotube.core.ui.component.cards.PlayableCard
import org.spotube.spotube.core.ui.image.artworkModel
import org.spotube.spotube.core.ui.image.asArtworkModel
import org.spotube.spotube.core.ui.misc.MeasuredPage
import org.spotube.spotube.core.ui.theming.SpotubeTheme
import org.spotube.spotube.core.ui.theming.appBackground
import org.spotube.spotube.core.ui.theming.engine.BuiltInThemes
import org.spotube.spotube.core.ui.theming.engine.PrecompiledTheme
import org.spotube.spotube.modules.settings.Theme
import org.spotube.spotube.modules.settings.UserSettings
import java.awt.BasicStroke
import java.awt.Color
import java.awt.GradientPaint
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.random.Random
import kotlin.test.assertNotNull

/** Realistic data with drawn covers, and a way to render a screen in the stock and the flat theme. */
object DiscoverRenders {
    enum class Size(
        val width: Int,
        val height: Int,
    ) {
        Phone(390, 844),
        Desktop(1440, 900),
    }

    private val artDir = File("build/tmp/redesign-art").apply { mkdirs() }

    /** A `file:` link to a cover that is always the same for [seed]. */
    fun art(seed: Int): String {
        val file = File(artDir, "$seed.png")
        if (!file.exists()) {
            val random = Random(seed)
            val image = BufferedImage(320, 320, BufferedImage.TYPE_INT_RGB)
            val g = image.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val hue = random.nextFloat()

            fun shade(
                shift: Float,
                s: Float,
                b: Float,
            ) = Color.getHSBColor((hue + shift) % 1f, s, b)
            g.paint = GradientPaint(0f, 0f, shade(0f, 0.75f, 0.85f), 320f, 320f, shade(0.12f, 0.8f, 0.35f))
            g.fillRect(0, 0, 320, 320)
            repeat(4) {
                g.color = shade(random.nextFloat() * 0.5f, 0.6f, 0.95f).let { Color(it.red, it.green, it.blue, 120) }
                val r = random.nextInt(60, 200)
                val x = random.nextInt(-40, 280)
                val y = random.nextInt(-40, 280)
                if (it % 2 == 0) {
                    g.fillOval(x, y, r, r)
                } else {
                    g.stroke = BasicStroke(random.nextInt(6, 22).toFloat())
                    g.drawOval(x, y, r, r)
                }
            }
            g.dispose()
            ImageIO.write(image, "png", file)
        }
        return file.toURI().toString()
    }

    private fun thumbs(seed: Int) = listOf(Thumbnail(art(seed), 320, 320))

    fun artist(
        seed: Int,
        name: String,
    ) = MetadataArtist.Basic("artist$seed", name, thumbs(seed), null)

    fun album(
        seed: Int,
        title: String,
        artist: String,
    ) = MetadataAlbum.Basic("album$seed", title, null, thumbs(seed), MetadataAlbumType.Album, listOf(artist(seed + 500, artist)), null)

    fun playlist(
        seed: Int,
        title: String,
        about: String? = null,
    ) = MetadataPlaylist("playlist$seed", title, about, thumbs(seed), 50, null, MetadataUser("u", "spotube", "Spotube", emptyList(), null))

    fun track(
        seed: Int,
        title: String,
        artist: String,
    ) = MetadataTrack("track$seed", title, 214_000, 1, 1, listOf(artist(seed + 500, artist)), null, thumbs(seed), false, 50, null, null)

    val genres =
        listOf("For you", "Pop", "Hip-hop", "Electronic", "Indie", "Rock", "Jazz", "Focus", "Workout", "Classical")
            .map { MetadataBrowseGenre(it, it) }

    /** The real cards need the player behind them; these look the same. */
    @Composable
    fun Card(
        item: MetadataBrowseItem,
        modifier: Modifier,
    ) = when (item) {
        is MetadataBrowseItem.Artist -> {
            AvatarCard(item.data.name, "Artist", modifier = modifier, imageModel = item.data.thumbnails.asArtworkModel())
        }

        is MetadataBrowseItem.User -> {
            AvatarCard(item.title, "User", modifier = modifier, imageModel = item.data.thumbnails.asArtworkModel())
        }

        is MetadataBrowseItem.Album -> {
            PlayableCard(
                item.title,
                item.data.artists.joinToString { it.name },
                modifier = modifier,
                imageModel = item.data.thumbnails.asArtworkModel(),
                onClick = {},
                onPlay = {},
                onAddToQueue = {},
            )
        }

        is MetadataBrowseItem.Playlist -> {
            PlayableCard(
                item.title,
                item.data.description,
                modifier = modifier,
                imageModel = item.data.thumbnails.asArtworkModel(),
                onClick = {},
                onPlay = {},
                onAddToQueue = {},
            )
        }

        is MetadataBrowseItem.Track -> {
            PlayableCard(
                item.title,
                item.data.artists.joinToString { it.name },
                modifier = modifier,
                imageModel = item.data.artworkModel(),
                onPlay = {},
                onAddToQueue = {},
            )
        }
    }

    /** A page left with 500 dp by a docked panel, in a window that is still wide. */
    fun renderBesidePanel(
        area: String,
        name: String,
        content: @Composable () -> Unit,
    ) = render(area, "$name-beside-panel", 1100, 720, quick = true) {
        Box(Modifier.width(500.dp).fillMaxHeight()) { MeasuredPage(content = content) }
    }

    /** Every combination of stock/Modern and light/dark, or only stock light and Modern dark with [quick]. */
    fun render(
        area: String,
        name: String,
        size: Size,
        quick: Boolean = false,
        hoverAt: Offset? = null,
        content: @Composable () -> Unit,
    ) = render(area, "$name-${size.name.lowercase()}", size.width, size.height, quick, hoverAt, content)

    @OptIn(ExperimentalComposeUiApi::class)
    fun render(
        area: String,
        name: String,
        width: Int,
        height: Int,
        quick: Boolean = false,
        hoverAt: Offset? = null,
        content: @Composable () -> Unit,
    ) {
        val out = File("build/redesign/$area").apply { mkdirs() }
        val modern = BuiltInThemes.loadModern("build/tmp/theme-gallery-cache")
        for ((themeName, theme) in listOf("stock" to null, "modern" to modern)) {
            for (mode in listOf(Theme.LIGHT, Theme.DARK)) {
                if (quick && (theme == null) != (mode == Theme.LIGHT)) continue
                val settings = UserSettings(theme = mode)
                val compiled = PrecompiledTheme.create(theme, settings.palette)
                ImageComposeScene(width, height) {
                    SpotubeTheme(settings, compiled) {
                        Column(Modifier.fillMaxSize().appBackground()) { content() }
                    }
                }.use { scene ->
                    var time = 0L

                    fun frame(): Image = scene.render(time).also { time += 50_000_000 }
                    // Covers are decoded off the main thread.
                    repeat(20) {
                        frame().close()
                        Thread.sleep(15)
                    }
                    if (hoverAt != null) {
                        scene.sendPointerEvent(PointerEventType.Move, hoverAt)
                        repeat(10) { frame().close() }
                    }
                    val file = File(out, "$name-$themeName-${mode.name.lowercase()}.png")
                    file.writeBytes(frame().use { assertNotNull(it.encodeToData()).bytes })
                }
            }
        }
    }
}
