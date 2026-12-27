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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composeunstyled.Text
import com.composeunstyled.currentWindowWidthBreakpoint
import kotlinx.coroutines.flow.distinctUntilChanged
import org.jetbrains.compose.resources.Font
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.spotube.millennium.adaptive.WindowBreakpoints
import org.spotube.millennium.composables.MillenniumButton
import org.spotube.millennium.composables.MillenniumButtonStyle
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.millennium.composables.MillenniumPullToRefreshBox
import org.spotube.millennium.theme.millenniumSurface
import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseGenre
import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseItem
import org.spotube.spotube.core.history.RecentCollection
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.core.ui.component.ApplicationMainBar
import org.spotube.spotube.core.ui.component.ErrorDisplay
import org.spotube.spotube.core.ui.component.FeaturedCarousel
import org.spotube.spotube.core.ui.component.dragScrollable
import org.spotube.spotube.core.ui.component.verticalScrollbar
import org.spotube.spotube.core.ui.misc.SkeletonTree
import org.spotube.spotube.core.ui.misc.TextWithShimmer
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.core.ui.theming.appBackground
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.DiscoverSlots
import org.spotube.spotube.core.ui.theming.engine.ScreensSlots
import org.spotube.spotube.modules.plugin.guard.MetadataPluginGuard
import org.spotube.spotube.modules.shell.ConnectStatusBanner
import org.spotube.spotube.modules.shell.LocalAppShellBottomInset
import org.spotube.spotube.modules.support.LocalSupportPrompt
import org.spotube.spotube.modules.tutorial.PluginTutorialTarget
import org.spotube.spotube.modules.tutorial.pluginTutorialTarget
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxBoxAdd
import org.spotube.spotube.resources.iconsax.IconsaxHeart2
import org.spotube.spotube.resources.iconsax.IconsaxMirrorScreenRegular
import org.spotube.spotube.resources.iconsax.IconsaxSoundTwotone
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.common_retry
import spotube.composeapp.generated.resources.cookie_regular
import spotube.composeapp.generated.resources.devices_title
import spotube.composeapp.generated.resources.home_empty_message
import spotube.composeapp.generated.resources.home_empty_title
import spotube.composeapp.generated.resources.home_genre_failed
import spotube.composeapp.generated.resources.home_load_more_failed
import spotube.composeapp.generated.resources.home_setup_failed
import spotube.composeapp.generated.resources.home_setup_failed_action
import spotube.composeapp.generated.resources.home_setup_failed_title
import spotube.composeapp.generated.resources.home_setup_install
import spotube.composeapp.generated.resources.home_setup_select
import spotube.composeapp.generated.resources.home_setup_title
import spotube.composeapp.generated.resources.jam_screen_title
import spotube.composeapp.generated.resources.media_preview_title
import spotube.composeapp.generated.resources.nav_home
import spotube.composeapp.generated.resources.no_metadata_plugin_action_install
import spotube.composeapp.generated.resources.no_metadata_plugin_action_select
import spotube.composeapp.generated.resources.support_button_label
import spotube.composeapp.generated.resources.welcome_app_name

/** What Home's content sends back. */
internal class HomeEvents(
    val onOpenRecent: (RecentCollection) -> Unit = {},
    val onToggleRecent: (RecentCollection) -> Unit = {},
    val onOpenFeatured: (FeaturedItem) -> Unit = {},
    val onToggleFeatured: (FeaturedItem) -> Unit = {},
    val onSelectGenre: (String) -> Unit = {},
    val onSeeAll: (HomeSection) -> Unit = {},
    val onRetry: () -> Unit = {},
    val onRetryGenre: () -> Unit = {},
    val onLoadMore: () -> Unit = {},
    val onOpenPlugins: () -> Unit = {},
    val onItemsVisible: (Int?, Int) -> Unit = { _, _ -> })

@Composable
fun HomeScreen(viewModel: HomeScreenViewModel) {
    // AppSidebar (which holds the Jam/Devices tabs) only appears at Expanded+; show the
    // top-bar actions whenever the sidebar is absent so Medium-width screens don't lose them (#3273).
    val isSmallScreen = currentWindowWidthBreakpoint() isBelow WindowBreakpoints.Expanded
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val events = remember(viewModel) {
        HomeEvents(
            onOpenRecent = viewModel::openRecent,
            onToggleRecent = viewModel::toggleRecent,
            onOpenFeatured = viewModel::openFeatured,
            onToggleFeatured = viewModel::toggleFeatured,
            onSelectGenre = viewModel::selectGenre,
            onSeeAll = viewModel::seeAll,
            onRetry = viewModel::retry,
            onRetryGenre = viewModel::retryGenre,
            onLoadMore = viewModel::loadMore,
            onOpenPlugins = viewModel::openPlugins,
            onItemsVisible = viewModel::onItemsVisible)
    }

    Column(Modifier.fillMaxSize().appBackground()) {
        HomeTopBar(isSmallScreen)
        Box(Modifier.fillMaxWidth().weight(1f)) {
            if (isSmallScreen) {
                MillenniumPullToRefreshBox(
                    isRefreshing = state.isRefreshing,
                    onRefresh = viewModel::refresh,
                    modifier = Modifier.fillMaxSize()
                ) {
                    HomeContent(state, events)
                }
            } else {
                HomeContent(state, events)
            }
        }
    }
}

@Composable
private fun HomeTopBar(isSmallScreen: Boolean) {
    val navigation = koinInject<NavigationCommands>()
    val openSupport = LocalSupportPrompt.current
    ApplicationMainBar(
        backButton = false,
        title = {
            if (isSmallScreen) {
                Text(
                    stringResource(Res.string.welcome_app_name),
                    style = AppTheme.typography.headlineLarge.copy(
                        fontFamily = FontFamily(Font(Res.font.cookie_regular, weight = FontWeight.Normal))),
                    color = AppTheme.colors.onSurface)
            } else {
                Text(stringResource(Res.string.nav_home))
            }
        },
        actions = { if (isSmallScreen) CompactActions(navigation, openSupport) })
    if (isSmallScreen) {
        ConnectStatusBanner(
            onOpenRemote = { navigation.navigateTo(Routes.RemoteControl) },
            onOpenJam = { navigation.navigateTo(Routes.Jam) })
    }
}

@Composable
private fun RowScope.CompactActions(navigation: NavigationCommands, openSupport: () -> Unit) {
    MillenniumIconButton(
        onClick = { navigation.navigateTo(Routes.Devices) },
        style = MillenniumIconButtonStyle.Quiet
    ) {
        AppIcon(Iconsax.IconsaxMirrorScreenRegular, stringResource(Res.string.devices_title))
    }
    MillenniumIconButton(
        onClick = { navigation.navigateTo(Routes.Jam) },
        style = MillenniumIconButtonStyle.Quiet
    ) {
        AppIcon(Iconsax.IconsaxSoundTwotone, stringResource(Res.string.jam_screen_title))
    }
    MillenniumIconButton(onClick = openSupport, style = MillenniumIconButtonStyle.Quiet) {
        AppIcon(Iconsax.IconsaxHeart2, stringResource(Res.string.support_button_label))
    }
}

/** [card] and [firstRun] are replaced by tests, which have no player or plugins behind them. */
@Composable
internal fun HomeContent(
    state: HomeUiState,
    events: HomeEvents,
    listState: LazyListState = rememberLazyListState(),
    firstRun: @Composable () -> Unit = { MetadataPluginGuard(showTopBar = false) {} },
    card: @Composable (MetadataBrowseItem, Modifier) -> Unit = { item, modifier -> BrowseItemCard(item, modifier) }
) {
    val recent = state.recent.orEmpty()
    val browse = state.browse
    if (browse is HomeBrowse.NoPlugin && !browse.didNotStart && recent.isEmpty()) {
        // Nothing of the user's to show yet: give the setup the whole page.
        if (state.recent != null) firstRun()
        return
    }

    LaunchedEffect(listState, events) {
        snapshotFlow { listState.layoutInfo.let { it.visibleItemsInfo.lastOrNull()?.index to it.totalItemsCount } }
            .distinctUntilChanged()
            .collect { (last, total) -> events.onItemsVisible(last, total) }
    }
    val shellBottomInset = LocalAppShellBottomInset.current
    val screen = AppComponents.slot(ScreensSlots.ScreenRoot)[AppState.Default]
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().verticalScrollbar(listState),
        contentPadding = PaddingValues(top = screen.topPadding, bottom = screen.bottomPadding + shellBottomInset),
        verticalArrangement = Arrangement.spacedBy(screen.sectionSpacing)
    ) {
        if (recent.isNotEmpty()) {
            item(key = "recent") { RecentGrid(recent, events.onOpenRecent, events.onToggleRecent) }
        }
        when (browse) {
            HomeBrowse.Loading -> items(SKELETON_ROWS) { RowSkeleton() }
            is HomeBrowse.NoPlugin -> item(key = "setup") { SetupCard(browse, events.onOpenPlugins) }
            is HomeBrowse.Error -> item(key = "error") { ErrorDisplay(browse.message, events.onRetry) }
            is HomeBrowse.Data -> browseRows(browse, events, card)
        }
    }
}

private fun LazyListScope.browseRows(
    data: HomeBrowse.Data,
    events: HomeEvents,
    card: @Composable (MetadataBrowseItem, Modifier) -> Unit
) {
    if (data.featured.isEmpty() && data.genres.isEmpty()) {
        item(key = "empty") { NoticeCard(Res.string.home_empty_title, Res.string.home_empty_message) }
        return
    }
    val carousel: () -> Unit = {
        item(key = "carousel") { FeaturedCarousel(data.featured, events.onOpenFeatured, events.onToggleFeatured) }
    }
    if (data.carouselAfter == 0 && data.featured.isNotEmpty()) carousel()
    if (data.genres.size > 1) {
        item(key = "genres") { GenreTabs(data.genres, data.selectedGenreId, events.onSelectGenre) }
    }
    val sections = data.sections
    when {
        data.genreError != null -> item(key = "genre-error") {
            RetryLine(stringResource(Res.string.home_genre_failed), events.onRetryGenre)
        }
        sections == null -> items(SKELETON_ROWS) { RowSkeleton() }
        else -> sections.forEachIndexed { index, section ->
            item(key = section.key) {
                CardRow(
                    title = section.title,
                    items = section.items,
                    subtitle = section.description,
                    onSeeAll = if (section.seeAll == null) null else ({ events.onSeeAll(section) }),
                    card = card)
            }
            if (data.carouselAfter == index + 1) carousel()
        }
    }
    if (data.isLoadingMore) item(key = "more") { RowSkeleton() }
    if (data.loadMoreFailed) item(key = "more-failed") { LoadMoreFailed(events.onLoadMore) }
}

@Composable
private fun GenreTabs(genres: List<MetadataBrowseGenre>, selectedGenreId: String?, onSelect: (String) -> Unit) {
    val rowState = rememberLazyListState()
    val look = AppComponents.slot(DiscoverSlots.GenreTabs)[AppState.Default]
    LazyRow(
        state = rowState,
        modifier = Modifier.dragScrollable(rowState).selectableGroup(),
        contentPadding = look.padding,
        horizontalArrangement = Arrangement.spacedBy(look.spacing)
    ) {
        items(genres) { genre ->
            val isSelected = genre.id == selectedGenreId
            MillenniumButton(
                onClick = { onSelect(genre.id) },
                modifier = Modifier.semantics { selected = isSelected },
                style = if (isSelected) MillenniumButtonStyle.Primary else MillenniumButtonStyle.Secondary
            ) { Text(genre.name) }
        }
    }
}

@Composable
private fun SetupCard(state: HomeBrowse.NoPlugin, onOpenPlugins: () -> Unit) {
    val (title, message) = when {
        state.didNotStart -> Res.string.home_setup_failed_title to Res.string.home_setup_failed
        state.hasInstalledPlugins -> Res.string.home_setup_title to Res.string.home_setup_select
        else -> Res.string.home_setup_title to Res.string.home_setup_install
    }
    NoticeCard(title, message) {
        MillenniumButton(
            onClick = onOpenPlugins,
            modifier = Modifier.pluginTutorialTarget(PluginTutorialTarget.OPEN_PLUGINS_BUTTON)
        ) {
            Text(stringResource(when {
                state.didNotStart -> Res.string.home_setup_failed_action
                state.hasInstalledPlugins -> Res.string.no_metadata_plugin_action_select
                else -> Res.string.no_metadata_plugin_action_install
            }))
        }
    }
}

@Composable
private fun NoticeCard(
    title: StringResource,
    message: StringResource,
    action: (@Composable () -> Unit)? = null
) {
    val look = AppComponents.slot(DiscoverSlots.SetupCard)[AppState.Default]
    val isNarrow = currentWindowWidthBreakpoint() isBelow WindowBreakpoints.Medium
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = look.margin)
            .millenniumSurface(
                background = look.background, shape = look.shape,
                borderColor = look.borderColor, borderWidth = look.borderWidth)
            .padding(look.padding),
        verticalAlignment = if (isNarrow) Alignment.Top else Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(look.spacing)
    ) {
        AppIcon(Iconsax.IconsaxBoxAdd, null, modifier = Modifier.size(look.iconSize), tint = look.iconTint)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(look.spacing)) {
            Column(verticalArrangement = Arrangement.spacedBy(look.textSpacing)) {
                Text(stringResource(title), style = look.titleStyle)
                Text(stringResource(message), style = look.descriptionStyle)
            }
            if (isNarrow) action?.invoke()
        }
        if (!isNarrow) action?.invoke()
    }
}

@Composable
private fun RowSkeleton() {
    val header = AppComponents.slot(ScreensSlots.SectionHeader)[AppState.Default]
    SkeletonTree(true) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(header.spacing)) {
            TextWithShimmer(
                text = stringResource(Res.string.media_preview_title),
                style = header.titleStyle,
                modifier = Modifier.padding(horizontal = header.horizontalPadding))
            LazyRow(
                contentPadding = PaddingValues(horizontal = header.horizontalPadding),
                horizontalArrangement = Arrangement.spacedBy(header.itemSpacing),
                userScrollEnabled = false
            ) {
                items(SKELETON_CARDS) { CardSkeleton(Modifier) }
            }
        }
    }
}

@Composable
internal fun LoadMoreFailed(onRetry: () -> Unit) =
    RetryLine(stringResource(Res.string.home_load_more_failed), onRetry)

/** A failure that only concerns part of a page: one line, and a way to try again. */
@Composable
internal fun RetryLine(message: String, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    val look = AppComponents.slot(DiscoverSlots.BrowseGrid)[AppState.Default]
    Row(
        modifier.fillMaxWidth().padding(horizontal = look.padding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(look.statusSpacing, Alignment.CenterHorizontally)
    ) {
        Text(message, style = look.statusStyle)
        MillenniumButton(onClick = onRetry, style = MillenniumButtonStyle.Secondary) {
            Text(stringResource(Res.string.common_retry))
        }
    }
}

private const val SKELETON_ROWS = 3
private const val SKELETON_CARDS = 8
