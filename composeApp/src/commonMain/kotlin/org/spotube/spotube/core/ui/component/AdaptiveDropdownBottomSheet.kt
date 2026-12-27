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

package org.spotube.spotube.core.ui.component

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.composeunstyled.AnchorAlignment
import com.composeunstyled.AnchorSide
import com.composeunstyled.SheetDetent
import com.composeunstyled.Text
import com.composeunstyled.currentWindowWidthBreakpoint
import com.composeunstyled.rememberModalBottomSheetState
import compose.icons.FeatherIcons
import compose.icons.feathericons.Check
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.adaptive.WindowBreakpoints
import org.spotube.millennium.composables.MillenniumDropdownMenu
import org.spotube.millennium.composables.MillenniumDropdownMenuContent
import org.spotube.millennium.composables.MillenniumDropdownMenuEmpty
import org.spotube.millennium.composables.MillenniumDropdownMenuFilter
import org.spotube.millennium.composables.MillenniumDropdownMenuHeader
import org.spotube.millennium.composables.MillenniumDropdownMenuItem
import org.spotube.millennium.composables.MillenniumDropdownMenuItemIcon
import org.spotube.millennium.composables.MillenniumDropdownMenuSeparator
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.millennium.composables.MillenniumListTile
import org.spotube.millennium.composables.MillenniumModalBottomSheet
import org.spotube.millennium.composables.MillenniumSeparator
import org.spotube.millennium.composables.MillenniumText
import org.spotube.millennium.composables.MillenniumTextField
import org.spotube.millennium.theme.MillenniumTheme
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.Iconsax3DotsMore
import org.spotube.spotube.resources.iconsax.IconsaxHeart
import org.spotube.spotube.resources.iconsax.IconsaxShare
import org.spotube.spotube.resources.iconsax.IconsaxTrash
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.accessibility_selected
import spotube.composeapp.generated.resources.common_no_results
import spotube.composeapp.generated.resources.search_filter_placeholder

data class AdaptiveMenuItem(
    val icon: ImageVector? = null,
    val label: String,
    val onClick: () -> Unit,
    val enabled: Boolean = true,
    val selected: Boolean = false,
    val dividerBefore: Boolean = false,
    val subtitle: String? = null,
    val leadingContent: (@Composable () -> Unit)? = null,
)

enum class HeaderDisplayMode {
    Always,
    OnlyInDropdown,
    OnlyInBottomSheet,
}

@Composable
fun AdaptiveDropdownBottomSheet(
    items: List<AdaptiveMenuItem>,
    trigger: @Composable (onClick: () -> Unit) -> Unit,
    modifier: Modifier = Modifier,
    menuMinWidth: Dp = 200.dp,
    side: AnchorSide = AnchorSide.Bottom,
    alignment: AnchorAlignment = AnchorAlignment.Start,
    header: @Composable (() -> Unit)? = null,
    headerDisplayMode: HeaderDisplayMode = HeaderDisplayMode.Always,
    filter: ((AdaptiveMenuItem, String) -> Boolean)? = null,
    menuMaxHeight: Dp? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    AdaptiveDropdownBottomSheet(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        items = items,
        trigger = trigger,
        modifier = modifier,
        menuMinWidth = menuMinWidth,
        side = side,
        alignment = alignment,
        header = header,
        headerDisplayMode = headerDisplayMode,
        filter = filter,
        menuMaxHeight = menuMaxHeight,
    )
}

/** Controlled variant for surfaces with more than one way to open the same menu. */
@Composable
fun AdaptiveDropdownBottomSheet(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    items: List<AdaptiveMenuItem>,
    trigger: @Composable (onClick: () -> Unit) -> Unit,
    modifier: Modifier = Modifier,
    menuMinWidth: Dp = 200.dp,
    side: AnchorSide = AnchorSide.Bottom,
    alignment: AnchorAlignment = AnchorAlignment.Start,
    header: @Composable (() -> Unit)? = null,
    headerDisplayMode: HeaderDisplayMode = HeaderDisplayMode.Always,
    filter: ((AdaptiveMenuItem, String) -> Boolean)? = null,
    passThroughOutsideClicks: Boolean = false,
    /** Height at which the dropdown starts to scroll; null uses the dropdown theme's. */
    menuMaxHeight: Dp? = null,
) {
    val isLargeScreen = currentWindowWidthBreakpoint() isAtLeast WindowBreakpoints.Medium

    Box(modifier = modifier) {
        if (isLargeScreen) {
            DesktopDropdownMenu(
                expanded = expanded,
                onExpandedChange = onExpandedChange,
                items = items,
                menuMinWidth = menuMinWidth,
                side = side,
                alignment = alignment,
                header =
                    if (header != null && (headerDisplayMode == HeaderDisplayMode.Always || headerDisplayMode == HeaderDisplayMode.OnlyInDropdown)) {
                        header
                    } else {
                        null
                    },
                filter = filter,
                passThroughOutsideClicks = passThroughOutsideClicks,
                menuMaxHeight = menuMaxHeight,
                trigger = { trigger { onExpandedChange(true) } },
            )
        } else {
            trigger { onExpandedChange(true) }
            var sheetMounted by remember { mutableStateOf(expanded) }
            if (expanded) sheetMounted = true
            if (sheetMounted) {
                AdaptiveBottomSheetContent(
                    visible = expanded,
                    onDismiss = { onExpandedChange(false) },
                    onHidden = { sheetMounted = false },
                    items = items,
                    header =
                        if (header != null && (headerDisplayMode == HeaderDisplayMode.Always || headerDisplayMode == HeaderDisplayMode.OnlyInBottomSheet)) {
                            header
                        } else {
                            null
                        },
                    filter = filter,
                )
            }
        }
    }
}

@Composable
private fun AdaptiveBottomSheetContent(
    visible: Boolean,
    onDismiss: () -> Unit,
    onHidden: () -> Unit,
    items: List<AdaptiveMenuItem>,
    header: @Composable (() -> Unit)?,
    filter: ((AdaptiveMenuItem, String) -> Boolean)? = null,
) {
    val hasSelection = items.any { it.selected }
    val hasLeading = items.any { it.icon != null || it.leadingContent != null }
    val queryState = rememberTextFieldState()
    LaunchedEffect(visible) { if (!visible) queryState.clearText() }
    val query = queryState.text.toString()
    val filteredItems =
        if (filter != null && query.isNotBlank()) {
            items.filter { filter(it, query) }
        } else {
            items
        }
    val sheetState =
        rememberModalBottomSheetState(
            initialDetent = SheetDetent.Hidden,
            detents = listOf(SheetDetent.Hidden, SheetDetent.FullyExpanded),
        )
    var wasExpanded by remember { mutableStateOf(false) }
    LaunchedEffect(visible) {
        sheetState.targetDetent = if (visible) SheetDetent.FullyExpanded else SheetDetent.Hidden
    }
    LaunchedEffect(sheetState.currentDetent) {
        if (sheetState.currentDetent != SheetDetent.Hidden) {
            wasExpanded = true
        } else if (wasExpanded) {
            wasExpanded = false
            if (visible) onDismiss()
            onHidden()
        }
    }
    MillenniumModalBottomSheet(
        state = sheetState,
        modifier = Modifier.statusBarsPadding(),
        contentPadding = PaddingValues(top = 10.dp, bottom = 8.dp),
        contentSpacing = 4.dp,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime)),
        ) {
            header?.invoke()

            if (filter != null) {
                Spacer(modifier = Modifier.height(8.dp))
                MillenniumTextField(
                    state = queryState,
                    label = "",
                    placeholder = stringResource(Res.string.search_filter_placeholder),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }

            val dropdownListState =
                androidx.compose.foundation.lazy
                    .rememberLazyListState()
            LazyColumn(
                state = dropdownListState,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .verticalScrollbar(dropdownListState)
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                items(count = filteredItems.size) { index ->
                    val item = filteredItems[index]

                    AdaptiveMenuTile(
                        item = item,
                        hasSelection = hasSelection,
                        hasLeading = hasLeading,
                        textStyle = AppTheme.typography.bodyLarge,
                        minimumHeight = 56.dp,
                        onClick = {
                            item.onClick()
                            onDismiss()
                        },
                    )
                }
            }
        }
    }
}

/** One menu row. The leading slot is always reserved when any sibling has an icon/leading content
 * (or a selection), so labels and icons stay aligned in a column. */
@Composable
private fun AdaptiveMenuTile(
    item: AdaptiveMenuItem,
    hasSelection: Boolean,
    hasLeading: Boolean,
    textStyle: androidx.compose.ui.text.TextStyle,
    minimumHeight: Dp,
    onClick: () -> Unit,
) {
    if (item.dividerBefore) {
        MillenniumSeparator(modifier = Modifier.padding(vertical = 4.dp))
    }
    val contentColor =
        if (item.enabled) {
            AppTheme.colors.onSurface
        } else {
            AppTheme.colors.onSurface.copy(alpha = 0.38f)
        }
    MillenniumListTile(
        title = { MillenniumText(item.label, style = textStyle, color = contentColor) },
        subtitle =
            item.subtitle?.let { subtitle ->
                {
                    MillenniumText(
                        subtitle,
                        style = AppTheme.typography.bodySmall,
                        color = AppTheme.colors.onSurfaceVariant,
                    )
                }
            },
        leading =
            when {
                item.leadingContent != null -> {
                    item.leadingContent
                }

                item.icon != null -> {
                    {
                        AppIcon(
                            imageVector = item.icon,
                            contentDescription = null,
                            modifier = Modifier.size(22.dp),
                            tint = contentColor,
                        )
                    }
                }

                item.selected -> {
                    {
                        AppIcon(
                            imageVector = FeatherIcons.Check,
                            contentDescription = stringResource(Res.string.accessibility_selected),
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }

                hasSelection || hasLeading -> {
                    { Spacer(modifier = Modifier.size(22.dp)) }
                }

                else -> {
                    null
                }
            },
        trailing =
            if (item.selected && (item.icon != null || item.leadingContent != null)) {
                {
                    AppIcon(
                        imageVector = FeatherIcons.Check,
                        contentDescription = stringResource(Res.string.accessibility_selected),
                        modifier = Modifier.size(22.dp),
                    )
                }
            } else {
                null
            },
        selected = item.selected,
        enabled = item.enabled,
        onClick = onClick,
        minimumHeight = minimumHeight,
    )
}

/** Desktop popup built from Millennium's dropdown bricks: native icons, descriptions,
 * selection indicator, separators and an optional search header. */
@Composable
private fun DesktopDropdownMenu(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    items: List<AdaptiveMenuItem>,
    menuMinWidth: Dp,
    side: AnchorSide,
    alignment: AnchorAlignment,
    header: @Composable (() -> Unit)?,
    filter: ((AdaptiveMenuItem, String) -> Boolean)?,
    passThroughOutsideClicks: Boolean = false,
    menuMaxHeight: Dp? = null,
    trigger: @Composable () -> Unit,
) {
    val queryState = rememberTextFieldState()
    LaunchedEffect(expanded) { if (!expanded) queryState.clearText() }
    val query = queryState.text.toString()
    val visibleItems =
        if (filter != null && query.isNotBlank()) {
            items.filter { filter(it, query) }
        } else {
            items
        }
    val hasLeading = items.any { it.icon != null || it.leadingContent != null }
    val iconSize = MillenniumTheme.dropdownMenuTheme.states.default.iconSize

    MillenniumDropdownMenu(
        expanded = expanded,
        onExpandedChange = onExpandedChange,
        side = side,
        alignment = alignment,
        minimumWidth = menuMinWidth,
        width = menuMinWidth,
        passThroughOutsideClicks = passThroughOutsideClicks,
        anchor = trigger,
    ) {
        if (header != null) {
            MillenniumDropdownMenuHeader(showDivider = filter == null) {
                header()
            }
        }
        if (filter != null) {
            MillenniumDropdownMenuHeader(showDivider = false) {
                MillenniumDropdownMenuFilter(
                    state = queryState,
                    placeholder = stringResource(Res.string.search_filter_placeholder),
                )
            }
        }
        val windowHeight =
            with(LocalDensity.current) {
                LocalWindowInfo.current.containerSize.height
                    .toDp()
            }
        MillenniumDropdownMenuContent(maximumHeight = menuMaxHeight?.coerceAtMost(windowHeight * 0.7f)) {
            if (visibleItems.isEmpty()) {
                MillenniumDropdownMenuEmpty(stringResource(Res.string.common_no_results))
            }
            visibleItems.forEach { item ->
                if (item.dividerBefore) MillenniumDropdownMenuSeparator()
                MillenniumDropdownMenuItem(
                    onClick = item.onClick,
                    enabled = item.enabled,
                    selected = item.selected,
                    leading =
                        item.leadingContent
                            ?: item.icon?.let { icon -> { MillenniumDropdownMenuItemIcon(icon) } }
                            ?: if (hasLeading) ({ Spacer(Modifier.size(iconSize)) }) else null,
                    description =
                        item.subtitle?.let { subtitle ->
                            { Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        },
                ) {
                    Text(item.label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Preview
@Composable
private fun AdaptiveDropdownBottomSheetPreview() {
    Box(modifier = Modifier.background(AppTheme.colors.background)) {
        AdaptiveDropdownBottomSheet(
            items =
                listOf(
                    AdaptiveMenuItem(
                        icon = Iconsax.IconsaxHeart,
                        label = "Favorite",
                        onClick = {},
                    ),
                    AdaptiveMenuItem(
                        icon = Iconsax.IconsaxShare,
                        label = "Share",
                        onClick = {},
                    ),
                    AdaptiveMenuItem(
                        icon = Iconsax.IconsaxTrash,
                        label = "Delete",
                        onClick = {},
                        enabled = false,
                    ),
                ),
            trigger = { onClick ->
                MillenniumIconButton(
                    onClick = onClick,
                    modifier =
                        Modifier
                            .size(32.dp)
                            .background(
                                color = AppTheme.colors.primary.copy(alpha = 0.1f),
                                shape = CircleShape,
                            ).clip(CircleShape),
                    style = MillenniumIconButtonStyle.Quiet,
                ) {
                    AppIcon(
                        imageVector = Iconsax.Iconsax3DotsMore,
                        contentDescription = null,
                        tint = AppTheme.colors.primary,
                    )
                }
            },
        )
    }
}
