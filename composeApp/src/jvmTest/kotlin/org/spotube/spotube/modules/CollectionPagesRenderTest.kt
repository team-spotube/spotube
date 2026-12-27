/* Copyright (C) 2026 Kingkor Roy Tirtho and Spotube Contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.spotube.spotube.modules

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import com.composeunstyled.Text
import org.jetbrains.skia.EncodedImageFormat
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.millennium.composables.MillenniumTopAppBar
import org.spotube.plugin_interfaces.plugin_apis.metadata.album.MetadataAlbum
import org.spotube.plugin_interfaces.plugin_apis.metadata.album.MetadataAlbumType
import org.spotube.plugin_interfaces.plugin_apis.metadata.artist.MetadataArtist
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.Thumbnail
import org.spotube.plugin_interfaces.plugin_apis.metadata.playlist.MetadataPlaylist
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.playback.CollectionPlaybackState
import org.spotube.spotube.core.ui.component.CollectionHeaderActions
import org.spotube.spotube.core.ui.component.CollectionHeaderState
import org.spotube.spotube.core.ui.component.CollectionTopBar
import org.spotube.spotube.core.ui.component.CollectionView
import org.spotube.spotube.core.ui.component.ErrorContent
import org.spotube.spotube.core.ui.component.ErrorKind
import org.spotube.spotube.core.ui.component.TrackListActions
import org.spotube.spotube.core.ui.component.TrackListState
import org.spotube.spotube.core.ui.component.TrackOptionsContext
import org.spotube.spotube.core.ui.component.TrackOptionsSheetContent
import org.spotube.spotube.core.ui.component.buildTrackMenuItems
import org.spotube.spotube.core.ui.component.cards.AvatarCard
import org.spotube.spotube.core.ui.component.cards.PlayableCard
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.SpotubeTheme
import org.spotube.spotube.core.ui.theming.appBackground
import org.spotube.spotube.core.ui.theming.engine.BuiltInThemes
import org.spotube.spotube.core.ui.theming.engine.LoadedTheme
import org.spotube.spotube.modules.artist.ArtistPage
import org.spotube.spotube.modules.artist.ArtistPageActions
import org.spotube.spotube.modules.artist.ArtistScreenState
import org.spotube.spotube.modules.settings.Theme
import org.spotube.spotube.modules.settings.UserSettings
import org.spotube.spotube.resources.iconsax.ArrowLeft3
import org.spotube.spotube.resources.iconsax.Iconsax
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.liked_tracks
import java.awt.Color
import java.awt.GradientPaint
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test

/** Renders collection pages, cards, the track menu and errors to `build/redesign/collections`. */
@OptIn(ExperimentalComposeUiApi::class)
class CollectionPagesRenderTest {
    private val output = File("build/redesign/collections").apply { mkdirs() }
    private val art = File("build/tmp/collection-art").apply { mkdirs() }

    private enum class Look(
        val dark: Boolean,
        val modern: Boolean,
    ) {
        StockDark(true, false),
        StockLight(false, false),
        ModernDark(true, true),
        ModernLight(false, true),
    }

    private val modern: LoadedTheme by lazy {
        BuiltInThemes.loadModern("build/tmp/theme-gallery-cache")!!
    }

    /** A colourful cover, so tints and crops are visible without the network. */
    private fun cover(
        name: String,
        from: Color,
        to: Color,
    ): File =
        File(art, "$name.png").also { file ->
            val image = BufferedImage(600, 600, BufferedImage.TYPE_INT_RGB)
            val g = image.createGraphics()
            g.paint = GradientPaint(0f, 0f, from, 600f, 600f, to)
            g.fillRect(0, 0, 600, 600)
            g.color = Color(255, 255, 255, 60)
            g.fillOval(120, 90, 420, 420)
            g.color = Color(0, 0, 0, 70)
            g.fillOval(-60, 300, 360, 360)
            g.dispose()
            ImageIO.write(image, "png", file)
        }

    private val violet = cover("violet", Color(0x5B, 0x21, 0xB6), Color(0xDB, 0x27, 0x77))
    private val teal = cover("teal", Color(0x04, 0x78, 0x57), Color(0x0E, 0xA5, 0xE9))
    private val sun = cover("sun", Color(0xF5, 0x9E, 0x0B), Color(0xEF, 0x44, 0x44))
    private val yellow = cover("yellow", Color(0xFD, 0xE0, 0x47), Color(0xFA, 0xF5, 0xC0))

    private fun File.thumbnails() = listOf(Thumbnail(url = toURI().toString(), width = 600, height = 600))

    private fun artist(
        name: String,
        file: File = teal,
    ) = MetadataArtist.Basic(id = name, name = name, thumbnails = file.thumbnails(), externalUri = null)

    private val artists = listOf(artist("Aria Vale"), artist("Neon Harbor", sun), artist("Echo Drift"))

    private fun album(
        title: String,
        file: File,
        year: String = "2024",
    ) = MetadataAlbum.Detailed(
        releaseDate = "$year-03-08",
        genres = emptyList(),
        trackCount = 12,
        id = title,
        title = title,
        description = null,
        thumbnails = file.thumbnails(),
        albumType = MetadataAlbumType.Album,
        artists = artists.take(1),
        externalUri = "https://example.com/a",
    )

    private val titles =
        listOf(
            "Signal Bloom",
            "Static Horizon",
            "Last Train Echo (Extended Night Version)",
            "Paper Satellites",
            "Low Tide",
            "Northern Lights",
            "Afterglow",
            "Copper Wire",
            "Second Wind",
            "Homeward",
        )

    private fun tracks(
        discs: Int = 1,
        mixedArt: Boolean = false,
    ): List<MetadataTrack> =
        titles.mapIndexed { i, title ->
            val disc = if (discs == 1) 1 else 1 + i * discs / titles.size
            val cover = if (mixedArt) listOf(violet, teal, sun, yellow)[i % 4] else violet
            MetadataTrack(
                id = "t$i",
                title = title,
                durationMs = 172_000L + i * 17_000L,
                trackNumber = if (discs == 1) i + 1 else i % (titles.size / discs) + 1,
                discNumber = disc,
                artists = artists.take(if (i == 2) 3 else 1),
                album = album("Night Drive Archives", cover),
                thumbnails = null,
                explicit = i == 1 || i == 5,
                popularity = 1,
                isrcCode = null,
                externalUri = "https://example.com/t$i",
            )
        }

    private val topBar: CollectionTopBar = { title, actions ->
        MillenniumTopAppBar(
            title = title,
            navigationIcon = {
                MillenniumIconButton(onClick = {}, style = MillenniumIconButtonStyle.Quiet) {
                    AppIcon(Iconsax.ArrowLeft3, "Back")
                }
            },
            actions = actions,
            background =
                androidx.compose.ui.graphics
                    .SolidColor(androidx.compose.ui.graphics.Color.Transparent),
            separatorColor = androidx.compose.ui.graphics.Color.Transparent,
            modifier = Modifier.fillMaxWidth(),
        )
    }

    private fun render(
        name: String,
        width: Int,
        height: Int,
        look: Look = Look.StockDark,
        interact: (ImageComposeScene) -> Unit = {},
        content: @Composable () -> Unit,
    ) {
        ImageComposeScene(width * 2, height * 2, Density(2f)) {
            SpotubeTheme(
                UserSettings(theme = if (look.dark) Theme.DARK else Theme.LIGHT, reducedMotion = true),
                modern.takeIf { look.modern },
            ) {
                Box(Modifier.fillMaxSize().appBackground()) { content() }
            }
        }.use { scene ->
            var time = 0L

            fun settle(frames: Int) =
                repeat(frames) {
                    time += 100_000_000L
                    scene.render(time).close()
                    // Images decode off the render thread.
                    Thread.sleep(30)
                }
            settle(20)
            interact(scene)
            settle(12)
            scene.render(time + 100_000_000L).use { image ->
                File(output, "$name.png").writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
            }
        }
    }

    private fun ImageComposeScene.moveTo(
        x: Float,
        y: Float,
    ) {
        sendPointerEvent(PointerEventType.Enter, Offset(x * 2, y * 2))
        sendPointerEvent(PointerEventType.Move, Offset(x * 2 + 1, y * 2))
    }

    private fun ImageComposeScene.click(
        x: Float,
        y: Float,
    ) {
        moveTo(x, y)
        sendPointerEvent(PointerEventType.Press, Offset(x * 2, y * 2))
        sendPointerEvent(PointerEventType.Release, Offset(x * 2, y * 2))
    }

    private val context = TrackOptionsContext(currentTrackId = "t3", savedTrackIds = setOf("t1"))

    @Composable
    private fun Page(
        header: CollectionHeaderState,
        tracks: List<MetadataTrack>,
        albumPage: Boolean = false,
        isLoading: Boolean = false,
        error: String? = null,
        listState: LazyListState =
            androidx.compose.foundation.lazy
                .rememberLazyListState(),
    ) {
        CollectionView(
            header = header,
            actions = CollectionHeaderActions(onPlay = {}, onShuffle = {}, onAddToQueue = {}),
            list =
                TrackListState(
                    tracks = tracks,
                    isLoading = isLoading,
                    error = error,
                    currentTrackId = context.currentTrackId,
                    isCurrentTrackPlaying = true,
                ),
            listActions = TrackListActions(onTogglePlayback = {}),
            onRetry = {},
            trackOptionsState = context::stateFor,
            albumPage = albumPage,
            listState = listState,
            topBar = topBar,
        )
    }

    private val albumHeader
        get() =
            CollectionHeaderState(
                title = "Night Drive Archives",
                typeLabel = "Album",
                artworkModel = violet.readBytes(),
                artists = artists.take(2),
                year = "2024",
                songCount = 10,
                durationMs = 2_485_000L,
                playback = CollectionPlaybackState.Playing,
                isSaved = true,
            )

    private val playlistHeader
        get() =
            CollectionHeaderState(
                title = "Late Night Coding Sessions, Volume Three",
                typeLabel = "Playlist",
                description = "Synthwave, downtempo and everything that keeps the compiler company after midnight.",
                artworkModel = teal.readBytes(),
                ownerName = "Kingkor",
                songCount = 10,
                durationMs = 2_485_000L,
                isSaved = false,
            )

    @Test
    fun collectionPages() {
        for (look in Look.entries) {
            val suffix = look.name.lowercase()
            for ((size, dimensions) in listOf("phone" to (390 to 844), "desktop" to (1440 to 900))) {
                val (w, h) = dimensions
                render("album-$size-$suffix", w, h, look) { Page(albumHeader, tracks(), albumPage = true) }
                render("playlist-$size-$suffix", w, h, look) { Page(playlistHeader, tracks(mixedArt = true)) }
                render("liked-$size-$suffix", w, h, look) {
                    Page(
                        CollectionHeaderState(
                            title = "Liked Songs",
                            typeLabel = "Playlist",
                            artworkResource = Res.drawable.liked_tracks,
                            ownerName = "You",
                            songCount = 128,
                            playback = CollectionPlaybackState.Paused,
                        ),
                        tracks(mixedArt = true),
                    )
                }
            }
        }
        // A pale cover: the header text has to stay readable on its tint.
        render("album-pale-cover-phone-dark", 390, 844) {
            Page(albumHeader.copy(artworkModel = yellow.readBytes()), tracks(), albumPage = true)
        }
        render("album-pale-cover-phone-light", 390, 844, Look.StockLight) {
            Page(albumHeader.copy(artworkModel = yellow.readBytes()), tracks(), albumPage = true)
        }
        render("album-discs-desktop", 1440, 900) {
            Page(
                albumHeader.copy(artists = emptyList(), year = null),
                tracks(discs = 2),
                albumPage = true,
                listState = LazyListState(firstVisibleItemIndex = 1),
            )
        }
        render("album-discs-phone", 390, 844, Look.ModernDark) {
            Page(albumHeader, tracks(discs = 2), albumPage = true, listState = LazyListState(2))
        }
        render("album-loading-phone", 390, 844) {
            Page(CollectionHeaderState(title = ""), emptyList(), albumPage = true, isLoading = true)
        }
        render("album-loading-desktop", 1440, 900, Look.ModernLight) {
            Page(CollectionHeaderState(title = ""), emptyList(), albumPage = true, isLoading = true)
        }
        render("album-small-window", 700, 800) { Page(albumHeader, tracks(), albumPage = true) }
        // Hovering a row swaps its number for Play; the playing row offers Pause.
        render("album-row-hover-desktop", 1440, 900, interact = { it.moveTo(400f, 545f) }) {
            Page(albumHeader, tracks(), albumPage = true)
        }
    }

    @Composable
    private fun Cards() {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for (
                (label, state) in listOf(
                    "Idle card" to CollectionPlaybackState.Idle,
                    "Hovered card" to CollectionPlaybackState.Idle,
                    "Playing card" to CollectionPlaybackState.Playing,
                    "Paused card" to CollectionPlaybackState.Paused,
                    "Loading card" to CollectionPlaybackState.Loading,
                )
                ) {
                    PlayableCard(
                        title = label,
                        subtitle = "Aria Vale",
                        imageModel = violet.readBytes(),
                        isPlaying = state == CollectionPlaybackState.Playing,
                        isCurrent = state.isCurrent,
                        playLoading = state == CollectionPlaybackState.Loading,
                        onClick = {},
                        onPlay = {},
                        onAddToQueue = {},
                    )
                }
                AvatarCard(title = "Neon Harbor", subtitle = "Artist", imageModel = sun.readBytes(), onClick = {})
            }
            Column(Modifier.width(420.dp)) {
                for (
                (label, state) in listOf(
                    "Idle row" to CollectionPlaybackState.Idle,
                    "Playing row" to CollectionPlaybackState.Playing,
                    "Paused row" to CollectionPlaybackState.Paused,
                )
                ) {
                    PlayableCard(
                        title = label,
                        subtitle = "Aria Vale",
                        imageModel = teal.readBytes(),
                        isPlaying = state == CollectionPlaybackState.Playing,
                        isCurrent = state.isCurrent,
                        onClick = {},
                        onPlay = {},
                        onAddToQueue = {},
                        listMode = true,
                    )
                }
            }
        }
    }

    @Test
    fun cards() {
        for (look in Look.entries) {
            // Over the second card.
            render("cards-${look.name.lowercase()}", 1200, 520, look, interact = { it.moveTo(300f, 110f) }) { Cards() }
        }
        render("card-menu-desktop", 1200, 620, interact = { scene ->
            scene.moveTo(100f, 100f)
            scene.sendPointerEvent(
                PointerEventType.Press,
                Offset(200f, 200f),
                buttons =
                    androidx.compose.ui.input.pointer
                        .PointerButtons(isSecondaryPressed = true),
                button = androidx.compose.ui.input.pointer.PointerButton.Secondary,
            )
            scene.sendPointerEvent(PointerEventType.Release, Offset(200f, 200f))
        }) { Cards() }
    }

    @Test
    fun trackMenu() {
        for (look in Look.entries) {
            render("track-menu-sheet-${look.name.lowercase()}", 390, 844, look) {
                val track = tracks()[2]
                TrackOptionsSheetContent(
                    track,
                    buildTrackMenuItems(
                        track = track,
                        state = context.stateFor(track),
                        onAction = {},
                        onAlbumClick = {},
                        onArtistClick = {},
                        onSelect = {},
                    ),
                )
            }
        }
        // The row's "more" button at the end of the second row.
        for (look in listOf(Look.StockDark, Look.ModernLight)) {
            render("track-menu-desktop-${look.name.lowercase()}", 1440, 900, look, interact = { scene ->
                scene.click(MORE_BUTTON_X, SECOND_ROW_Y)
            }) { Page(albumHeader, tracks(), albumPage = true) }
        }
    }

    @Test
    fun errors() {
        val message =
            "java.lang.IllegalStateException: GraphQL request failed: 500 Internal Server Error\n" +
                "    at org.spotube.plugin.MetadataAlbumAPI.getAlbum(MetadataAlbumAPI.kt:41)"
        for (look in listOf(Look.StockDark, Look.ModernLight)) {
            val suffix = look.name.lowercase()
            render("error-offline-phone-$suffix", 390, 844, look) {
                ErrorContent(ErrorKind.Offline, message, {}, Modifier.fillMaxSize())
            }
            render("error-other-details-phone-$suffix", 390, 844, look) {
                ErrorContent(ErrorKind.Other, message, {}, Modifier.fillMaxSize(), initiallyExpanded = true)
            }
            render("error-connection-desktop-$suffix", 1440, 900, look) {
                ErrorContent(ErrorKind.Connection, message, {}, Modifier.fillMaxSize())
            }
        }
    }

    @Test
    fun artistPage() {
        val detailed =
            MetadataArtist.Detailed(
                genres = listOf("synthwave", "dream pop"),
                biography =
                    "Aria Vale writes slow, wide songs about night trains and coastal towns. " +
                        "Since the first self-released tapes the band has grown into a four piece, without losing " +
                        "the hiss that made those recordings feel close.",
                followersCount = 1_284_000,
                id = "Aria Vale",
                name = "Aria Vale",
                thumbnails = violet.thumbnails(),
                externalUri = "https://example.com/aria",
            )
        val state =
            ArtistScreenState.Loaded(
                artist = detailed,
                isArtistSaved = true,
                topTracks = tracks(mixedArt = true).take(5),
                albums =
                    listOf(
                        album("Night Drive Archives", violet),
                        album("Coastlines", teal, "2022"),
                        album("Ember", sun, "2021"),
                        album("Daylight", yellow, "2019"),
                    ),
                albumsNextPagination = null,
                relatedArtists = artists,
                relatedArtistsNextPagination = null,
                featuredPlaylists =
                    listOf(MetadataPlaylist("p", "This is Aria Vale", "The essentials", sun.thumbnails(), 40, null, null)),
                featuredPlaylistsNextPagination = null,
            )

        @Composable
        fun Artist(
            screen: ArtistScreenState,
            listState: LazyListState =
                androidx.compose.foundation.lazy
                    .rememberLazyListState(),
        ) {
            ArtistPage(
                state = screen,
                playback = CollectionPlaybackState.Idle,
                isSaved = true,
                isBlacklisted = false,
                list =
                    TrackListState(
                        tracks = (screen as? ArtistScreenState.Loaded)?.topTracks.orEmpty(),
                        isLoading = screen is ArtistScreenState.Loading,
                        currentTrackId = "t1",
                        isCurrentTrackPlaying = false,
                    ),
                listActions = TrackListActions(),
                actions = ArtistPageActions(),
                trackOptionsState = context::stateFor,
                listState = listState,
                topBar = topBar,
                albumCard = { item, subtitle ->
                    PlayableCard(item.title, subtitle, imageURL = item.thumbnails.first().url, onClick = {}, onPlay = {})
                },
                artistCard = { AvatarCard(it.name, "Artist", imageURL = it.thumbnails.first().url, onClick = {}) },
                playlistCard = {
                    PlayableCard(it.title, it.description, imageURL = it.thumbnails.first().url, onClick = {})
                },
            )
        }

        for (look in Look.entries) {
            val suffix = look.name.lowercase()
            render("artist-phone-$suffix", 390, 844, look) { Artist(state) }
            render("artist-desktop-$suffix", 1440, 900, look) { Artist(state) }
        }
        render("artist-scrolled-phone", 390, 844) { Artist(state, LazyListState(2)) }
        render("artist-scrolled-desktop", 1440, 900) { Artist(state, LazyListState(2)) }
        render("artist-loading-phone", 390, 844) { Artist(ArtistScreenState.Loading) }
        render("artist-scrolled-phone-modernlight", 390, 844, Look.ModernLight) { Artist(state, LazyListState(3)) }
    }

    private companion object {
        const val MORE_BUTTON_X = 1307f
        const val SECOND_ROW_Y = 482f
    }
}
