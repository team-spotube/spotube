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

package org.spotube.spotube.core.navigation

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.annotation.KoinExperimentalAPI
import org.koin.core.module.dsl.singleOf
import org.koin.core.parameter.parametersOf
import org.koin.dsl.module
import org.koin.dsl.navigation3.navigation
import org.spotube.spotube.modules.album.AlbumScreen
import org.spotube.spotube.modules.artist.ArtistScreen
import org.spotube.spotube.modules.blacklist.BlacklistScreen
import org.spotube.spotube.modules.devices.DevicesScreen
import org.spotube.spotube.modules.devices.RemoteControlScreen
import org.spotube.spotube.modules.diagnostics.logs.LogViewerScreen
import org.spotube.spotube.modules.home.BrowseGenreScreen
import org.spotube.spotube.modules.home.BrowseSectionScreen
import org.spotube.spotube.modules.home.HomeScreen
import org.spotube.spotube.modules.jam.JamScreen
import org.spotube.spotube.modules.library.LibraryScreen
import org.spotube.spotube.modules.library.local.album.LocalAlbumScreen
import org.spotube.spotube.modules.library.local.album.LocalAlbumViewModel
import org.spotube.spotube.modules.library.local.artist.LocalArtistScreen
import org.spotube.spotube.modules.library.local.artist.LocalArtistViewModel
import org.spotube.spotube.modules.library.local.playlist.LocalPlaylistScreen
import org.spotube.spotube.modules.library.local.playlist.LocalPlaylistViewModel
import org.spotube.spotube.modules.library.local_tracks.LocalFolderScreen
import org.spotube.spotube.modules.library.local_tracks.LocalFolderViewModel
import org.spotube.spotube.modules.lyrics.LyricsScreen
import org.spotube.spotube.modules.playlist.PlaylistScreen
import org.spotube.spotube.modules.plugin.PluginScreen
import org.spotube.spotube.modules.plugin.guard.MetadataPluginGuard
import org.spotube.spotube.modules.saved_tracks.SAVED_TRACKS_COLLECTION_ID
import org.spotube.spotube.modules.saved_tracks.SavedTracksScreen
import org.spotube.spotube.modules.search.SearchScreen
import org.spotube.spotube.modules.settings.JamSettingsScreen
import org.spotube.spotube.modules.settings.SettingsScreen
import org.spotube.spotube.modules.settings.ThemeSettingsScreen
import org.spotube.spotube.modules.welcome.WelcomeScreen

@Serializable
sealed interface Routes : NavKey {
    @Serializable
    data object Home : Routes

    /** Everything behind one of Home's rows; [sectionId] is what the plugin gave as its `moreLink`. */
    @Serializable
    data class BrowseSection(
        val genreId: String,
        val sectionId: String,
        val title: String,
    ) : Routes

    /** One genre's rows, opened from Search. */
    @Serializable
    data class BrowseGenre(
        val genreId: String,
        val name: String,
    ) : Routes

    @Serializable
    data object Library : Routes

    @Serializable
    data object Search : Routes

    @Serializable
    data object Settings : Routes

    @Serializable
    data object Plugins : Routes

    @Serializable
    data object WebView : Routes

    @Serializable
    data object Lyrics : Routes

    @Serializable
    data class Playlist(
        val playlistId: String,
    ) : Routes

    @Serializable
    data class LocalPlaylist(
        val playlistId: String,
    ) : Routes

    @Serializable
    data class Artist(
        val artistId: String,
    ) : Routes

    @Serializable
    data class Album(
        val albumId: String,
    ) : Routes

    /** [name] is the synthetic local album's normalized key (see LocalMediaAlbum). */
    @Serializable
    data class LocalAlbum(
        val name: String,
    ) : Routes

    /** [name] is the synthetic local artist's normalized key (see LocalMediaArtist). */
    @Serializable
    data class LocalArtist(
        val name: String,
    ) : Routes

    @Serializable
    data object SavedTracks : Routes

    @Serializable
    data object Blacklist : Routes

    @Serializable
    data object RemoteControl : Routes

    @Serializable
    data object Devices : Routes

    @Serializable
    data object Jam : Routes

    @Serializable
    data object JamSettings : Routes

    @Serializable
    data object ThemeSettings : Routes

    /** [sessionId] is the launch to show, the running one if null. */
    @Serializable
    data class Logs(
        val sessionId: String? = null,
    ) : Routes

    @Serializable
    data object Welcome : Routes

    @Serializable
    data class LocalFolder(
        val folderPath: String,
    ) : Routes
}

@OptIn(KoinExperimentalAPI::class)
val navigationModule =
    module {
        singleOf(::NavigationCommands)
        navigation<Routes.Home> {
            // Not guarded: Home shows what was played on this device, and offers the setup itself.
            HomeScreen(viewModel = koinViewModel())
        }
        navigation<Routes.BrowseSection> { route ->
            MetadataPluginGuard(backButton = true) {
                BrowseSectionScreen(
                    viewModel =
                        koinViewModel(
                            key = "${route.genreId}/${route.sectionId}",
                            parameters = { parametersOf(route) },
                        ),
                )
            }
        }
        navigation<Routes.BrowseGenre> { route ->
            MetadataPluginGuard(backButton = true) {
                BrowseGenreScreen(viewModel = koinViewModel(key = route.genreId, parameters = { parametersOf(route) }))
            }
        }
        navigation<Routes.Search> {
            MetadataPluginGuard {
                SearchScreen()
            }
        }
        navigation<Routes.Library> {
            // Not guarded as a whole: Local tracks and Downloads work without a plugin.
            LibraryScreen()
        }
        navigation<Routes.LocalFolder> {
            LocalFolderScreen(
                viewModel =
                    koinViewModel(
                        key = it.folderPath,
                        parameters = { parametersOf(it.folderPath) },
                    ),
                onBack = { get<NavigationCommands>().pop() },
            )
        }
        navigation<Routes.LocalPlaylist> {
            LocalPlaylistScreen(
                playlistId = it.playlistId,
                viewModel =
                    koinViewModel(
                        key = it.playlistId,
                        parameters = { parametersOf(it.playlistId) },
                    ),
                navigationCommands = get(),
            )
        }
        navigation<Routes.LocalAlbum> {
            LocalAlbumScreen(
                albumName = it.name,
                viewModel =
                    koinViewModel(
                        key = it.name,
                        parameters = { parametersOf(it.name) },
                    ),
            )
        }
        navigation<Routes.LocalArtist> {
            LocalArtistScreen(
                artistName = it.name,
                viewModel =
                    koinViewModel(
                        key = it.name,
                        parameters = { parametersOf(it.name) },
                    ),
            )
        }
        navigation<Routes.Settings> {
            SettingsScreen(settingsViewModel = koinViewModel())
        }
        navigation<Routes.Plugins> {
            PluginScreen(viewModel = koinViewModel())
        }
        navigation<Routes.WebView> {}
        navigation<Routes.Playlist> {
            MetadataPluginGuard(backButton = true) {
                PlaylistScreen(
                    playlistId = it.playlistId,
                    viewModel =
                        koinViewModel(
                            key = it.playlistId,
                            parameters = { parametersOf(it.playlistId) },
                        ),
                    audioPlayer = get(),
                    navigationCommands = get(),
                )
            }
        }
        navigation<Routes.Artist> {
            MetadataPluginGuard(backButton = true) {
                ArtistScreen(
                    viewModel =
                        koinViewModel(
                            key = it.artistId,
                            parameters = { parametersOf(it.artistId) },
                        ),
                    audioPlayer = get(),
                    navigationCommands = get(),
                )
            }
        }
        navigation<Routes.Album> {
            MetadataPluginGuard(backButton = true) {
                AlbumScreen(
                    albumId = it.albumId,
                    viewModel =
                        koinViewModel(
                            key = it.albumId,
                            parameters = { parametersOf(it.albumId) },
                        ),
                    audioPlayer = get(),
                    navigationCommands = get(),
                )
            }
        }
        navigation<Routes.Lyrics> {
            LyricsScreen(viewModel = koinViewModel())
        }
        navigation<Routes.SavedTracks> {
            MetadataPluginGuard(backButton = true) {
                SavedTracksScreen(
                    viewModel =
                        koinViewModel(
                            key = SAVED_TRACKS_COLLECTION_ID,
                            parameters = { parametersOf(SAVED_TRACKS_COLLECTION_ID) },
                        ),
                    audioPlayer = get(),
                    navigationCommands = get(),
                )
            }
        }
        navigation<Routes.Blacklist> {
            BlacklistScreen()
        }
        navigation<Routes.Devices> {
            DevicesScreen()
        }
        navigation<Routes.RemoteControl> {
            RemoteControlScreen(
                onDisconnect = { get<NavigationCommands>().pop() },
            )
        }
        navigation<Routes.Jam> {
            JamScreen(navigationCommands = get())
        }
        navigation<Routes.JamSettings> {
            JamSettingsScreen(viewModel = koinViewModel())
        }
        navigation<Routes.ThemeSettings> {
            ThemeSettingsScreen()
        }
        navigation<Routes.Logs> { route ->
            LogViewerScreen(
                viewModel =
                    koinViewModel(
                        key = route.sessionId,
                        parameters = { parametersOf(route) },
                    ),
            )
        }
        navigation<Routes.Welcome> {
            WelcomeScreen(viewModel = koinViewModel())
        }
    }
