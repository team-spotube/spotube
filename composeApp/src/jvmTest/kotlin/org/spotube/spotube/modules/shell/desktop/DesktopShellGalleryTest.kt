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

package org.spotube.spotube.modules.shell.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.composeunstyled.Text
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.cancel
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
import org.spotube.spotube.core.library.CollectionKind
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.core.playback.CollectionPlaybackState
import org.spotube.spotube.core.playback.PlayerControls
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.core.ui.theming.SpotubeTheme
import org.spotube.spotube.core.ui.theming.appBackground
import org.spotube.spotube.core.ui.theming.engine.BuiltInThemes
import org.spotube.spotube.core.ui.theming.engine.PrecompiledTheme
import org.spotube.spotube.modules.lyrics.LyricsClockAnchor
import org.spotube.spotube.modules.lyrics.LyricsUiState
import org.spotube.spotube.modules.lyrics.buildLyricsLines
import org.spotube.spotube.modules.settings.Theme
import org.spotube.spotube.modules.settings.UserSettings
import org.spotube.spotube.modules.shell.AppSidebarContent
import org.spotube.spotube.modules.shell.LargePlayerBar
import org.spotube.spotube.modules.shell.LargePlayerMenu
import org.spotube.spotube.modules.shell.LargePlayerTimelineRow
import org.spotube.spotube.modules.shell.PlayerArtist
import org.spotube.spotube.modules.shell.PlayerUiState
import org.spotube.spotube.modules.shell.largePlayerMenuItems
import org.spotube.spotube.modules.shell.mini.MiniPlayerContent
import org.spotube.spotube.modules.shell.player_queue.QueueActions
import org.spotube.spotube.modules.shell.player_queue.QueueContentUiState
import org.spotube.spotube.modules.shell.player_queue.QueueItemUi
import org.spotube.spotube.modules.shell.player_queue.QueueList
import org.spotube.spotube.modules.shell.player_queue.queueRows
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxHeart
import org.spotube.spotube.resources.iconsax.IconsaxMirrorScreenRegular
import java.awt.Color
import java.awt.GradientPaint
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentLinkedQueue
import javax.imageio.ImageIO
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** Renders the desktop shell to `build/redesign/desktop` for review. */
@OptIn(ExperimentalComposeUiApi::class)
class DesktopShellGalleryTest {
    private val out = File("build/redesign/desktop").apply { mkdirs() }

    private fun cover(seed: Int): ByteArray {
        val image = BufferedImage(200, 200, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        val hue = seed * 0.137f
        g.paint = GradientPaint(0f, 0f, Color.getHSBColor(hue, .75f, .95f), 200f, 200f, Color.getHSBColor(hue + .18f, .8f, .45f))
        g.fillRect(0, 0, 200, 200)
        g.color = Color(255, 255, 255, 90)
        g.fillOval(20 + seed * 13 % 90, 30 + seed * 29 % 80, 90, 90)
        g.dispose()
        return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    }

    private val covers = List(24, ::cover)
    private val titles =
        listOf(
            "Golden Hour",
            "Paper Lanterns",
            "Midnight Ferry",
            "The Long Way Home (feat. Ada Quinn)",
            "Static Bloom",
            "Low Tide",
            "Satellite Heart",
            "Northern Lines",
            "Glass Garden",
            "Slow Motion City",
            "Evergreen",
            "Afterimage",
        )
    private val artists = listOf("Mira Holt", "The Harbour Lights", "Ada Quinn, Otis Vale", "Kite Season")
    private val collections =
        listOf(
            "Late night drive",
            "Deep focus",
            "Harbour Sessions",
            "Sunday morning coffee and vinyl",
            "Paper Moons",
            "Running 170 bpm",
            "Glass Garden (Deluxe Edition)",
            "Road trip 2025",
            "Quiet piano",
            "Evergreen",
            "90s mixtape",
            "Kite Season",
            "Dinner jazz",
            "New finds",
        )

    private val album =
        MetadataAlbum.Detailed("2025-03-14", listOf("Indie pop", "Dream pop"), 12, "al1", "Golden Hour", null, emptyList(), MetadataAlbumType.entries.first(), emptyList(), null)
    private val track =
        MetadataTrack("t2", titles[3], 214_000, 4, 1, listOf(MetadataArtist.Basic("a1", "Mira Holt", emptyList(), null)), album, null, false, 60, null, "https://example.org/t2")

    private val playerState =
        PlayerUiState(
            title = titles[3],
            artists = "Mira Holt, Ada Quinn",
            artistList = listOf(PlayerArtist("a1", "Mira Holt"), PlayerArtist("a2", "Ada Quinn")),
            position = 83.seconds,
            bufferingPosition = 140.seconds,
            actualDuration = 214.seconds,
            playerState = PlayerState.PLAYING,
            loopState = LoopState.ALL,
            isShuffling = false,
            volume = 0.7f,
            currentQueueEntry =
                QueueEntry.LocalTrack(url = "/x.mp3", name = titles[3], artists = listOf("Mira Holt"), album = "Golden Hour", duration = 214_000, coverBytes = covers[3]),
        )
    private val controls = PlayerControls(hasTrack = true, track = track, canOpenAlbum = true)

    private val library =
        collections.mapIndexed { i, title ->
            SidebarCollection(
                "c$i",
                if (i % 3 == 2) {
                    CollectionKind.Album
                } else if (i == 7) {
                    CollectionKind.LocalPlaylist
                } else {
                    CollectionKind.Playlist
                },
                title,
                covers[i].takeIf { i != 8 },
                isPinned = i < 3,
                playback = if (i == 1) CollectionPlaybackState.Playing else CollectionPlaybackState.Idle,
            )
        }

    private val queue =
        List(20) { i ->
            QueueItemUi("q$i", titles[i % titles.size], artists[i % artists.size], "3:${10 + i}", i == 3, covers[i], i)
        }

    private object NoQueueActions : QueueActions {
        override fun setQueueFilter(query: String) = Unit

        override fun openSaveQueueDialog() = Unit

        override fun clearQueue() = Unit

        override fun onQueueVisibleRangeChanged(lastVisibleRow: Int) = Unit

        override fun playQueueItem(index: Int) = Unit

        override fun moveQueueItemNext(fromIndex: Int) = Unit

        override fun removeQueueItem(index: Int) = Unit

        override fun openAddToPlaylist(item: QueueItemUi) = Unit

        override fun downloadTrack(track: MetadataTrack) = Unit

        override fun shareTrack(track: MetadataTrack) = Unit

        override fun goToAlbum(albumId: String) = Unit

        override fun goToArtist(artistId: String) = Unit

        override fun onDragStart() = Unit

        override fun onMove(
            fromKey: Any,
            toKey: Any,
        ) = Unit

        override fun onDragStop() = Unit
    }

    private data class Look(
        val name: String,
        val settings: UserSettings,
        val theme: PrecompiledTheme,
    )

    private val looks by lazy {
        val modern = BuiltInThemes.loadModern("build/tmp/desktop-gallery-cache")
        listOf("stock" to null, "modern" to modern).flatMap { (name, theme) ->
            listOf(Theme.LIGHT, Theme.DARK).map { mode ->
                val settings = UserSettings(theme = mode)
                Look("$name-${mode.name.lowercase()}", settings, PrecompiledTheme.create(theme, settings.palette))
            }
        }
    }

    private fun render(
        name: String,
        width: Int,
        height: Int,
        pointAt: Offset? = null,
        rightClick: Boolean = false,
        looks: List<Look> = this.looks,
        content: @Composable () -> Unit,
    ) {
        for (look in looks) {
            val dispatcher = FrameDispatcher()
            ImageComposeScene(width, height, coroutineContext = dispatcher) {
                SpotubeTheme(look.settings, look.theme) { Box(Modifier.fillMaxSize().appBackground()) { content() } }
            }.use { scene ->
                var time = 0L

                fun frames(count: Int) =
                    repeat(count) {
                        dispatcher.runPending()
                        scene.render(time).close()
                        time += 16_000_000L
                        Thread.sleep(8)
                    }
                frames(40)
                if (pointAt != null) {
                    scene.sendPointerEvent(PointerEventType.Move, pointAt)
                    if (rightClick) {
                        scene.sendPointerEvent(PointerEventType.Press, pointAt, buttons = PointerButtons(isSecondaryPressed = true), button = PointerButton.Secondary)
                        scene.sendPointerEvent(PointerEventType.Release, pointAt, button = PointerButton.Secondary)
                    }
                    frames(60)
                }
                val file = File(out, "$name-${look.name}.png")
                file.writeBytes(scene.render(time).encodeToData(EncodedImageFormat.PNG)!!.bytes)
                assertTrue(file.length() > 0)
            }
        }
    }

    private fun withShell(
        layout: DesktopShellLayout,
        block: (DesktopShellState) -> Unit,
    ) {
        val scope = CoroutineScope(Dispatchers.Default + Job())
        val dir = Files.createTempDirectory("shell-gallery").toFile()
        val shell = DesktopShellState(PreferenceDataStoreFactory.create(scope = scope) { File(dir, "s.preferences_pb") }, scope)
        shell.setSidebarExpanded(layout.sidebarExpanded)
        // As the shell reports it once laid out, so opening the panel below isn't dropped as "docked by default".
        shell.onLayoutChanged(active = true, docked = true)
        if (layout.panelOpen) shell.selectTab(layout.panelTab)
        try {
            block(shell)
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Composable
    private fun Page() {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Text("Good evening", style = AppTheme.typography.headlineMedium, color = AppTheme.colors.onSurface)
            repeat(3) {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    repeat(6) { Box(Modifier.size(150.dp).background(AppTheme.colors.surfaceVariant)) }
                }
            }
        }
    }

    @Composable
    private fun Bar(
        shell: DesktopShellUiState,
        state: PlayerUiState = playerState,
        controls: PlayerControls = this.controls,
        menuOpen: Boolean = false,
    ) {
        LargePlayerBar(
            state,
            controls,
            shell,
            {},
            {},
            {},
            timeline = {
                LargePlayerTimelineRow(state.position, state.bufferingPosition, state.seekDuration, state.displayDuration, false, true) {}
            },
            heart = {
                MillenniumIconButton(onClick = {}, style = MillenniumIconButtonStyle.Quiet) { AppIcon(Iconsax.IconsaxHeart, "Like") }
            },
            output = {
                MillenniumIconButton(onClick = {}, style = MillenniumIconButtonStyle.Quiet) { AppIcon(Iconsax.IconsaxMirrorScreenRegular, "Output") }
            },
            menu = { LargePlayerMenu(menuOpen, {}, largePlayerMenuItems(controls, {}, {}, {}, {}, {}, {})) },
        )
    }

    @Composable
    private fun Sidebar(
        expanded: Boolean,
        route: Routes = Routes.Home,
    ) = AppSidebarContent(expanded, {}, Routes.Home, route, library, null, null, {}, {}, {}, {}, {})

    @Composable
    private fun Shell(
        shell: DesktopShellState,
        nowPlaying: Boolean = false,
        menuOpen: Boolean = false,
    ) {
        val state by shell.uiState.collectAsState()
        DesktopShellScaffold(
            state,
            shell,
            Routes.Home,
            sidebar = { Sidebar(state.layout.sidebarExpanded) },
            player = { Bar(state, menuOpen = menuOpen) },
            nowPlaying = {},
            windowControls = {},
            panel = { tab ->
                when (tab) {
                    SidePanelTab.Queue -> {
                        QueueList(
                            QueueContentUiState(rows = queueRows(queue, false), shownCount = 20, nowPlayingRow = 4, loadedCount = 20, canSaveAsPlaylist = true),
                            NoQueueActions,
                            {},
                            Modifier.fillMaxSize(),
                            showTitle = false,
                        )
                    }

                    SidePanelTab.Lyrics -> {
                        LyricsPanelContent(
                            LyricsUiState(lines = lyrics, isSynced = true, trackTitle = titles[3], focusIndex = 3, activeIndices = setOf(3)),
                            MutableStateFlow(LyricsClockAnchor(15_500)),
                            {},
                            {},
                        )
                    }

                    SidePanelTab.Track -> {
                        TrackPanelContent(trackState, {}, {}, {})
                    }
                }
            },
            page = { Page() },
        )
    }

    private val lyrics =
        buildLyricsLines(
            listOf(
                "Streetlights fold into the river",
                "I was counting every door",
                "You left a window open",
                "So the morning finds the floor",
                "Take the long way home",
                "Take the long way home",
                "There is nothing left to outrun",
                "And the radio's still on",
            ).mapIndexed { i, text -> LyricsLine(time = 1_000L + i * 4_000, text = text, endTime = 4_800L + i * 4_000) },
            trackDurationMs = 214_000,
        )

    private val trackState =
        TrackPanelUiState(
            hasTrack = true,
            title = titles[3],
            artists = playerState.artistList,
            album = "Golden Hour",
            canOpenAlbum = true,
            artwork = covers[3],
            source = TrackPanelSource("Mira Holt - The Long Way Home (Official Audio)", "Mira Holt", StreamQuality.Lossy("OPUS", 160)),
            details =
                listOf(
                    TrackPanelDetail.Released to "2025-03-14",
                    TrackPanelDetail.TrackNumber to "4",
                    TrackPanelDetail.Length to "03:34",
                    TrackPanelDetail.Genres to "Indie pop, Dream pop",
                ),
        )

    @Test
    fun shellWithEachPanel() {
        for ((width, height) in listOf(1440 to 900, 1100 to 720)) {
            withShell(DesktopShellLayout()) { shell -> render("shell-closed-$width", width, height) { Shell(shell) } }
            for (tab in SidePanelTab.entries) {
                withShell(DesktopShellLayout(panelOpen = true, panelTab = tab)) { shell ->
                    render("shell-${tab.name.lowercase()}-$width", width, height) { Shell(shell) }
                }
            }
        }
    }

    @Test
    fun floatingPanelAndMenu() {
        withShell(DesktopShellLayout()) { shell ->
            render("shell-menu", 1100, 720, looks = looks.take(2)) { Shell(shell, menuOpen = true) }
        }
        withShell(DesktopShellLayout()) { shell ->
            shell.onLayoutChanged(active = true, docked = false)
            shell.selectTab(SidePanelTab.Queue)
            render("shell-floating", 900, 640) { Shell(shell) }
        }
    }

    @Test
    fun sidebar() {
        render("sidebar-hover", 280, 800, Offset(120f, 420f)) { Row { Sidebar(true, Routes.Album("c2")) } }
        render("sidebar-menu", 900, 800, Offset(120f, 420f), rightClick = true) { Row { Sidebar(true) } }
        render("sidebar-collapsed", 120, 800) { Row { Sidebar(false) } }
    }

    @Test
    fun bar() {
        val closed = DesktopShellUiState()
        val queueOpen = DesktopShellUiState(DesktopShellLayout(panelOpen = true))
        render("bar", 1440, 120) { Bar(queueOpen) }
        render("bar-artwork-hover", 1100, 120, Offset(45f, 60f)) { Bar(closed) }
        render("bar-840", 840, 120) { Bar(closed) }
        render("bar-empty", 1100, 120) {
            Bar(closed, PlayerUiState(title = "", artists = "", volume = 0f), PlayerControls())
        }
    }

    @Test
    fun miniPlayer() {
        render("mini", 400, 148) { MiniPlayerContent(playerState, controls, {}, {}) }
        render("mini-empty", 400, 148) { MiniPlayerContent(PlayerUiState(title = "", artists = "", volume = .5f), PlayerControls(), {}, {}) }
    }
}

/** Runs effects on the rendering thread: by default they resume wherever a flow emitted and race with layout. */
private class FrameDispatcher : CoroutineDispatcher() {
    private val pending = ConcurrentLinkedQueue<Runnable>()

    override fun dispatch(
        context: CoroutineContext,
        block: Runnable,
    ) {
        pending += block
    }

    fun runPending() {
        while (true) (pending.poll() ?: return).run()
    }
}
