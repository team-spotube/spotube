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

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.write
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.Path
import org.spotube.spotube.core.diagnostics.DiagnosticsRepository
import org.spotube.spotube.core.diagnostics.LogEntry
import org.spotube.spotube.core.diagnostics.LogSession
import org.spotube.spotube.core.diagnostics.SessionEnd
import org.spotube.spotube.core.i18n.getPluralString
import org.spotube.spotube.core.i18n.getString
import org.spotube.spotube.core.share.ExportFolder
import org.spotube.spotube.core.share.ShareFileResult
import org.spotube.spotube.core.share.ShareService
import org.spotube.spotube.getPlatform
import org.spotube.spotube.isMobile
import org.spotube.spotube.modules.diagnostics.report.IssueReportController
import org.spotube.spotube.modules.diagnostics.report.ReportTarget
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.logs_cleared
import spotube.composeapp.generated.resources.logs_copied
import spotube.composeapp.generated.resources.logs_export_failed
import spotube.composeapp.generated.resources.logs_saved
import spotube.composeapp.generated.resources.logs_share_failed
import spotube.composeapp.generated.resources.logs_share_shown_in_folder
import spotube.composeapp.generated.resources.logs_share_title
import kotlin.time.Duration.Companion.milliseconds

@Immutable
data class LogSessionItem(val id: String, val startedAt: String, val end: SessionEnd) {
    val isLive: Boolean get() = end == SessionEnd.Running
}

enum class LogExport { Share, Save }

@Immutable
data class LogViewerUiState(
    val isLoading: Boolean = true,
    val sessions: List<LogSessionItem> = emptyList(),
    val selected: LogSessionItem? = null,
    val rows: List<LogRow> = emptyList(),
    /** Whether the log has any entries at all, shown or not. */
    val hasEntries: Boolean = false,
    val tags: List<String> = emptyList(),
    val filter: LogFilter = LogFilter(),
    val expandedIds: Set<Long> = emptySet(),
    /** The list stays at its newest entry until the user scrolls up. */
    val isFollowing: Boolean = true,
    val exporting: LogExport? = null,
    val isConfirmingClear: Boolean = false,
    /** Desktops have no share sheet; saving does the same there. */
    val canShare: Boolean = false,
    /** Small screens keep the filters folded away. */
    val showFilters: Boolean = false,
) {
    val canExport: Boolean get() = selected != null && exporting == null
    val showJumpToLatest: Boolean get() = !isFollowing && rows.isNotEmpty()
}

data class LogSaveRequest(val suggestedName: String, val extension: String)

/** @param initialSessionId the session to open instead of the running one, e.g. the one that crashed. */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class LogViewerViewModel(
    initialSessionId: String?,
    private val repository: DiagnosticsRepository,
    private val shareService: ShareService,
    private val exportFolder: ExportFolder,
    private val issueReportController: IssueReportController,
    private val computation: CoroutineDispatcher = Dispatchers.Default,
    private val canShare: Boolean = getPlatform().isMobile(),
) : ViewModel() {
    private val logger = Logger.withTag("LogViewer")

    /** Not a data class: selecting the same session again reloads it. */
    private class Selection(val sessionId: String)

    private data class ViewState(
        val expandedIds: Set<Long> = emptySet(),
        val isFollowing: Boolean = true,
        val exporting: LogExport? = null,
        val isConfirmingClear: Boolean = false,
        val showFilters: Boolean = false,
    )

    val searchState = TextFieldState()

    private val sessions = MutableStateFlow<List<LogSession>?>(null)
    private val selection = MutableStateFlow<Selection?>(null)
    private val filter = MutableStateFlow(LogFilter(level = LogLevelFilter.Default))
    private val view = MutableStateFlow(ViewState())

    private var sessionToSave: String? = null

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = _messages.receiveAsFlow()

    private val _copyRequests = Channel<String>(Channel.BUFFERED)
    /** Text to put on the clipboard. */
    val copyRequests: Flow<String> = _copyRequests.receiveAsFlow()

    private val _saveRequests = Channel<LogSaveRequest>(Channel.BUFFERED)
    /** Answer each with [onSaveFileSelected]. */
    val saveRequests: Flow<LogSaveRequest> = _saveRequests.receiveAsFlow()

    private val fullFilter: Flow<LogFilter> = combine(
        filter,
        snapshotFlow { searchState.text.toString() }.debounce { if (it.isEmpty()) 0.milliseconds else SEARCH_DEBOUNCE }
    ) { filter, query -> filter.copy(query = query) }.distinctUntilChanged()

    private val filteredLog: Flow<FilteredLog> = combine(
        selection.flatMapLatest { selected ->
            if (selected == null) {
                flowOf(null)
            } else {
                flow<LoadedLog?> {
                    emit(null)
                    emitAll(load(selected.sessionId))
                }
            }
        },
        fullFilter,
        ::Pair
    )
        .conflate()
        .runningFold(FilteredLog.Empty) { previous, (log, filter) -> previous.next(log, filter) }
        .flowOn(computation)

    val uiState: StateFlow<LogViewerUiState> = combine(sessions, selection, filteredLog, view) { sessions, selection, filtered, view ->
        val items = sessions.orEmpty().map { LogSessionItem(it.id, sessionDateText(it.startedAtMs), it.end) }
        val log = filtered.log
        // Right after choosing another session, the rows are still those of the previous one
        val isCurrent = log != null && log.sessionId == selection?.sessionId
        LogViewerUiState(
            isLoading = sessions == null || (selection != null && !isCurrent),
            sessions = items,
            selected = items.find { it.id == selection?.sessionId },
            rows = if (isCurrent) filtered.rows else emptyList(),
            hasEntries = isCurrent && log.rows.isNotEmpty(),
            tags = if (isCurrent) log.tags else emptyList(),
            filter = filtered.filter,
            expandedIds = view.expandedIds,
            isFollowing = view.isFollowing,
            exporting = view.exporting,
            isConfirmingClear = view.isConfirmingClear,
            canShare = canShare,
            showFilters = view.showFilters)
    }
        .flowOn(computation)
        // Restarting would read the log again and lose the scroll position. The ViewModel ends with the screen.
        .stateIn(viewModelScope, SharingStarted.Lazily, LogViewerUiState())

    init {
        viewModelScope.launch {
            val all = repository.sessions()
            sessions.value = all
            val first = all.find { it.id == initialSessionId } ?: all.find { it.isCurrent } ?: all.firstOrNull()
            first?.let { select(it.id) }
        }
    }

    // Session and filters

    fun selectSession(id: String) {
        if (id != selection.value?.sessionId) select(id)
    }

    private fun select(id: String) {
        view.update { it.copy(expandedIds = emptySet(), isFollowing = true) }
        // A tag of one session may not exist in another, which would look like an empty log
        filter.update { it.copy(tag = null) }
        selection.value = Selection(id)
    }

    fun setLevel(level: LogLevelFilter) = filter.update { it.copy(level = level) }

    fun showAllTags() = filter.update { it.copy(tag = null, timelineOnly = false) }

    fun showTimelineOnly() = filter.update { it.copy(tag = null, timelineOnly = true) }

    fun setTag(tag: String) = filter.update { it.copy(tag = tag, timelineOnly = false) }

    fun toggleFilters() = view.update { it.copy(showFilters = !it.showFilters) }

    fun clearFilters() {
        searchState.clearText()
        filter.value = LogFilter()
    }

    // The list

    fun toggleExpanded(id: Long) = view.update {
        it.copy(expandedIds = if (id in it.expandedIds) it.expandedIds - id else it.expandedIds + id)
    }

    /** The user scrolled up, or back to the newest entry. */
    fun setFollowing(following: Boolean) = view.update { it.copy(isFollowing = following) }

    // Copying, sharing, saving

    fun copyEntry(row: LogRow) {
        _copyRequests.trySend(row.entry.asLogText().take(MAX_COPIED_CHARS))
        viewModelScope.launch { _messages.trySend(getPluralString(Res.plurals.logs_copied, 1, 1)) }
    }

    /** Copies what the filters leave, or the newest part of it if that is too much for a clipboard. */
    fun copyShown() {
        val rows = uiState.value.rows
        if (rows.isEmpty()) return
        viewModelScope.launch {
            val (text, count) = withContext(computation) { rows.newestAsText(MAX_COPIED_CHARS) }
            _copyRequests.trySend(text)
            _messages.trySend(getPluralString(Res.plurals.logs_copied, count, count))
        }
    }

    fun share() = export(LogExport.Share) { sessionId ->
        val zip = writeZip(sessionId)
        when (shareService.shareFile(zip, getString(Res.string.logs_share_title))) {
            ShareFileResult.ShareSheetShown -> Unit
            ShareFileResult.ShownInFolder -> _messages.trySend(getString(Res.string.logs_share_shown_in_folder))
            ShareFileResult.Failed -> _messages.trySend(getString(Res.string.logs_share_failed))
        }
    }

    /** Asks where to save first, see [saveRequests]. */
    fun save() {
        val sessionId = selection.value?.sessionId ?: return
        if (view.value.exporting != null) return
        sessionToSave = sessionId
        _saveRequests.trySend(LogSaveRequest(exportName(sessionId), ZIP_EXTENSION))
    }

    /** @param file null if the user cancelled. */
    fun onSaveFileSelected(file: PlatformFile?) {
        val sessionId = sessionToSave ?: return
        sessionToSave = null
        if (file == null) return
        export(LogExport.Save, sessionId) {
            file write PlatformFile(writeZip(it).toString())
            _messages.trySend(getString(Res.string.logs_saved))
        }
    }

    fun onSaveDialogFailed() {
        sessionToSave = null
        viewModelScope.launch { _messages.trySend(getString(Res.string.logs_export_failed)) }
    }

    private fun export(
        kind: LogExport,
        sessionId: String? = selection.value?.sessionId,
        block: suspend (sessionId: String) -> Unit,
    ) {
        if (sessionId == null || view.value.exporting != null) return
        view.update { it.copy(exporting = kind) }
        viewModelScope.launch {
            try {
                block(sessionId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.w(e) { "Could not export the log" }
                _messages.trySend(getString(Res.string.logs_export_failed))
            } finally {
                view.update { it.copy(exporting = null) }
            }
        }
    }

    /** The shown session and its crash reports, nothing else. */
    private suspend fun writeZip(sessionId: String): Path {
        val reports = repository.crashReports().filter { it.sessionId == sessionId }.map { it.id }
        val target = exportFolder.newFile("${exportName(sessionId)}.$ZIP_EXTENSION")
        return repository.exportZip(target, listOf(sessionId), reports)
    }

    private fun exportName(sessionId: String) = "spotube-logs-$sessionId"

    // Clearing

    fun askToClear() = view.update { it.copy(isConfirmingClear = true) }

    fun cancelClear() = view.update { it.copy(isConfirmingClear = false) }

    /** Deletes all logs and crash reports, and the zips made from them. The running session goes on, but empty. */
    fun clear() {
        view.update { it.copy(isConfirmingClear = false) }
        viewModelScope.launch {
            repository.clear()
            exportFolder.clear()
            val left = repository.sessions()
            sessions.value = left
            val next = left.find { it.isCurrent } ?: left.firstOrNull()
            if (next == null) selection.value = null else select(next.id)
            _messages.trySend(getString(Res.string.logs_cleared))
        }
    }

    // Reporting

    fun reportProblem() {
        issueReportController.open(selection.value?.let { ReportTarget.Session(it.sessionId) } ?: ReportTarget.CurrentSession)
    }

    /** Emits the session as it is on disk and, for the running one, again whenever entries were added. */
    private fun load(sessionId: String): Flow<LoadedLog> = channelFlow {
        val live = Channel<LogEntry>(Channel.UNLIMITED)
        // Subscribed before reading, so nothing gets lost in between
        val subscription = launch(start = CoroutineStart.UNDISPATCHED) { repository.liveEntries.collect(live::send) }
        val session = repository.readSession(sessionId)
        val reports = if (session == null) emptyList() else repository.crashReports().filter { it.sessionId == sessionId }
        var log = LoadedLog.of(sessionId, mergeCrashReports(session?.entries.orEmpty(), reports))
        send(log)
        if (session == null || !session.session.isCurrent) {
            subscription.cancel()
            return@channelFlow
        }
        // Entries written while reading arrive both ways
        val alreadyRead = session.entries.takeLast(OVERLAP).toHashSet()
        while (true) {
            val batch = mutableListOf(live.receive())
            delay(LIVE_INTERVAL)
            while (true) batch += live.tryReceive().getOrNull() ?: break
            val added = batch.map { it.asWritten() }.filter { it !in alreadyRead }
            if (added.isEmpty()) continue
            log = log.append(added)
            send(log)
        }
    }

    private companion object {
        val SEARCH_DEBOUNCE = 200.milliseconds
        val LIVE_INTERVAL = 250.milliseconds
        const val OVERLAP = 1024
        const val ZIP_EXTENSION = "zip"

        /** Android refuses clipboard contents close to 1 MB, with an exception. */
        const val MAX_COPIED_CHARS = 200_000
    }
}
