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

package org.spotube.spotube.core.di

import org.spotube.spotube.core.paths.Paths
import okio.Path.Companion.toPath
import co.touchlab.kermit.Logger
import kotlinx.coroutines.flow.combine
import org.koin.core.module.Module
import org.koin.core.module.dsl.bind
import org.koin.core.module.dsl.createdAtStart
import org.koin.core.module.dsl.onClose
import org.koin.core.module.dsl.singleOf
import org.koin.core.module.dsl.viewModel
import org.koin.core.module.dsl.viewModelOf
import org.koin.core.module.dsl.withOptions
import org.koin.dsl.module
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.AudioPlayerQueueRepository
import org.spotube.spotube.core.audioplayer.DeviceAudioPlayerQueue
import org.spotube.spotube.core.audioplayer.PlaybackBreadcrumbs
import org.spotube.spotube.core.audioplayer.QueueStateRepository
import org.spotube.spotube.core.audioplayer.analysis.NormalizationService
import org.spotube.spotube.core.audioplayer.analysis.TrackAnalysisRepository
import org.spotube.spotube.core.audioplayer.analysis.TrackAnalysisService
import org.spotube.spotube.core.audioplayer.crossfade.CrossfadeService
import org.spotube.spotube.core.audioplayer.crossfade.NowPlayingDisplay
import org.spotube.spotube.core.audioplayer.recovery.PlaybackRecoveryService
import org.spotube.spotube.core.db.Database
import org.spotube.spotube.core.diagnostics.DiagnosticsRepository
import org.spotube.spotube.core.diagnostics.SessionContextService
import org.spotube.spotube.core.discord.DiscordRpcService
import org.spotube.spotube.core.discovery.DeviceDiscoveryService
import org.spotube.spotube.core.history.CollectionDescriber
import org.spotube.spotube.core.history.LibraryCollectionDescriber
import org.spotube.spotube.core.history.ListeningHistoryRecorder
import org.spotube.spotube.core.history.ListeningHistoryRepository
import org.spotube.spotube.core.history.RecentCollections
import org.spotube.spotube.core.history.RecentPlays
import org.spotube.spotube.core.jam.JamRoomClient
import org.spotube.spotube.core.jam.JamRoomService
import org.spotube.spotube.core.messages.AppMessenger
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.core.navigation.navigationModule
import org.spotube.spotube.core.network.HttpClientFactory
import org.spotube.spotube.core.playback.CollectionPlayback
import org.spotube.spotube.core.playback.CollectionPlaybackHelper
import org.spotube.spotube.core.playback.PlayerController
import org.spotube.spotube.core.playback.QueueUndo
import org.spotube.spotube.core.playback.TrackActionHandler
import org.spotube.spotube.core.remote.RemoteControlClient
import org.spotube.spotube.core.remote.RemoteControlHandler
import org.spotube.spotube.core.remote.RemoteControlService
import org.spotube.spotube.core.remote.RemotePlaybackController
import org.spotube.spotube.core.scrobble.ScrobbleManager
import org.spotube.spotube.core.server.AlternativeTracksRepository
import org.spotube.spotube.core.server.CacheManager
import org.spotube.spotube.core.server.LocalServer
import org.spotube.spotube.core.server.MatchedTracksRepository
import org.spotube.spotube.core.server.StreamingUrlRepository
import org.spotube.spotube.core.server.TrackSourceRepository
import org.spotube.spotube.core.share.ExportFolder
import org.spotube.spotube.core.shortcuts.AppShortcuts
import org.spotube.spotube.core.webview.WebViewController
import org.spotube.spotube.core.zipline.permissions.PublicSuffixListRepository
import org.spotube.spotube.modules.album.AlbumRepository
import org.spotube.spotube.modules.album.AlbumViewModel
import org.spotube.spotube.modules.artist.ArtistRepository
import org.spotube.spotube.modules.artist.ArtistViewModel
import org.spotube.spotube.modules.blacklist.BlacklistRepository
import org.spotube.spotube.modules.blacklist.BlacklistViewModel
import org.spotube.spotube.modules.devices.DevicesViewModel
import org.spotube.spotube.modules.devices.RemoteControlViewModel
import org.spotube.spotube.modules.diagnostics.logs.LogViewerViewModel
import org.spotube.spotube.modules.diagnostics.report.CrashPromptViewModel
import org.spotube.spotube.modules.diagnostics.report.ExistingIssueFinder
import org.spotube.spotube.modules.diagnostics.report.IssueReportController
import org.spotube.spotube.modules.diagnostics.report.IssueReportViewModel
import org.spotube.spotube.modules.downloads.DownloadManager
import org.spotube.spotube.modules.downloads.DownloadsViewModel
import org.spotube.spotube.modules.equalizer.EqualizerViewModel
import org.spotube.spotube.modules.home.BrowseGenreViewModel
import org.spotube.spotube.modules.home.BrowseItemActions
import org.spotube.spotube.modules.home.BrowseSource
import org.spotube.spotube.modules.home.DefaultBrowseItemActions
import org.spotube.spotube.modules.home.HomeScreenRepository
import org.spotube.spotube.modules.home.HomeScreenViewModel
import org.spotube.spotube.modules.home.metadataSource
import org.spotube.spotube.modules.jam.JamViewModel
import org.spotube.spotube.modules.library.LibraryRepository
import org.spotube.spotube.modules.library.LibraryState
import org.spotube.spotube.modules.library.album.LibraryAlbumsViewModel
import org.spotube.spotube.modules.library.artist.LibraryArtistsViewModel
import org.spotube.spotube.modules.library.local.LocalMediaCollectionsRepository
import org.spotube.spotube.modules.library.local.LocalPlaylistRepository
import org.spotube.spotube.modules.library.local.album.LocalAlbumViewModel
import org.spotube.spotube.modules.library.local.artist.LocalArtistViewModel
import org.spotube.spotube.modules.library.local.playlist.LocalPlaylistViewModel
import org.spotube.spotube.modules.library.local_tracks.LibraryLocalTracksViewModel
import org.spotube.spotube.modules.library.local_tracks.LocalFolderViewModel
import org.spotube.spotube.modules.library.local_tracks.media.LocalMediaCacheRepository
import org.spotube.spotube.modules.library.local_tracks.media.LocalMediaFoldersConfig
import org.spotube.spotube.modules.library.local_tracks.media.LocalMediaLibraryCoordinator
import org.spotube.spotube.modules.library.playlist.LibraryPlaylistsViewModel
import org.spotube.spotube.modules.library.playlist.transfer.PlaylistTransferService
import org.spotube.spotube.modules.lyrics.LyricsViewModel
import org.spotube.spotube.modules.lyrics.OfflineLyrics
import org.spotube.spotube.modules.lyrics.OfflineLyricsStore
import org.spotube.spotube.modules.playlist.AddTracksToPlaylistViewModel
import org.spotube.spotube.modules.playlist.PlaylistRepository
import org.spotube.spotube.modules.playlist.PlaylistViewModel
import org.spotube.spotube.modules.plugin.AudioPluginSource
import org.spotube.spotube.modules.plugin.MetadataAuthViewModel
import org.spotube.spotube.modules.plugin.PluginAbility
import org.spotube.spotube.modules.plugin.BundledPluginInstaller
import org.spotube.spotube.modules.plugin.PluginManager
import org.spotube.spotube.modules.plugin.PluginManagerStates
import org.spotube.spotube.modules.plugin.PluginProvider
import org.spotube.spotube.modules.plugin.PluginViewModel
import org.spotube.spotube.modules.plugin.ScrobblePluginSource
import org.spotube.spotube.modules.plugin.guard.MetadataPluginGuardViewModel
import org.spotube.spotube.modules.saved_tracks.SavedTracksRepository
import org.spotube.spotube.modules.saved_tracks.SavedTracksViewModel
import org.spotube.spotube.modules.search.DefaultSearchTrackActions
import org.spotube.spotube.modules.search.RecentSearches
import org.spotube.spotube.modules.search.SearchRepository
import org.spotube.spotube.modules.search.SearchScreenViewModel
import org.spotube.spotube.modules.search.SearchTrackActions
import org.spotube.spotube.modules.settings.JamSettingsViewModel
import org.spotube.spotube.modules.settings.LocalMediaFoldersViewModel
import org.spotube.spotube.modules.settings.SettingsProvider
import org.spotube.spotube.modules.settings.SettingsRepository
import org.spotube.spotube.modules.settings.SettingsViewModel
import org.spotube.spotube.modules.settings.ThemeStoreViewModel
import org.spotube.spotube.modules.settings.UserSettingsSource
import org.spotube.spotube.modules.settings.UserSettingsStore
import org.spotube.spotube.modules.shell.AppShellViewModel
import org.spotube.spotube.modules.shell.ConnectStatusViewModel
import org.spotube.spotube.modules.shell.NetworkStatusViewModel
import org.spotube.spotube.modules.shell.PlayerOptionsViewModel
import org.spotube.spotube.modules.shell.alternative_track.AlternativeTrackContentViewModel
import org.spotube.spotube.modules.shell.desktop.DesktopShellState
import org.spotube.spotube.modules.shell.desktop.TrackPanelViewModel
import org.spotube.spotube.modules.shell.nowplaying.NowPlayingViewModel
import org.spotube.spotube.modules.shell.output.AudioOutputViewModel
import org.spotube.spotube.modules.shell.player_queue.PlayerQueueContentViewModel
import org.spotube.spotube.modules.tutorial.PluginTutorialController
import org.spotube.spotube.modules.tutorial.PluginTutorialRepository
import org.spotube.spotube.modules.tutorial.PluginTutorialStore
import org.spotube.spotube.modules.update.AppUpdateInstaller
import org.spotube.spotube.modules.update.AppUpdateService
import org.spotube.spotube.modules.update.PluginUpdateService
import org.spotube.spotube.modules.welcome.WelcomeRepository
import org.spotube.spotube.modules.welcome.WelcomeViewModel

expect val platformModules: Module

val sharedModules =
    module {
        includes(navigationModule)
        singleOf(::Database)
        single { HttpClientFactory() } withOptions { onClose { it?.close() } }

        singleOf(::WebViewController)

        // Shell
        viewModelOf(::AppShellViewModel)
        single { DesktopShellState(get<Database>().windowStateDataStore) }
        viewModelOf(::TrackPanelViewModel)
        viewModelOf(::PlayerOptionsViewModel)
        viewModelOf(::NowPlayingViewModel)
        viewModelOf(::EqualizerViewModel)
        viewModelOf(::AudioOutputViewModel)
        viewModelOf(::PlayerQueueContentViewModel)
        viewModelOf(::AlternativeTrackContentViewModel)

        // Home
        singleOf(::HomeScreenRepository) { bind<BrowseSource>() }
        single<BrowseItemActions> { DefaultBrowseItemActions(get(), get(), get(), get(), get(), get()) }
        viewModelOf(::HomeScreenViewModel)
        viewModel { (route: Routes.BrowseGenre) -> BrowseGenreViewModel(route, get()) }
        viewModelOf(::MetadataAuthViewModel)

        // Search
        singleOf(::SearchRepository)
        single { RecentSearches(get<Database>().settingsDataStore) }
        single<SearchTrackActions> { DefaultSearchTrackActions(get(), get(), get(), get(), get(), get()) }
        viewModel {
            SearchScreenViewModel(get<SearchRepository>(), get(), get<PluginManager>().metadataSource(), get(), get(), get(), get(), get())
        }

        // Library
        singleOf(::LibraryState)
        singleOf(::LibraryRepository)
        singleOf(::PlaylistTransferService)
        singleOf(::LocalMediaCacheRepository)
        singleOf(::LocalMediaFoldersConfig)
        singleOf(::LocalMediaLibraryCoordinator)
        singleOf(::LocalMediaCollectionsRepository)
        single { LocalPlaylistRepository(get<Database>().localPlaylistsDataStore) }
        viewModelOf(::LibraryPlaylistsViewModel)
        viewModelOf(::LibraryAlbumsViewModel)
        viewModelOf(::LibraryArtistsViewModel)
        viewModelOf(::LibraryLocalTracksViewModel)
        viewModel { (folderPath: String) -> LocalFolderViewModel(folderPath, get(), get()) }
        viewModel { (playlistId: String) ->
            LocalPlaylistViewModel(
                playlistId = playlistId,
                localPlaylistRepository = get(),
                collectionsRepository = get(),
                audioPlayerQueue = get(),
                navigationCommands = get(),
                audioPlayer = get(),
                playlistTransferService = get(),
            )
        }
        viewModel { (albumName: String) -> LocalAlbumViewModel(albumName, get(), get(), get()) }
        viewModel { (artistName: String) -> LocalArtistViewModel(artistName, get(), get()) }

        // Plugin system
        single { PublicSuffixListRepository.create(get(), get()) } withOptions { createdAtStart() }
        singleOf(::PluginManager) {
            bind<PluginProvider>()
            bind<AudioPluginSource>()
            bind<ScrobblePluginSource>()
        }
        single { BundledPluginInstaller(get(), get()) } withOptions { createdAtStart() }
        viewModelOf(::PluginViewModel)
        viewModelOf(::MetadataPluginGuardViewModel)

        // Diagnostics. Recording itself starts before Koin, see Diagnostics.install
        single { DiagnosticsRepository(get<Database>().diagnosticsDataStore) }
        single { ExportFolder() }
        viewModel { (route: Routes.Logs) -> LogViewerViewModel(route.sessionId, get(), get(), get(), get()) }
        single { SessionContextService(get(), get()) } withOptions { createdAtStart() }
        singleOf(::IssueReportController)
        viewModel {
            IssueReportViewModel(get(), get(), ExistingIssueFinder(get()), get(), get())
        }
        viewModel {
            val navigation = get<NavigationCommands>()
            CrashPromptViewModel(
                repository = get(),
                controller = get(),
                isBusy =
                    combine(
                        get<WelcomeRepository>().shouldShowOnboarding,
                        get<PluginTutorialController>().uiState,
                    ) { onboarding, tutorial -> onboarding || tutorial.isVisible },
                openViewer = { navigation.navigateTo(Routes.Logs(it.sessionId)) },
            )
        }
        single {
            val plugins = get<PluginManager>()
            PlaybackBreadcrumbs(
                audioPlayer = get(),
                audioPluginName = { (plugins.state.value as? PluginManagerStates.Data)?.selectedPlugins?.get(PluginAbility.AUDIO)?.name },
            )
        } withOptions { createdAtStart() }

        // Settings
        singleOf(::SettingsRepository) {
            bind<UserSettingsSource>()
            bind<UserSettingsStore>()
        }
        viewModelOf(::SettingsViewModel) { bind<SettingsProvider>() }
        viewModelOf(::JamSettingsViewModel)
        viewModelOf(::ThemeStoreViewModel)
        viewModel {
            val repository = get<SettingsRepository>()
            LocalMediaFoldersViewModel(repository.userSettings) { folders, bookmarks ->
                val current = repository.getCurrentSettings()
                repository.updateSettings(
                    current.copy(
                        localMediaFolders = folders,
                        localMediaFolderBookmarks = bookmarks.filterKeys { it in folders },
                    ),
                )
            }
        }

        // Welcome / Onboarding
        singleOf(::WelcomeRepository)
        viewModelOf(::WelcomeViewModel)
        singleOf(::PluginTutorialRepository) { bind<PluginTutorialStore>() }
        single {
            PluginTutorialController(
                store = get<PluginTutorialStore>(),
                welcomeRepository = get<WelcomeRepository>(),
                pluginManager = get<PluginManager>(),
                navigationCommands = get<NavigationCommands>(),
            )
        }

        // Updates
        single { AppUpdateService(get(), get(), getOrNull<AppUpdateInstaller>()) } withOptions { createdAtStart() }
        single { PluginUpdateService(get(), get()) } withOptions { createdAtStart() }
        // The one GitHub API client (persistent cache + rate-limit tracking) and the repositories built on it.
        single {
            org.spotube.spotube.core.network.github.GitHubClient(
                httpClient = get<HttpClientFactory>().default,
                store =
                    org.spotube.spotube.core.network.github
                        .GitHubCacheStore(get<Database>().githubCacheDataStore),
                userAgent = "Spotube/${org.spotube.spotube.AppBuildInfo.VERSION}",
            )
        }
        single {
            org.spotube.spotube.modules.settings
                .ThemeGitHubRepository(get())
        }
        single {
            org.spotube.spotube.modules.plugin
                .GitHubPluginRepository(get())
        }
        single {
            org.spotube.spotube.modules.update
                .ThemeUpdateService(get(), get(), get())
        } withOptions { createdAtStart() }

        // Downloads
        single {
            val pluginManager = get<PluginManager>()
            val offlineLyrics = get<OfflineLyricsStore>()
            DownloadManager(
                settingsRepository = get(),
                paths = get(),
                streamingUrlRepository = get(),
                httpClientFactory = get(),
                saveLyrics = { track, location, fileName, fileDurationMs ->
                    val lyrics = pluginManager.selectedLyricsPlugin.value?.use { lyricsAPI.getLyrics(track) }
                    if (lyrics != null) {
                        offlineLyrics.save(
                            OfflineLyrics(
                                trackId = track.id,
                                title = track.title,
                                artists = track.artists.map { it.name },
                                durationMs = track.durationMs,
                                location = location,
                                fileName = fileName,
                                lyrics = lyrics,
                                fileDurationMs = fileDurationMs,
                            ),
                        )
                    }
                    lyrics != null
                },
            ) {
                get<LocalMediaLibraryCoordinator>().scheduleRefresh(reason = "download_completed")
            }
        }
        single { OfflineLyricsStore(get<Paths>().getApplicationDataDirPath().toPath() / "offline_lyrics") }
        viewModelOf(::DownloadsViewModel)

        // Playlist
        singleOf(::PlaylistRepository)
        viewModel { (playlistId: String) ->
            PlaylistViewModel(
                collectionPlayback = get(),
                repository = get(),
                savedTracksRepository = get(),
                libraryRepository = get(),
                playbackHelper = get(),
                audioPlayerQueue = get(),
                blacklistRepository = get(),
                shareService = get(),
                downloadManager = get(),
                remotePlaybackController = get(),
                playlistTransferService = get(),
                playlistId = playlistId,
            )
        }
        viewModel { (playlistId: String) -> AddTracksToPlaylistViewModel(playlistId, get(), get()) }

        // Saved Tracks
        singleOf(::SavedTracksRepository)
        viewModel {
            SavedTracksViewModel(
                collectionPlayback = get(),
                repository = get(),
                playbackHelper = get(),
                audioPlayerQueue = get(),
                blacklistRepository = get(),
                libraryRepository = get(),
                shareService = get(),
                downloadManager = get(),
                remotePlaybackController = get(),
            )
        }

        // Artist
        singleOf(::ArtistRepository)
        viewModel { (artistId: String) ->
            ArtistViewModel(
                repository = get(),
                libraryRepository = get(),
                savedTracksRepository = get(),
                audioPlayerQueue = get(),
                blacklistRepository = get(),
                shareService = get(),
                downloadManager = get(),
                remotePlaybackController = get(),
                artistId = artistId,
            )
        }

        // Blacklist
        singleOf(::BlacklistRepository)
        viewModelOf(::BlacklistViewModel)
        viewModel { DevicesViewModel(get()) }
        viewModelOf(::RemoteControlViewModel)
        viewModelOf(::ConnectStatusViewModel)
        viewModelOf(::NetworkStatusViewModel)
        viewModel {
            JamViewModel(
                jamRoomService = get(),
                audioPlayer = get(),
                audioPlayerQueue = get(),
                shareService = get(),
                settingsProvider = get(),
            )
        }

        // Album
        singleOf(::AlbumRepository)
        viewModel { (albumId: String) ->
            AlbumViewModel(
                collectionPlayback = get(),
                repository = get(),
                savedTracksRepository = get(),
                playbackHelper = get(),
                libraryRepository = get(),
                audioPlayerQueue = get(),
                blacklistRepository = get(),
                shareService = get(),
                downloadManager = get(),
                remotePlaybackController = get(),
                albumId = albumId,
            )
        }

        // Lyrics
        viewModelOf(::LyricsViewModel)

        // Local playback proxy server
        single {
            CollectionPlaybackHelper(
                albumRepository = get(),
                playlistRepository = get(),
                savedTracksRepository = get(),
                artistRepository = get(),
                audioPlayerQueue = get(),
                blacklistRepository = get(),
                trackPreloader = get(),
            )
        }
        singleOf(::MatchedTracksRepository) { bind<TrackSourceRepository>() }
        single {
            StreamingUrlRepository(
                pluginManager = get(),
                audioPlayerQueue = get(),
                matchedTracksRepository = get(),
                settingsRepository = get(),
            )
        }
        singleOf(::CacheManager)
        singleOf(::AlternativeTracksRepository)
        singleOf(::LocalServer) withOptions {
            createdAtStart()
        }
        single { RemoteControlHandler(get(), get(), get(), get()) }
        single { RemoteControlClient(get()) }
        singleOf(::DeviceDiscoveryService)
        single { RemoteControlService(get(), get(), get()) } withOptions {
            createdAtStart()
        }
        single { RemotePlaybackController(get(), get(), get(), get(), get(), get()) }
        single { AppMessenger() }
        single { QueueUndo(get(), get()) }
        single { CollectionPlayback(get(), get(), get()) }
        single { TrackActionHandler(get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get()) }
        single { PlayerController(get(), get(), get(), get(), get()) }
        single { AppShortcuts(get(), get(), get(), get(), get()) }
        singleOf(::JamRoomClient)
        single {
            JamRoomService(get(), get(), get(), get())
        }
        singleOf(::AudioPlayerQueueRepository) { bind<QueueStateRepository>() }
        single<AudioPlayerQueue> {
            DeviceAudioPlayerQueue(get(), get(), get(), get(), get())
        }

        single { DiscordRpcService(get(), get()) } withOptions { createdAtStart() }
        single {
            org.spotube.spotube.core.audioplayer.equalizer
                .EqualizerService(get(), get(), get())
        } withOptions { createdAtStart() }
        single {
            org.spotube.spotube.core.audioplayer
                .VolumePersistenceService(get(), get())
        } withOptions { createdAtStart() }
        single {
            org.spotube.spotube.core.audioplayer.output
                .AudioOutputService(get(), get())
        } withOptions { createdAtStart() }
        single {
            org.spotube.spotube.core.audioplayer.TrackPreloader(
                audioPlayer = get(),
                queue = get(),
                streamingUrlRepository = get(),
            )
        } withOptions { createdAtStart() }
        single { TrackAnalysisRepository(get<Database>().trackAnalysisDataStore) }
        single { TrackAnalysisService(get(), get(), get(), get(), get(), get()) } withOptions { createdAtStart() }
        single { NormalizationService(get(), get(), get(), get()) } withOptions { createdAtStart() }
        single {
            CrossfadeService(get(), get(), hints = get<TrackAnalysisService>())
        } withOptions { createdAtStart() }
        single {
            PlaybackRecoveryService(
                audioPlayer = get(),
                networkMonitor = get(),
                invalidateStreamUrl = { get<StreamingUrlRepository>().invalidateCachedStreamUrl(it) },
            )
        } withOptions {
            createdAtStart()
            onClose { it?.dispose() }
        }
        single { NowPlayingDisplay(get(), get(), get()) }

        // JSON theme engine: live player facts for `ctx.player.*`
        single {
            org.spotube.spotube.core.ui.theming.engine
                .ThemeContextService(get())
        }
        single {
            org.spotube.spotube.core.ui.theming.engine
                .ThemeRuntime(get<SettingsRepository>(), get())
        }
        single {
            val paths = get<org.spotube.spotube.core.paths.Paths>()
            org.spotube.spotube.core.ui.theming.engine.ThemePackageRepository(
                dataDir = paths.getApplicationDataDirPath(),
                cacheDir = paths.getApplicationCacheDirPath(),
            )
        }

        // Listening history
        single { ListeningHistoryRepository(get<Database>().listeningHistoryDataStore) }
        single<CollectionDescriber> { LibraryCollectionDescriber(get(), get(), get(), get()) }
        single<RecentPlays> {
            RecentCollections(get(), get(), get(), get(), get(), get(), get<PluginManager>().metadataSource())
        }
        single { ListeningHistoryRecorder(get(), get(), get(), get(), get(), get()) } withOptions { createdAtStart() }

        // Scrobbling
        single { ScrobbleManager(get(), get(), get()) } withOptions { createdAtStart() }

        factory { (tag: String?) ->
            if (tag != null) {
                Logger.withTag(tag)
            } else {
                // Default logger if no tag is provided
                Logger
            }
        }
    }
