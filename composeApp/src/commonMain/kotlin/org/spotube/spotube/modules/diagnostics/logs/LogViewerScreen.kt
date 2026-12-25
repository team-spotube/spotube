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

package org.spotube.spotube.modules.diagnostics.logs

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.touchlab.kermit.Severity
import com.composeunstyled.Text
import compose.icons.FeatherIcons
import compose.icons.feathericons.AlertCircle
import compose.icons.feathericons.Copy
import io.github.vinceglb.filekit.dialogs.FileKitDialogSettings
import io.github.vinceglb.filekit.dialogs.compose.rememberFileSaverLauncher
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.composables.MillenniumAlertDialog
import org.spotube.millennium.composables.MillenniumButton
import org.spotube.millennium.composables.MillenniumButtonStyle
import org.spotube.millennium.composables.MillenniumCircularProgress
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.millennium.composables.MillenniumSeparator
import org.spotube.millennium.composables.MillenniumTextField
import org.spotube.millennium.composables.MillenniumTooltip
import org.spotube.spotube.core.diagnostics.SessionEnd
import org.spotube.spotube.core.ui.component.AdaptiveDropdownBottomSheet
import org.spotube.spotube.core.ui.component.AdaptiveMenuItem
import org.spotube.spotube.core.ui.component.ApplicationMainBar
import org.spotube.spotube.core.ui.component.verticalScrollbar
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.modules.shell.LocalAppShellBottomInset
import org.spotube.spotube.modules.shell.LocalAppShellViewModel
import org.spotube.spotube.modules.shell.LocalAppSnackbarHostState
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.Iconsax3DotsMore
import org.spotube.spotube.resources.iconsax.IconsaxArrowDown4
import org.spotube.spotube.resources.iconsax.IconsaxDocumentDownload
import org.spotube.spotube.resources.iconsax.IconsaxDocumentText
import org.spotube.spotube.resources.iconsax.IconsaxShare
import org.spotube.spotube.resources.iconsax.IconsaxTrash
import spotube.composeapp.generated.resources.*

@Composable
fun LogViewerScreen(viewModel: LogViewerViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current
    val snackbarHostState = LocalAppSnackbarHostState.current
    val fileSaver = rememberFileSaverLauncher(
        dialogSettings = FileKitDialogSettings.createDefault(),
        onError = { viewModel.onSaveDialogFailed() },
        onResult = viewModel::onSaveFileSelected)

    LaunchedEffect(viewModel) {
        viewModel.saveRequests.collect { request ->
            fileSaver.launch(suggestedName = request.suggestedName, defaultExtension = request.extension)
        }
    }
    LaunchedEffect(viewModel, clipboard) {
        viewModel.copyRequests.collect { clipboard.setText(AnnotatedString(it)) }
    }
    LaunchedEffect(viewModel, snackbarHostState) {
        viewModel.messages.collect { snackbarHostState?.showSnackbar(it) }
    }

    // Next to the sidebar the player has its own place below, so nothing covers the list there
    val shellInset = if (LocalAppShellViewModel.current?.useSidebar() == true) 0.dp else LocalAppShellBottomInset.current
    CompositionLocalProvider(LocalAppShellBottomInset provides shellInset) {
        // The screen's own width counts: next to the sidebar it has much less room than the window
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val isWide = maxWidth >= WIDE_LAYOUT
            Column(Modifier.fillMaxSize()) {
                ApplicationMainBar(
                    title = { Text(stringResource(Res.string.logs_title)) },
                    subtitle = { if (!isWide) SessionSubtitle(state) },
                    actions = { LogBarActions(state, viewModel, isWide) })
                LogViewerContent(state, viewModel.searchState, viewModel, isWide, Modifier.weight(1f))
            }
        }
    }

    if (state.isConfirmingClear) {
        MillenniumAlertDialog(
            visible = true,
            onDismissRequest = viewModel::cancelClear,
            title = { Text(stringResource(Res.string.logs_clear_title)) },
            description = { Text(stringResource(Res.string.logs_clear_message)) }
        ) {
            MillenniumButton(onClick = viewModel::cancelClear, style = MillenniumButtonStyle.Secondary) {
                Text(stringResource(Res.string.common_cancel))
            }
            MillenniumButton(onClick = viewModel::clear, style = MillenniumButtonStyle.Danger) {
                Text(stringResource(Res.string.logs_clear_confirm))
            }
        }
    }
}

@Composable
internal fun LogViewerContent(
    state: LogViewerUiState,
    searchState: TextFieldState,
    viewModel: LogViewerViewModel,
    isWide: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = if (isWide) 16.dp else 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (isWide) WideToolbar(state, searchState, viewModel) else CompactToolbar(state, searchState, viewModel)
        }
        MillenniumSeparator()
        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            when {
                state.isLoading -> MillenniumCircularProgress(size = 40.dp)
                !state.hasEntries -> LogMessage(Res.string.logs_empty_title, Res.string.logs_empty_message)
                state.rows.isEmpty() -> LogMessage(Res.string.logs_no_match_title, Res.string.logs_no_match_message) {
                    MillenniumButton(onClick = viewModel::clearFilters, style = MillenniumButtonStyle.Secondary) {
                        Text(stringResource(Res.string.logs_clear_filters))
                    }
                }
                // Another session starts with its own scroll position
                else -> key(state.selected?.id) {
                    LogList(
                        state = state,
                        isWide = isWide,
                        onToggle = viewModel::toggleExpanded,
                        onCopy = viewModel::copyEntry,
                        onFollowingChange = viewModel::setFollowing)
                }
            }
        }
    }
}

private val WIDE_LAYOUT = 840.dp

// Toolbar

/** In the title bar, where they cost no height. */
@Composable
internal fun LogBarActions(state: LogViewerUiState, viewModel: LogViewerViewModel, isWide: Boolean) {
    val actions = logActions(state, viewModel)
    if (isWide) {
        actions.forEach { action ->
            ToolbarButton(
                onClick = action.onClick,
                enabled = action.enabled,
                loading = action.loading,
                style = MillenniumButtonStyle.Quiet) {
                AppIcon(action.icon, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(stringResource(action.label), maxLines = 1)
            }
        }
        ReportButton(Res.string.logs_action_report, viewModel::reportProblem)
    } else {
        ReportButton(Res.string.logs_action_report_short, viewModel::reportProblem)
        MoreMenu(actions)
    }
}

/** Which session is shown, as its picker is behind the filters on small screens. */
@Composable
internal fun SessionSubtitle(state: LogViewerUiState) {
    val session = state.selected ?: return
    val end = session.end.labelResource?.let { stringResource(it) }
    Text(
        if (session.isLive && end != null) end else listOfNotNull(session.startedAt, end).joinToString(" · "),
        color = if (session.end.isProblem) AppTheme.colors.error else AppTheme.colors.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis)
}

@Composable
private fun WideToolbar(state: LogViewerUiState, searchState: TextFieldState, viewModel: LogViewerViewModel) {
    ToolbarRow {
        SessionPicker(state, onSelect = viewModel::selectSession)
        SearchField(searchState, Modifier.weight(1f))
        LevelMenu(state.filter, onSelect = viewModel::setLevel)
        TagMenu(state, viewModel)
    }
}

@Composable
private fun CompactToolbar(state: LogViewerUiState, searchState: TextFieldState, viewModel: LogViewerViewModel) {
    ToolbarRow {
        SearchField(searchState, Modifier.weight(1f))
        ToolbarButton(
            onClick = viewModel::toggleFilters,
            style = if (state.filter.isNarrowed) MillenniumButtonStyle.Primary else MillenniumButtonStyle.Secondary) {
            Text(stringResource(Res.string.logs_filters), maxLines = 1)
            AppIcon(
                Iconsax.IconsaxArrowDown4,
                contentDescription = null,
                modifier = Modifier.size(16.dp).rotate(if (state.showFilters) 180f else 0f))
        }
    }
    if (state.showFilters) {
        SessionPicker(state, viewModel::selectSession, Modifier.fillMaxWidth())
        ToolbarRow {
            Box(Modifier.weight(1f)) { LevelMenu(state.filter, viewModel::setLevel, Modifier.fillMaxWidth()) }
            Box(Modifier.weight(1f)) { TagMenu(state, viewModel, Modifier.fillMaxWidth()) }
        }
    }
}

@Composable
private fun ToolbarRow(content: @Composable RowScope.() -> Unit) =
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically, content)

private class LogAction(
    val icon: ImageVector,
    val label: StringResource,
    val onClick: () -> Unit,
    val enabled: Boolean,
    val loading: Boolean = false,
)

private fun logActions(state: LogViewerUiState, viewModel: LogViewerViewModel): List<LogAction> = listOfNotNull(
    LogAction(FeatherIcons.Copy, Res.string.logs_action_copy, viewModel::copyShown, enabled = state.rows.isNotEmpty()),
    LogAction(
        Iconsax.IconsaxDocumentDownload, Res.string.logs_action_save, viewModel::save,
        enabled = state.canExport, loading = state.exporting == LogExport.Save),
    if (!state.canShare) null else LogAction(
        Iconsax.IconsaxShare, Res.string.logs_action_share, viewModel::share,
        enabled = state.canExport, loading = state.exporting == LogExport.Share),
    LogAction(Iconsax.IconsaxTrash, Res.string.logs_action_clear, viewModel::askToClear, enabled = state.sessions.isNotEmpty()))

@Composable
private fun ToolbarButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    style: MillenniumButtonStyle = MillenniumButtonStyle.Secondary,
    content: @Composable RowScope.() -> Unit,
) = MillenniumButton(
    onClick = onClick,
    modifier = modifier,
    enabled = enabled,
    loading = loading,
    minSize = DpSize(0.dp, 36.dp),
    padding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
    style = style) {
    // A row of its own, so that long labels can give way to the icons next to them
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = content)
}

@Composable
private fun ReportButton(label: StringResource, onClick: () -> Unit) {
    ToolbarButton(onClick = onClick, style = MillenniumButtonStyle.Primary) {
        AppIcon(FeatherIcons.AlertCircle, contentDescription = null, modifier = Modifier.size(16.dp))
        Text(stringResource(label), maxLines = 1)
    }
}

@Composable
private fun MoreMenu(actions: List<LogAction>) {
    AdaptiveDropdownBottomSheet(
        items = actions.map {
            AdaptiveMenuItem(icon = it.icon, label = stringResource(it.label), onClick = it.onClick, enabled = it.enabled)
        },
        trigger = { open ->
            TooltipIconButton(Iconsax.Iconsax3DotsMore, stringResource(Res.string.logs_action_more), open)
        })
}

@Composable
private fun TooltipIconButton(icon: ImageVector, label: String, onClick: () -> Unit, iconSize: Dp = 20.dp, modifier: Modifier = Modifier) {
    MillenniumTooltip(text = label) {
        MillenniumIconButton(onClick = onClick, modifier = modifier, style = MillenniumIconButtonStyle.Quiet) {
            AppIcon(icon, contentDescription = label, modifier = Modifier.size(iconSize))
        }
    }
}

@Composable
private fun SearchField(state: TextFieldState, modifier: Modifier) {
    MillenniumTextField(
        state = state,
        placeholder = stringResource(Res.string.logs_search_placeholder),
        minimumHeight = 36.dp,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
        modifier = modifier)
}

@Composable
private fun SessionPicker(state: LogViewerUiState, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    val selected = state.selected ?: return
    AdaptiveDropdownBottomSheet(
        items = state.sessions.map { session ->
            AdaptiveMenuItem(
                label = session.startedAt,
                subtitle = session.end.labelResource?.let { stringResource(it) },
                leadingContent = {
                    AppIcon(
                        imageVector = if (session.end.isProblem) FeatherIcons.AlertCircle else Iconsax.IconsaxDocumentText,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = if (session.end.isProblem) AppTheme.colors.error else AppTheme.colors.onSurfaceVariant)
                },
                selected = session.id == selected.id,
                onClick = { onSelect(session.id) })
        },
        menuMinWidth = 280.dp,
        trigger = { open ->
            ToolbarButton(onClick = open, modifier = modifier) {
                if (selected.isLive) {
                    Text(stringResource(Res.string.logs_session_current), maxLines = 1, overflow = TextOverflow.Ellipsis)
                } else {
                    Text(selected.startedAt, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    selected.end.labelResource?.let { SessionBadge(stringResource(it), selected.end.isProblem) }
                }
                DropdownArrow(Res.string.logs_choose_session)
            }
        })
}

@Composable
private fun SessionBadge(text: String, isProblem: Boolean) {
    val color = if (isProblem) AppTheme.colors.error else AppTheme.colors.primary
    Text(
        text = text,
        style = AppTheme.typography.labelSmall,
        color = color,
        maxLines = 1,
        modifier = Modifier
            .background(color.copy(alpha = 0.14f), AppTheme.shapes.small)
            .padding(horizontal = 6.dp, vertical = 2.dp))
}

@Composable
private fun DropdownArrow(description: StringResource) {
    AppIcon(Iconsax.IconsaxArrowDown4, contentDescription = stringResource(description), modifier = Modifier.size(16.dp))
}

/** How a launch ended, if that is worth a badge. "Crashed" is only for sessions with a crash report. */
private val SessionEnd.labelResource: StringResource?
    get() = when (this) {
        SessionEnd.Running -> Res.string.logs_session_current
        SessionEnd.Crashed -> Res.string.logs_session_crashed
        SessionEnd.Unexpected -> Res.string.logs_session_unexpected
        SessionEnd.Clean, SessionEnd.Background -> null
    }

private val SessionEnd.isProblem: Boolean get() = this == SessionEnd.Crashed || this == SessionEnd.Unexpected

@Composable
private fun LevelMenu(filter: LogFilter, onSelect: (LogLevelFilter) -> Unit, modifier: Modifier = Modifier) {
    AdaptiveDropdownBottomSheet(
        items = LogLevelFilter.entries.map { level ->
            AdaptiveMenuItem(
                label = stringResource(level.labelResource),
                selected = level == filter.level,
                onClick = { onSelect(level) })
        },
        trigger = { open ->
            FilterButton(
                label = stringResource(filter.level.labelResource),
                description = Res.string.logs_filter_level,
                active = filter.isLevelNarrowed,
                onClick = open,
                modifier = modifier)
        })
}

@Composable
private fun TagMenu(state: LogViewerUiState, viewModel: LogViewerViewModel, modifier: Modifier = Modifier) {
    val filter = state.filter
    val all = stringResource(Res.string.logs_tag_all)
    val timeline = stringResource(Res.string.logs_tag_timeline)
    AdaptiveDropdownBottomSheet(
        items = buildList {
            add(AdaptiveMenuItem(
                label = all,
                selected = filter.tag == null && !filter.timelineOnly,
                onClick = viewModel::showAllTags))
            add(AdaptiveMenuItem(
                label = timeline,
                subtitle = stringResource(Res.string.logs_tag_timeline_description),
                selected = filter.timelineOnly,
                onClick = viewModel::showTimelineOnly))
            state.tags.forEachIndexed { index, tag ->
                add(AdaptiveMenuItem(
                    label = tag,
                    selected = tag == filter.tag,
                    dividerBefore = index == 0,
                    onClick = { viewModel.setTag(tag) }))
            }
        },
        menuMinWidth = 260.dp,
        filter = { item, query -> item.label.contains(query.trim(), ignoreCase = true) },
        trigger = { open ->
            FilterButton(
                label = filter.tag ?: if (filter.timelineOnly) timeline else all,
                description = Res.string.logs_filter_tag,
                active = filter.tag != null || filter.timelineOnly,
                onClick = open,
                modifier = modifier)
        })
}

@Composable
private fun FilterButton(label: String, description: StringResource, active: Boolean, onClick: () -> Unit, modifier: Modifier) {
    ToolbarButton(
        onClick = onClick,
        modifier = modifier,
        style = if (active) MillenniumButtonStyle.Primary else MillenniumButtonStyle.Secondary) {
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).widthIn(max = 160.dp))
        DropdownArrow(description)
    }
}

// The log

@Composable
private fun LogMessage(title: StringResource, message: StringResource, action: @Composable () -> Unit = {}) {
    Column(
        modifier = Modifier.padding(24.dp).padding(bottom = LocalAppShellBottomInset.current).widthIn(max = 420.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        AppIcon(
            Iconsax.IconsaxDocumentText,
            contentDescription = null,
            modifier = Modifier.size(40.dp),
            tint = AppTheme.colors.onSurfaceVariant)
        Text(stringResource(title), style = AppTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Text(
            stringResource(message),
            style = AppTheme.typography.bodyMedium,
            color = AppTheme.colors.onSurfaceVariant,
            textAlign = TextAlign.Center)
        action()
    }
}

/** Newest at the bottom. New entries only move the list while [LogViewerUiState.isFollowing]. */
@Composable
internal fun LogList(
    state: LogViewerUiState,
    onToggle: (Long) -> Unit,
    onCopy: (LogRow) -> Unit,
    onFollowingChange: (Boolean) -> Unit,
    isWide: Boolean = false,
) {
    val listState = rememberLazyListState()
    val bottomInset = LocalAppShellBottomInset.current
    val reportFollowing by rememberUpdatedState(onFollowingChange)

    LaunchedEffect(state.isFollowing, state.rows.size, state.rows.lastOrNull()?.id) {
        if (state.isFollowing) listState.scrollToItem(state.rows.lastIndex)
    }
    LaunchedEffect(listState) {
        // Works for dragging, the wheel and the scrollbar alike. Ids grow downwards, and appending entries never moves
        // the first visible one, so only the user can make the position go back.
        var last: Pair<Long, Int>? = null
        snapshotFlow {
            val position = listState.layoutInfo.visibleItemsInfo.firstOrNull()?.let { (it.key as Long) to it.offset }
            position to listState.canScrollForward
        }.collect { (position, canScrollForward) ->
            val previous = last
            last = position
            when {
                position == null || previous == null -> Unit
                !canScrollForward -> reportFollowing(true)
                // An item's offset grows while scrolling up
                position.first < previous.first ||
                    (position.first == previous.first && position.second > previous.second) -> reportFollowing(false)
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().verticalScrollbar(listState),
            contentPadding = PaddingValues(bottom = 16.dp + bottomInset)) {
            itemsIndexed(state.rows, key = { _, row -> row.id }) { index, row ->
                LogRowItem(
                    row = row,
                    isWide = isWide,
                    pin = { stuckOffset(listState, index, it) },
                    isExpanded = row.id in state.expandedIds,
                    onToggle = { onToggle(row.id) },
                    onCopy = { onCopy(row) })
            }
        }
        if (state.showJumpToLatest) {
            MillenniumButton(
                onClick = { onFollowingChange(true) },
                modifier = Modifier.align(if (isWide) Alignment.BottomEnd else Alignment.BottomCenter)
                    .padding(horizontal = 20.dp).padding(bottom = 12.dp + bottomInset),
                minSize = DpSize(0.dp, 36.dp),
                padding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                style = MillenniumButtonStyle.Secondary) {
                AppIcon(Iconsax.IconsaxArrowDown4, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(stringResource(Res.string.logs_jump_to_latest))
            }
        }
    }
}

/**
 * How far down the header of an entry has to move to stay at the top of the list while the rest of the entry scrolls
 * by. It never leaves its entry. Read while drawing only, so that scrolling doesn't recompose anything.
 */
private fun stuckOffset(listState: LazyListState, index: Int, headerHeight: Float): Float {
    val item = listState.layoutInfo.visibleItemsInfo.firstOrNull()?.takeIf { it.index == index } ?: return 0f
    return (-item.offset).toFloat().coerceIn(0f, (item.size - headerHeight).coerceAtLeast(0f))
}

/** Everything is readable as it is; only stack traces and very long messages wait behind a button. */
@Composable
private fun LogRowItem(
    row: LogRow,
    isWide: Boolean,
    pin: (headerHeight: Float) -> Float,
    isExpanded: Boolean,
    onToggle: () -> Unit,
    onCopy: () -> Unit,
) {
    val interactions = remember { MutableInteractionSource() }
    val isHovered by interactions.collectIsHoveredAsState()
    val background = when {
        row.entry.severity >= Severity.Error -> AppTheme.colors.error.copy(alpha = if (isHovered) 0.12f else 0.07f)
        isHovered -> AppTheme.colors.onSurface.copy(alpha = 0.05f)
        else -> Color.Transparent
    }
    val frame = Modifier.fillMaxWidth().hoverable(interactions).background(background)
    val sticky = Modifier.graphicsLayer { translationY = pin(size.height) }
    if (isWide) {
        Row(frame.padding(start = 16.dp, end = 12.dp), Arrangement.spacedBy(12.dp)) {
            val meta = sticky.padding(vertical = 6.dp)
            TimeText(row, meta.width(88.dp))
            LevelText(row, meta.width(60.dp))
            TagText(row, meta.width(168.dp))
            LogBody(row, isExpanded, onToggle, Modifier.weight(1f).padding(vertical = 5.dp))
            CopyEntryButton(onCopy, sticky)
        }
    } else {
        // Opaque only while the message scrolls by underneath
        val covering = background.compositeOver(AppTheme.colors.background)
        Column(frame) {
            Row(
                modifier = Modifier.zIndex(1f).then(sticky).fillMaxWidth()
                    .drawBehind { if (pin(size.height) > 0f) drawRect(covering) }
                    .padding(start = 12.dp, end = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                TimeText(row)
                LevelText(row)
                TagText(row, Modifier.weight(1f))
                CopyEntryButton(onCopy)
            }
            LogBody(row, isExpanded, onToggle, Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 6.dp))
        }
        MillenniumSeparator()
    }
}

@Composable
private fun TimeText(row: LogRow, modifier: Modifier = Modifier) = Text(
    row.time,
    modifier = modifier,
    style = AppTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
    color = AppTheme.colors.onSurfaceVariant,
    maxLines = 1)

@Composable
private fun LevelText(row: LogRow, modifier: Modifier = Modifier) = Text(
    stringResource(row.entry.severity.labelResource),
    modifier = modifier,
    style = AppTheme.typography.labelSmall,
    color = severityColor(row.entry.severity, isTimeline = row.entry.breadcrumb != null),
    maxLines = 1)

@Composable
private fun TagText(row: LogRow, modifier: Modifier = Modifier) = Text(
    row.entry.tag,
    modifier = modifier,
    style = AppTheme.typography.labelSmall,
    color = AppTheme.colors.onSurfaceVariant,
    maxLines = 1,
    overflow = TextOverflow.Ellipsis)

@Composable
private fun CopyEntryButton(onCopy: () -> Unit, modifier: Modifier = Modifier) = Box(modifier) {
    TooltipIconButton(FeatherIcons.Copy, stringResource(Res.string.logs_copy_entry), onCopy, iconSize = 14.dp, modifier = Modifier.size(28.dp))
}

@Composable
private fun LogBody(row: LogRow, isExpanded: Boolean, onToggle: () -> Unit, modifier: Modifier) {
    val hasTrace = row.entry.throwable != null
    Column(modifier, Arrangement.spacedBy(4.dp)) {
        SelectionContainer {
            Column(Modifier.fillMaxWidth()) {
                LogText(if (isExpanded) row.entry.message else row.preview)
                (if (isExpanded) row.entry.throwable else row.traceSummary)?.let { LogText(it, color = AppTheme.colors.error) }
            }
        }
        if (row.isShortened) {
            Text(
                stringResource(
                    when {
                        isExpanded -> Res.string.logs_show_less
                        hasTrace -> Res.string.logs_show_trace
                        else -> Res.string.logs_show_more
                    }),
                style = AppTheme.typography.labelMedium,
                color = AppTheme.colors.primary,
                modifier = Modifier.clickable(onClick = onToggle).padding(vertical = 4.dp))
        }
    }
}

@Composable
private fun LogText(text: String, color: Color = AppTheme.colors.onSurface) {
    Text(
        text = text,
        style = AppTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
        color = color)
}

@Composable
private fun severityColor(severity: Severity, isTimeline: Boolean): Color = when {
    severity >= Severity.Error -> AppTheme.colors.error
    severity == Severity.Warn -> lerp(AppTheme.colors.error, AppTheme.colors.onSurface, 0.4f)
    isTimeline -> AppTheme.colors.primary
    else -> AppTheme.colors.onSurfaceVariant
}

private val Severity.labelResource: StringResource
    get() = when (this) {
        Severity.Verbose, Severity.Debug -> Res.string.logs_severity_debug
        Severity.Info -> Res.string.logs_severity_info
        Severity.Warn -> Res.string.logs_severity_warning
        Severity.Error -> Res.string.logs_severity_error
        Severity.Assert -> Res.string.logs_severity_crash
    }
