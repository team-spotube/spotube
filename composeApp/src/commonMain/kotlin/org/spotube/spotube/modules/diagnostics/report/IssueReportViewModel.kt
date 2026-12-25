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
package org.spotube.spotube.modules.diagnostics.report

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.write
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path
import okio.SYSTEM
import org.spotube.spotube.core.diagnostics.CrashReport
import org.spotube.spotube.core.diagnostics.DiagnosticsRepository
import org.spotube.spotube.core.diagnostics.SessionLog
import org.spotube.spotube.core.share.ExportFolder
import org.spotube.spotube.core.share.ShareFileResult
import org.spotube.spotube.core.share.ShareService
import org.spotube.spotube.getPlatform
import org.spotube.spotube.isMobile
import org.spotube.spotube.tryOpenUrlInBrowser

enum class ReportStep { Describe, Review }

enum class ReportNotice { FileSaved, FileFailed, BrowserOpened, BrowserFailed }

/** The text fields are created once and live as long as the ViewModel. */
class ReportFields {
    val title = TextFieldState()
    val whatHappened = TextFieldState()
    val expected = TextFieldState()
    val steps = TextFieldState()
}

data class IssueReportUiState(
    val fields: ReportFields,
    val visible: Boolean = false,
    val isCrash: Boolean = false,
    val loading: Boolean = true,
    val step: ReportStep = ReportStep.Describe,
    /** The user tried to continue without saying what happened. */
    val descriptionMissing: Boolean = false,
    /** Exactly what the link fills in. */
    val preview: IssueUrl? = null,
    /** Phones have a share sheet, elsewhere saving the file is all there is. */
    val canShare: Boolean = false,
    val exporting: Boolean = false,
    /** Looking for an existing issue or waiting for the browser. */
    val opening: Boolean = false,
    /** An issue about the same crash, offered instead of a new one. */
    val existingIssue: ExistingIssue? = null,
    val notice: ReportNotice? = null,
)

/** Nothing leaves the device before [openOnGitHub] or [shareFile], and both need a tap. */
class IssueReportViewModel(
    private val repository: DiagnosticsRepository,
    private val controller: IssueReportController,
    private val issueFinder: ExistingIssueFinder,
    private val shareService: ShareService,
    private val exportFolder: ExportFolder,
    private val openUrl: suspend (String) -> Boolean = ::tryOpenUrlInBrowser,
    canShare: Boolean = getPlatform().isMobile(),
) : ViewModel() {
    private val logger = Logger.withTag("IssueReport")
    private val fields = ReportFields()
    /** Closing the sheet by accident must not lose what was typed, so reopening it for the same target continues. */
    private var lastTarget: ReportTarget? = null
    private var crash: CrashReport? = null
    private var session: SessionLog? = null
    private var crashReportIds = emptyList<String>()
    private var lastUrl: String? = null
    private var searched = false
    private var work: Job? = null

    private val initialState = IssueReportUiState(fields, canShare = canShare)
    private val _uiState = MutableStateFlow(initialState)
    val uiState: StateFlow<IssueReportUiState> = _uiState.asStateFlow()

    private val _saveRequests = Channel<String>(Channel.BUFFERED)
    /** Suggested file names, without extension, for the system's save dialog. */
    val saveRequests = _saveRequests.receiveAsFlow()

    private val _copyRequests = Channel<String>(Channel.BUFFERED)
    /** Text to put on the clipboard. */
    val copyRequests = _copyRequests.receiveAsFlow()

    init {
        viewModelScope.launch { controller.target.collectLatest(::start) }
    }

    private suspend fun start(target: ReportTarget?) {
        work?.cancel()
        _uiState.value = initialState.copy(visible = target != null, isCrash = target is ReportTarget.Crash)
        if (target == null) return
        if (target != lastTarget) with(fields) {
            listOf(title, whatHappened, expected, steps).forEach { it.setTextAndPlaceCursorAtEnd("") }
        }
        lastTarget = target
        searched = false
        crash = null
        session = null

        val reports = repository.crashReports()
        val sessionId = when (target) {
            is ReportTarget.Crash -> reports.find { it.id == target.reportId }?.sessionId
            is ReportTarget.Session -> target.sessionId
            ReportTarget.CurrentSession -> repository.sessions().firstOrNull { it.isCurrent }?.id
        }
        val ofSession = reports.filter { it.sessionId == sessionId }
        // A session that crashed is reported as that crash, however the user got here
        crash = if (target is ReportTarget.Crash) ofSession.find { it.id == target.reportId } else ofSession.firstOrNull { it.fatal }
        crashReportIds = ofSession.map { it.id }
        session = sessionId?.let { repository.readSession(it) }
        // The user may already be typing one
        if (fields.title.text.isEmpty()) fields.title.setTextAndPlaceCursorAtEnd(suggestedIssueTitle(crash, session))
        _uiState.update { it.copy(loading = false, isCrash = crash != null) }
    }

    fun close() = controller.close()

    fun review() {
        if (_uiState.value.loading) return
        if (fields.whatHappened.text.isBlank()) {
            _uiState.update { it.copy(descriptionMissing = true) }
            return
        }
        val preview = IssueUrlBuilder.build(issueDraft(description(), crash, session))
        _uiState.update { it.copy(step = ReportStep.Review, descriptionMissing = false, preview = preview, notice = null) }
    }

    fun edit() {
        work?.cancel()
        _uiState.update {
            it.copy(step = ReportStep.Describe, preview = null, existingIssue = null, opening = false, exporting = false, notice = null)
        }
    }

    // ---- the zip -----------------------------------------------------------------------------------------------------

    fun saveFile() {
        _saveRequests.trySend(fileName())
    }

    /** @param file null when the user closed the save dialog. */
    fun onSaveLocationPicked(file: PlatformFile?) {
        if (file == null) return
        export { zip ->
            withContext(Dispatchers.IO) { file.write(FileSystem.SYSTEM.read(zip) { readByteArray() }) }
            ReportNotice.FileSaved
        }
    }

    fun shareFile() = export { zip ->
        if (shareService.shareFile(zip, zip.name) == ShareFileResult.Failed) ReportNotice.FileFailed else null
    }

    private fun export(use: suspend (Path) -> ReportNotice?) {
        if (_uiState.value.exporting) return
        _uiState.update { it.copy(exporting = true, notice = null) }
        work = viewModelScope.launch {
            val notice = try {
                val zip = repository.exportZip(
                    destination = exportFolder.newFile("${fileName()}.zip"),
                    sessionIds = listOfNotNull(session?.session?.id),
                    crashReportIds = crashReportIds,
                    notes = mapOf("description.txt" to descriptionText()))
                use(zip)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.w(e) { "Could not export the report file" }
                ReportNotice.FileFailed
            }
            _uiState.update { it.copy(exporting = false, notice = notice) }
        }
    }

    private fun fileName() = "spotube-report-${session?.session?.id ?: crash?.sessionId ?: "log"}"

    // ---- GitHub ------------------------------------------------------------------------------------------------------

    /** For a crash, looks for an existing issue first and lets the user choose if there is one. */
    fun openOnGitHub() {
        val url = _uiState.value.preview?.url ?: return
        val signature = crash?.signature
        open {
            if (signature != null && !searched) {
                val existing = issueFinder.find(signature)
                searched = true
                if (existing != null) {
                    _uiState.update { it.copy(existingIssue = existing) }
                    return@open null
                }
            }
            url
        }
    }

    fun openExistingIssue() {
        val issue = _uiState.value.existingIssue ?: return
        open { issue.url }
    }

    /** For when the browser didn't open. */
    fun copyLink() {
        lastUrl?.let { _copyRequests.trySend(it) }
    }

    /** @param findUrl null leaves the browser closed. */
    private fun open(findUrl: suspend () -> String?) {
        if (_uiState.value.opening) return
        _uiState.update { it.copy(opening = true, notice = null) }
        work = viewModelScope.launch {
            val url = findUrl()
            val notice = if (url == null) null else {
                lastUrl = url
                if (openUrl(url)) {
                    lastTarget = null
                    ReportNotice.BrowserOpened
                } else {
                    logger.w { "Could not open the browser" }
                    ReportNotice.BrowserFailed
                }
            }
            _uiState.update { it.copy(opening = false, notice = notice) }
        }
    }

    private fun description() = IssueDescription(
        title = fields.title.text.toString(),
        whatHappened = fields.whatHappened.text.toString(),
        expected = fields.expected.text.toString(),
        steps = fields.steps.text.toString())

    /** In full, as the link may only hold a part of it. */
    private fun descriptionText(): String = with(description()) {
        listOf("Title" to title, "What happened" to whatHappened, "Expected" to expected, "Steps" to steps)
            .filter { it.second.isNotBlank() }.joinToString("\n\n") { (name, text) -> "$name:\n$text" }
    }
}
