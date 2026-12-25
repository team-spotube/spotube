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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.touchlab.kermit.Severity
import com.composeunstyled.Text
import com.composeunstyled.currentWindowWidthBreakpoint
import compose.icons.FeatherIcons
import compose.icons.feathericons.AlertCircle
import compose.icons.feathericons.Copy
import io.github.vinceglb.filekit.dialogs.FileKitDialogSettings
import io.github.vinceglb.filekit.dialogs.compose.rememberFileSaverLauncher
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.adaptive.WindowBreakpoints
import org.spotube.millennium.composables.MillenniumAlertDialog
import org.spotube.millennium.composables.MillenniumButton
import org.spotube.millennium.composables.MillenniumButtonStyle
import org.spotube.millennium.composables.MillenniumCircularProgress
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.millennium.composables.MillenniumSeparator
import org.spotube.millennium.composables.MillenniumTextField
import org.spotube.spotube.core.diagnostics.SessionEnd
import org.spotube.spotube.core.ui.component.AdaptiveDropdownBottomSheet
import org.spotube.spotube.core.ui.component.AdaptiveMenuItem
import org.spotube.spotube.core.ui.component.ApplicationMainBar
import org.spotube.spotube.core.ui.component.verticalScrollbar
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.modules.shell.LocalAppShellBottomInset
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

    Column(modifier = Modifier.fillMaxSize()) {
        ApplicationMainBar(
            title = { Text(stringResource(Res.string.logs_title)) },
            actions = {
                BarAction(
                    icon = Iconsax.IconsaxShare,
                    label = Res.string.logs_action_share,
                    onClick = viewModel::share,
                    enabled = state.canExport,
                    loading = state.exporting == LogExport.Share)
                BarAction(
                    icon = Iconsax.IconsaxDocumentDownload,
                    label = Res.string.logs_action_save,
                    onClick = viewModel::save,
                    enabled = state.canExport,
                    loading = state.exporting == LogExport.Save)
                MoreMenu(state, onCopy = viewModel::copyShown, onClear = viewModel::askToClear)
            })
        LogViewerContent(
            state = state,
            searchState = viewModel.searchState,
            viewModel = viewModel,
            modifier = Modifier.weight(1f))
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
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxSize()) {
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.Start),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically) {
            MillenniumButton(onClick = viewModel::reportProblem) {
                AppIcon(FeatherIcons.AlertCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(stringResource(Res.string.logs_action_report))
            }
            SessionPicker(state, onSelect = viewModel::selectSession)
        }
        LogFilters(state, searchState, viewModel)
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
                        onToggle = viewModel::toggleExpanded,
                        onCopy = viewModel::copyEntry,
                        onFollowingChange = viewModel::setFollowing)
                }
            }
        }
    }
}

// Toolbar

@Composable
private fun BarAction(icon: ImageVector, label: StringResource, onClick: () -> Unit, enabled: Boolean, loading: Boolean) {
    MillenniumIconButton(
        onClick = onClick,
        enabled = enabled,
        loading = loading,
        style = MillenniumIconButtonStyle.Quiet) {
        AppIcon(icon, contentDescription = stringResource(label))
    }
}

@Composable
private fun MoreMenu(state: LogViewerUiState, onCopy: () -> Unit, onClear: () -> Unit) {
    AdaptiveDropdownBottomSheet(
        items = listOf(
            AdaptiveMenuItem(
                icon = FeatherIcons.Copy,
                label = stringResource(Res.string.logs_action_copy),
                onClick = onCopy,
                enabled = state.rows.isNotEmpty()),
            AdaptiveMenuItem(
                icon = Iconsax.IconsaxTrash,
                label = stringResource(Res.string.logs_action_clear),
                onClick = onClear,
                enabled = state.sessions.isNotEmpty())),
        trigger = { open ->
            MillenniumIconButton(onClick = open, style = MillenniumIconButtonStyle.Quiet) {
                AppIcon(Iconsax.Iconsax3DotsMore, contentDescription = stringResource(Res.string.logs_action_more))
            }
        })
}

@Composable
private fun SessionPicker(state: LogViewerUiState, onSelect: (String) -> Unit) {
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
            MillenniumButton(onClick = open, style = MillenniumButtonStyle.Secondary) {
                Text(selected.startedAt, maxLines = 1)
                selected.end.labelResource?.let { SessionBadge(stringResource(it), selected.end.isProblem) }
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
private fun LogFilters(state: LogViewerUiState, searchState: TextFieldState, viewModel: LogViewerViewModel) {
    val search: @Composable (Modifier) -> Unit = { modifier ->
        MillenniumTextField(
            state = searchState,
            placeholder = stringResource(Res.string.logs_search_placeholder),
            minimumHeight = 36.dp,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
            modifier = modifier)
    }
    val menus: @Composable () -> Unit = {
        LevelMenu(state.filter, onSelect = viewModel::setLevel)
        TagMenu(state, viewModel)
    }
    val padding = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
    if (currentWindowWidthBreakpoint() isAtLeast WindowBreakpoints.Medium) {
        Row(padding, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            search(Modifier.weight(1f))
            menus()
        }
    } else {
        Column(padding, Arrangement.spacedBy(8.dp)) {
            search(Modifier.fillMaxWidth())
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) { menus() }
        }
    }
}

@Composable
private fun LevelMenu(filter: LogFilter, onSelect: (LogLevelFilter) -> Unit) {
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
                active = filter.level != LogLevelFilter.All,
                onClick = open)
        })
}

@Composable
private fun TagMenu(state: LogViewerUiState, viewModel: LogViewerViewModel) {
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
                onClick = open)
        })
}

@Composable
private fun FilterButton(label: String, description: StringResource, active: Boolean, onClick: () -> Unit) {
    MillenniumButton(
        onClick = onClick,
        minSize = DpSize(0.dp, 36.dp),
        padding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        style = if (active) MillenniumButtonStyle.Primary else MillenniumButtonStyle.Secondary) {
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 160.dp))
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
            items(state.rows, key = { it.id }) { row ->
                LogRowItem(
                    row = row,
                    isExpanded = row.id in state.expandedIds,
                    onToggle = { onToggle(row.id) },
                    onCopy = { onCopy(row) })
            }
        }
        if (state.showJumpToLatest) {
            MillenniumButton(
                onClick = { onFollowingChange(true) },
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp + bottomInset),
                minSize = DpSize(0.dp, 36.dp),
                padding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                style = MillenniumButtonStyle.Secondary) {
                AppIcon(Iconsax.IconsaxArrowDown4, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(stringResource(Res.string.logs_jump_to_latest))
            }
        }
    }
}

@Composable
private fun LogRowItem(row: LogRow, isExpanded: Boolean, onToggle: () -> Unit, onCopy: () -> Unit) {
    val entry = row.entry
    val color = severityColor(entry.severity, isTimeline = entry.breadcrumb != null)
    val isSerious = entry.severity >= Severity.Error
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (isSerious) AppTheme.colors.error.copy(alpha = 0.06f) else Color.Transparent)
            // Expanded text can be selected, so there only the first line closes it again
            .then(if (isExpanded) Modifier else Modifier.clickable(onClick = onToggle))) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (isExpanded) Modifier.clickable(onClick = onToggle) else Modifier)
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(
                row.time,
                style = AppTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = AppTheme.colors.onSurfaceVariant,
                maxLines = 1)
            Text(stringResource(entry.severity.labelResource), style = AppTheme.typography.labelSmall, color = color, maxLines = 1)
            Text(
                entry.tag,
                style = AppTheme.typography.labelSmall,
                color = AppTheme.colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f))
            AppIcon(
                Iconsax.IconsaxArrowDown4,
                contentDescription = stringResource(if (isExpanded) Res.string.logs_collapse else Res.string.logs_expand),
                modifier = Modifier.size(14.dp).rotate(if (isExpanded) 180f else 0f),
                tint = AppTheme.colors.onSurfaceVariant)
        }
        if (isExpanded) {
            SelectionContainer {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), Arrangement.spacedBy(6.dp)) {
                    LogText(entry.message)
                    entry.throwable?.let { LogText(it, color = AppTheme.colors.onSurfaceVariant) }
                }
            }
            MillenniumButton(
                onClick = onCopy,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                minSize = DpSize(0.dp, 36.dp),
                padding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                style = MillenniumButtonStyle.Quiet) {
                AppIcon(FeatherIcons.Copy, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(stringResource(Res.string.logs_copy_entry))
            }
        } else {
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
                LogText(entry.message, maxLines = 3)
                row.traceSummary?.let { LogText(it, maxLines = 1, color = AppTheme.colors.error) }
            }
        }
        MillenniumSeparator()
    }
}

@Composable
private fun LogText(text: String, maxLines: Int = Int.MAX_VALUE, color: Color = AppTheme.colors.onSurface) {
    Text(
        text = text,
        style = AppTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
        color = color,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis)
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
