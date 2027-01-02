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

package org.spotube.spotube.modules.shell.nowplaying

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.skia.EncodedImageFormat
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.plugin_interfaces.plugin_apis.lyrics.LyricsLine
import org.spotube.plugin_interfaces.plugin_apis.metadata.album.MetadataAlbum
import org.spotube.plugin_interfaces.plugin_apis.metadata.album.MetadataAlbumType
import org.spotube.plugin_interfaces.plugin_apis.metadata.artist.MetadataArtist
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.audioplayer.LoopState
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.audioplayer.crossfade.QueueNeighbours
import org.spotube.spotube.core.playback.PlayerControls
import org.spotube.spotube.core.ui.image.dominantColor
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.SpotubeTheme
import org.spotube.spotube.core.ui.theming.appBackground
import org.spotube.spotube.core.ui.theming.engine.BuiltInThemes
import org.spotube.spotube.core.ui.theming.engine.LoadedTheme
import org.spotube.spotube.core.ui.theming.engine.PrecompiledTheme
import org.spotube.spotube.modules.lyrics.LyricsClockAnchor
import org.spotube.spotube.modules.lyrics.LyricsUiState
import org.spotube.spotube.modules.lyrics.buildLyricsLines
import org.spotube.spotube.modules.settings.Theme
import org.spotube.spotube.modules.settings.UserSettings
import org.spotube.spotube.modules.shell.ExpandedPlayerContent
import org.spotube.spotube.modules.shell.FloatingPlayerContent
import org.spotube.spotube.modules.shell.PlayerArtist
import org.spotube.spotube.modules.shell.PlayerHeartButtonContent
import org.spotube.spotube.modules.shell.PlayerUiState
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxSpeaker
import java.awt.BasicStroke
import java.awt.GradientPaint
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import java.awt.Color as AwtColor

/** Renders the Now Playing views and the mini player to `build/redesign/now-playing` for review. */
@OptIn(ExperimentalComposeUiApi::class)
class NowPlayingGalleryTest {
    private class Look(
        val name: String,
        val theme: LoadedTheme?,
        val dark: Boolean,
    )

    private val out = File("build/redesign/now-playing").apply { mkdirs() }
    private val modern = BuiltInThemes.loadModern("build/tmp/now-playing-gallery-cache")
    private val looks =
        listOf(
            Look("stock-light", null, false),
            Look("stock-dark", null, true),
            Look("modern-light", modern, false),
            Look("modern-dark", modern, true),
        )

    private val sunset = cover(0xFFB3261E, 0xFFFF9F45, 0xFF2B1B4B)
    private val ocean = cover(0xFF0B486B, 0xFF3BC9B8, 0xFFF4F1BB)
    private val lemon = cover(0xFFFFE94A, 0xFFFFF7B0, 0xFF222222)

    private fun cover(
        from: Long,
        to: Long,
        accent: Long,
    ): Pair<ByteArray, BufferedImage> {
        val size = 640
        val image = BufferedImage(size, size, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.paint = GradientPaint(0f, 0f, AwtColor(from.toInt()), size.toFloat(), size.toFloat(), AwtColor(to.toInt()))
        g.fillRect(0, 0, size, size)
        g.color = AwtColor(accent.toInt())
        g.fillOval(300, 90, 250, 250)
        g.stroke = BasicStroke(14f)
        for (i in 0..5) g.drawArc(-120 + i * 46, 330 + i * 28, 760, 420, 20, 140)
        g.dispose()
        return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray() to image
    }

    private fun BufferedImage.color(): Color? {
        val pixels = IntArray(64 * 64) { getRGB((it % 64) * 10, (it / 64) * 10) }
        return dominantColor(pixels)
    }

    private val album =
        MetadataAlbum.Detailed("2024", listOf("Pop"), 12, "al", "Paper Lanterns", null, emptyList(), MetadataAlbumType.Album, emptyList(), null)

    private fun artist(
        id: String,
        name: String,
    ) = MetadataArtist.Basic(id, name, emptyList(), null)

    private val track =
        MetadataTrack(
            "t1",
            "Midnight on the Coast Road",
            214_000,
            3,
            1,
            listOf(artist("a", "Lena Marlowe"), artist("b", "The Night Ferry")),
            album,
            null,
            false,
            40,
            null,
            "https://example.org/t1",
        )

    private fun player(
        cover: Pair<ByteArray, BufferedImage>?,
        title: String = track.title,
        shuffling: Boolean = true,
        loop: LoopState = LoopState.NONE,
        state: PlayerState = PlayerState.PLAYING,
    ): PlayerUiState {
        val entry = QueueEntry.LocalTrack(title, listOf("Lena Marlowe"), 214_000, album.title, cover?.first, "file:///$title")
        return PlayerUiState(
            queue = listOf(entry),
            currentQueueEntry = entry,
            title = title,
            artists = "Lena Marlowe, The Night Ferry",
            artistList = listOf(PlayerArtist("a", "Lena Marlowe"), PlayerArtist("b", "The Night Ferry")),
            album = album.title,
            position = 78.seconds,
            bufferingPosition = 140.seconds,
            actualDuration = 214.seconds,
            playerState = state,
            loopState = loop,
            isShuffling = shuffling,
            volume = 0.6f,
        )
    }

    private val lines =
        buildLyricsLines(
            listOf(
                "The harbour lights are folding in",
                "We drove until the radio died",
                "And every window held the sea",
                "Midnight on the coast road",
                "You were singing out of time",
                "I kept the engine running slow",
            ).mapIndexed { i, text -> LyricsLine(time = 66_000L + i * 5_000, text = text, endTime = 70_500L + i * 5_000) },
            trackDurationMs = 214_000,
        )
    private val lyrics = LyricsUiState(lines = lines, hasLyrics = true, focusIndex = 2, activeIndices = setOf(2))
    private val clock = MutableStateFlow(LyricsClockAnchor(positionMs = 78_000))
    private val controls = PlayerControls(hasTrack = true, track = track, canControlQueue = true, canOpenAlbum = true)

    private fun render(
        name: String,
        look: Look,
        width: Int,
        height: Int,
        scale: Float = 1f,
        content: @Composable () -> Unit,
    ) {
        val file = File(out, "$name-${look.name}.png")
        ImageComposeScene((width * scale).toInt(), (height * scale).toInt(), Density(scale)) {
            val settings = UserSettings(theme = if (look.dark) Theme.DARK else Theme.LIGHT)
            SpotubeTheme(settings, PrecompiledTheme.create(look.theme, settings.palette, emptyMap()), content = content)
        }.use { scene ->
            // Covers decode on another thread; give them real time while the animations run on virtual time.
            repeat(60) {
                scene.render(it * 32_000_000L).close()
                Thread.sleep(4)
            }
            file.writeBytes(scene.render(2_500_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes)
        }
        assertTrue(file.length() > 0)
    }

    private fun between(
        previous: PlayerUiState,
        current: PlayerUiState,
        next: PlayerUiState,
    ) = current.copy(neighbours = QueueNeighbours(previous.currentQueueEntry, next.currentQueueEntry))

    /** Both players halfway through a swipe, each way. */
    @Test
    fun midSwipe() {
        val player = between(player(ocean, "Harbour Lights"), player(sunset), player(lemon, "A much longer title that certainly does not fit here"))
        for ((name, dx) in listOf("next" to -170f, "previous" to 170f)) {
            for ((screen, at) in listOf("mini" to Offset(160f, 40f), "phone" to Offset(195f, 320f))) {
                ImageComposeScene(390, if (screen == "mini") 120 else 844, Density(1f)) {
                    SpotubeTheme(UserSettings(theme = Theme.LIGHT)) {
                        if (screen == "mini") {
                            FloatingPlayerContent(player, {}, { PlayerHeartButtonContent(true, false) {} }, artworkColor = sunset.second.color())
                        } else {
                            Phone(player, sunset.second.color())
                        }
                    }
                }.use { scene ->
                    var time = 0L

                    fun frame() {
                        scene.render(time * 1_000_000L).close()
                        time += 16
                        Thread.sleep(4)
                    }
                    repeat(60) { frame() }
                    scene.sendPointerEvent(PointerEventType.Press, at, type = PointerType.Touch, timeMillis = time)
                    for (i in 1..20) {
                        scene.sendPointerEvent(PointerEventType.Move, at + Offset(dx * i / 20, 0f), type = PointerType.Touch, timeMillis = time)
                        frame()
                    }
                    File(out, "swipe-$screen-$name.png")
                        .writeBytes(scene.render(time * 1_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes)
                }
            }
        }
    }

    @Composable
    private fun Phone(
        player: PlayerUiState,
        color: Color?,
        lyrics: LyricsUiState = this.lyrics,
        controls: PlayerControls = this.controls,
        source: PlayingFrom? = PlayingFrom.Album(album.title),
        liked: Boolean = true,
        menuOpen: Boolean = false,
    ) {
        ExpandedPlayerContent(
            player = player,
            uiState = NowPlayingUiState(controls, source),
            lyrics = lyrics,
            lyricsClock = clock,
            canvasUrl = null,
            artworkColor = color,
            onEvent = {},
            onArtist = {},
            onCollapse = {},
            onLyrics = {},
            onQueue = {},
            heart = { if (controls.track != null) PlayerHeartButtonContent(liked, false) {} },
            timeline = {
                PlayerTimelineContent(
                    PlayerTimeline(player.position, player.bufferingPosition, player.seekDuration, player.displayDuration),
                    controls.canControlQueue,
                ) {}
            },
            audioOutput = {
                MillenniumIconButton(onClick = {}, style = MillenniumIconButtonStyle.Quiet) { AppIcon(Iconsax.IconsaxSpeaker) }
            },
            options = {
                NowPlayingOptionsButton(menuOpen, {}, player, nowPlayingMenuItems(nowPlayingOptions(controls), null, 754_000) {})
            },
        )
    }

    @Test
    fun optionsMenu() {
        for (look in looks) render("menu-390x844", look, 390, 844) { Phone(player(sunset), sunset.second.color(), menuOpen = true) }
        render("menu-900x700", looks[0], 900, 700) { Phone(player(sunset), sunset.second.color(), menuOpen = true) }
    }

    @Test
    fun phone() {
        for (look in looks) {
            render("phone-390x844", look, 390, 844, 2f) { Phone(player(sunset), sunset.second.color()) }
            render("phone-360x640", look, 360, 640, 2f) { Phone(player(ocean, loop = LoopState.ONE, shuffling = false), ocean.second.color(), liked = false) }
            render("landscape-844x390", look, 844, 390) { Phone(player(ocean), ocean.second.color()) }
        }
        val light = looks[0]
        val dark = looks[1]
        render("landscape-640x360", light, 640, 360) { Phone(player(sunset), sunset.second.color()) }
        render("tablet-768x1024", light, 768, 1024) { Phone(player(lemon), lemon.second.color()) }
        render("tablet-800x600", dark, 800, 600) { Phone(player(lemon), lemon.second.color()) }
        for (look in listOf(light, dark)) {
            render("phone-bright-cover", look, 390, 844) { Phone(player(lemon), lemon.second.color(), lyrics = LyricsUiState()) }
            render("phone-local-no-cover", look, 390, 844) {
                Phone(
                    player(null, "Voice memo 14 (final take, remastered for the third time)"),
                    null,
                    LyricsUiState(),
                    PlayerControls(hasTrack = true, canControlQueue = false),
                    null,
                )
            }
        }
    }

    @Test
    fun miniPlayer() {
        for (look in looks) {
            render("mini", look, 390, 420, 2f) {
                Column(Modifier.fillMaxSize().appBackground().padding(vertical = 12.dp), Arrangement.spacedBy(12.dp)) {
                    FloatingPlayerContent(player(sunset), {}, { PlayerHeartButtonContent(true, false) {} }, artworkColor = sunset.second.color())
                    FloatingPlayerContent(player(ocean, state = PlayerState.PAUSED), {}, { PlayerHeartButtonContent(false, false) {} }, artworkColor = ocean.second.color())
                    FloatingPlayerContent(player(lemon, "A much longer title that certainly does not fit here"), {}, {}, artworkColor = lemon.second.color())
                    FloatingPlayerContent(PlayerUiState(), {}, {})
                }
            }
        }
    }
}
