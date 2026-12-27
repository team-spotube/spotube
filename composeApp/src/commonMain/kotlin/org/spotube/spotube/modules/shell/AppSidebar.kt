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

package org.spotube.spotube.modules.shell

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import com.composeunstyled.LocalTextStyle
import com.composeunstyled.Text
import org.jetbrains.compose.resources.Font
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import org.spotube.millennium.composables.LocalMillenniumSidebar
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.millennium.composables.MillenniumSidebar
import org.spotube.millennium.composables.MillenniumSidebarContent
import org.spotube.millennium.composables.MillenniumSidebarFooter
import org.spotube.millennium.composables.MillenniumSidebarHeader
import org.spotube.millennium.composables.MillenniumSidebarItem
import org.spotube.millennium.composables.MillenniumSidebarTrigger
import org.spotube.millennium.composables.MillenniumTooltip
import org.spotube.millennium.theme.MillenniumControlState
import org.spotube.millennium.theme.MillenniumTheme
import org.spotube.spotube.core.navigation.NavigationState
import org.spotube.spotube.core.navigation.Navigator
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.DesktopSlots
import org.spotube.spotube.modules.shell.desktop.DesktopShellState
import org.spotube.spotube.modules.shell.desktop.SidebarCollection
import org.spotube.spotube.modules.shell.desktop.SidebarLibraryHeading
import org.spotube.spotube.modules.shell.desktop.SidebarLibraryList
import org.spotube.spotube.modules.shell.desktop.SidebarLibraryViewModel
import org.spotube.spotube.modules.shell.desktop.sidebarKeyOf
import org.spotube.spotube.modules.support.LocalSupportPrompt
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxHeart2
import org.spotube.spotube.resources.iconsax.IconsaxSetting2
import org.spotube.spotube.resources.iconsax.IconsaxSidebarLeftBroken
import org.spotube.spotube.resources.iconsax.IconsaxSidebarRightBroken
import org.spotube.spotube.sidebarFooterTabs
import org.spotube.spotube.sidebarTabs
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.cookie_regular
import spotube.composeapp.generated.resources.settings_screen_title
import spotube.composeapp.generated.resources.shell_sidebar_toggle_content_description
import spotube.composeapp.generated.resources.support_button_label

/**
 * The scrolling part of the sidebar. Millennium draws its scrollbar even when there is nothing to
 * scroll, so it is only asked for when [content] is taller than the room it has.
 */
@Composable
internal fun ColumnScope.SidebarMenuArea(content: @Composable ColumnScope.() -> Unit) {
    var availableHeight by remember { mutableIntStateOf(0) }
    var contentHeight by remember { mutableIntStateOf(0) }
    val padding =
        MillenniumTheme.sidebarTheme.content
            .resolve(MillenniumControlState.Default)
            .contentPadding
    val paddingHeight =
        with(LocalDensity.current) {
            padding.calculateTopPadding().roundToPx() + padding.calculateBottomPadding().roundToPx()
        }
    val overflows = availableHeight > 0 && contentHeight + paddingHeight > availableHeight
    MillenniumSidebarContent(
        modifier = Modifier.onSizeChanged { availableHeight = it.height },
        contentPadding = padding,
        contentSpacing = 0.dp,
        // null: the theme may still turn it off.
        showScrollbar = if (overflows) null else false,
    ) {
        Column(Modifier.fillMaxWidth().onSizeChanged { contentHeight = it.height }, content = content)
    }
}

@Composable
fun AppSidebar(
    navigator: Navigator,
    navigationState: NavigationState,
    modifier: Modifier = Modifier,
    shell: DesktopShellState = koinInject(),
    libraryViewModel: SidebarLibraryViewModel = koinViewModel(),
    connectStatusViewModel: ConnectStatusViewModel = koinViewModel(),
) {
    val connectStatus by connectStatusViewModel.uiState.collectAsStateWithLifecycle()
    val shellState by shell.uiState.collectAsStateWithLifecycle()
    val library by libraryViewModel.items.collectAsStateWithLifecycle()
    AppSidebarContent(
        expanded = shellState.layout.sidebarExpanded,
        onExpandedChange = shell::setSidebarExpanded,
        topLevelRoute = navigationState.topLevelRoute,
        currentRoute = navigationState.backStacks[navigationState.topLevelRoute]?.lastOrNull(),
        library = library,
        remoteStatus = connectStatus.remote?.let { remoteStatusLabel(it) },
        jamStatus = connectStatus.jam?.let { jamStatusLabel(it) },
        onNavigate = { route ->
            // Also when that page is already open, underneath.
            shell.onNavigated()
            navigator.navigate(route)
        },
        onSupport = LocalSupportPrompt.current,
        onOpen = libraryViewModel::open,
        onTogglePin = libraryViewModel::togglePin,
        onTogglePlayback = libraryViewModel::togglePlayback,
        modifier = modifier,
    )
}

@Composable
internal fun AppSidebarContent(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    topLevelRoute: NavKey,
    currentRoute: NavKey?,
    library: List<SidebarCollection>,
    remoteStatus: String?,
    jamStatus: String?,
    onNavigate: (Routes) -> Unit,
    onSupport: () -> Unit,
    onOpen: (SidebarCollection) -> Unit,
    onTogglePin: (SidebarCollection) -> Unit,
    onTogglePlayback: (SidebarCollection) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Exactly one thing is marked as open: a listed playlist or album, a footer page, or the section it is under.
    val selectedKey = sidebarKeyOf(currentRoute)?.takeIf { key -> library.any { it.key == key } }
    val footerRoute = sidebarFooterTabs.firstOrNull { it.route == currentRoute }?.route
    val contentPadding =
        MillenniumTheme.sidebarTheme.content
            .resolve(MillenniumControlState.Default)
            .contentPadding

    val section = AppComponents.slot(DesktopSlots.SidebarLibrarySection)[AppState.Default]
    val density = LocalDensity.current
    var isShort by remember { mutableStateOf(false) }

    MillenniumSidebar(
        modifier = modifier.onSizeChanged { isShort = with(density) { it.height.toDp() } < section.compactFooterBelow },
        collapsed = !expanded,
        shape = RectangleShape,
        onCollapsedChange = { onExpandedChange(!it) },
    ) {
        MillenniumSidebarHeader {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = if (expanded) Arrangement.SpaceBetween else Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AnimatedVisibility(visible = expanded, enter = fadeIn(), exit = fadeOut()) {
                    Text(
                        text = "Spotube",
                        style =
                            AppTheme.typography.headlineLarge.copy(
                                fontFamily =
                                    FontFamily(
                                        listOf(Font(Res.font.cookie_regular, weight = FontWeight.Normal)),
                                    ),
                            ),
                        color = AppTheme.colors.onSurface,
                    )
                }
                MillenniumSidebarTrigger {
                    MillenniumIconButton(
                        if (it.collapsed) Iconsax.IconsaxSidebarRightBroken else Iconsax.IconsaxSidebarLeftBroken,
                        contentDescription = stringResource(Res.string.shell_sidebar_toggle_content_description),
                        style = MillenniumIconButtonStyle.Quiet,
                        onClick = { it.toggle() },
                    )
                }
            }
        }
        Column(Modifier.fillMaxWidth().padding(contentPadding)) {
            sidebarTabs.forEach { tab ->
                SidebarNavItem(
                    icon = tab.icon,
                    title = stringResource(tab.title),
                    selected = topLevelRoute == tab.route && selectedKey == null && footerRoute == null,
                    onClick = { onNavigate(tab.route) },
                )
            }
        }
        if (expanded && library.isNotEmpty()) {
            Box(Modifier.padding(start = contentPadding.calculateStartPadding(LocalLayoutDirection.current), top = section.topSpacing)) {
                SidebarLibraryHeading()
            }
        }
        SidebarMenuArea {
            SidebarLibraryList(library, selectedKey, collapsed = !expanded, onOpen, onTogglePin, onTogglePlayback)
        }
        // Compact the footer chrome only (padding + gap between items); items keep their size.
        MillenniumSidebarFooter(
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
            contentSpacing = 2.dp,
        ) {
            val entries =
                footerEntries(
                    footerRoute,
                    remoteStatus,
                    jamStatus,
                    isSettings = topLevelRoute == Routes.Settings && selectedKey == null && footerRoute == null,
                    onNavigate,
                    onSupport,
                )
            if (expanded && isShort) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    entries.forEach { FooterIcon(it) }
                }
            } else {
                entries.forEach { SidebarNavItem(it.icon, it.title, it.selected, it.onClick, it.status) }
            }
        }
    }
}

private class FooterEntry(
    val icon: ImageVector,
    val title: String,
    val selected: Boolean,
    val status: String?,
    val onClick: () -> Unit,
)

@Composable
private fun footerEntries(
    footerRoute: Routes?,
    remoteStatus: String?,
    jamStatus: String?,
    isSettings: Boolean,
    onNavigate: (Routes) -> Unit,
    onSupport: () -> Unit,
): List<FooterEntry> =
    sidebarFooterTabs.map { tab ->
        FooterEntry(
            tab.icon,
            stringResource(tab.title),
            selected = footerRoute == tab.route,
            status = if (tab.route == Routes.Devices) remoteStatus else jamStatus,
            onClick = { onNavigate(tab.route) },
        )
    } +
        listOf(
            FooterEntry(Iconsax.IconsaxHeart2, stringResource(Res.string.support_button_label), selected = false, status = null, onSupport),
            FooterEntry(
                Iconsax.IconsaxSetting2,
                stringResource(Res.string.settings_screen_title),
                isSettings,
                status = null,
                onClick = { onNavigate(Routes.Settings) },
            ),
        )

@Composable
private fun FooterIcon(entry: FooterEntry) {
    val label = listOfNotNull(entry.title, entry.status).joinToString(", ")
    val row = AppComponents.slot(DesktopSlots.SidebarLibraryRow)[if (entry.selected) AppState.Selected else AppState.Default]
    MillenniumTooltip(label) {
        MillenniumIconButton(
            onClick = entry.onClick,
            style = MillenniumIconButtonStyle.Quiet,
            background = row.background,
            modifier = Modifier.semantics { selected = entry.selected },
        ) {
            Box {
                AppIcon(entry.icon, contentDescription = label)
                if (entry.status != null) LiveDot(Modifier.align(Alignment.TopEnd).offset(x = 3.dp, y = (-3).dp))
            }
        }
    }
}

@Composable
private fun SidebarNavItem(
    icon: ImageVector,
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    /** Live status (e.g. "Playing on Krtx"); when set the row gets a dot and a second line. */
    status: String? = null,
) {
    if (status != null) {
        LiveSidebarNavItem(icon, title, status, selected, onClick)
        return
    }
    MillenniumSidebarItem(
        label = title,
        onClick = onClick,
        selected = selected,
        contentDescription = title,
        icon = icon,
    )
}

@Composable
private fun LiveSidebarNavItem(
    icon: ImageVector,
    title: String,
    status: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    MillenniumSidebarItem(
        onClick = onClick,
        selected = selected,
        contentDescription = "$title, $status",
    ) {
        // Match the text overload's icon metrics so live rows line up with their siblings.
        val metrics = MillenniumTheme.sidebarTheme.item.resolve(MillenniumControlState.Default)
        val contentColor = LocalTextStyle.current.color
        Box {
            AppIcon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(metrics.iconSize),
            )
            LiveDot(Modifier.align(Alignment.TopEnd).offset(x = 3.dp, y = (-3).dp))
        }
        if (LocalMillenniumSidebar.current?.collapsed != true) {
            Spacer(Modifier.width(metrics.iconLabelSpacing))
            Column(Modifier.weight(1f)) {
                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    text = status,
                    style = AppTheme.typography.labelSmall,
                    color = contentColor.copy(alpha = 0.7f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
