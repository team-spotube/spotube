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

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.spotube.spotube.core.diagnostics.CrashKind
import org.spotube.spotube.core.diagnostics.CrashReport
import org.spotube.spotube.core.diagnostics.DiagnosticsRepository
import kotlin.time.Duration.Companion.seconds

data class CrashPromptUiState(
    /** The crash to ask about, or null for no prompt. */
    val prompt: CrashPrompt? = null,
    /** True while the app's other launch dialogs should wait, so that only one shows at a time. */
    val holdsLaunchDialogs: Boolean = true,
)

data class CrashPrompt(val title: String, val stoppedResponding: Boolean)

/**
 * Asks once about crashes of earlier launches. Launches that only ended without a trace are not worth interrupting
 * anybody for: the log viewer marks them.
 *
 * @param isBusy onboarding or the tutorial is on screen; the prompt waits for it.
 * @param openViewer shows a crash report, by id, in the log viewer.
 */
class CrashPromptViewModel(
    private val repository: DiagnosticsRepository,
    private val controller: IssueReportController,
    isBusy: Flow<Boolean>,
    private val openViewer: (CrashReport) -> Unit,
) : ViewModel() {
    /** Null until the disk has been checked. */
    private val pending = MutableStateFlow<List<CrashReport>?>(null)
    private var answered = false

    val uiState: StateFlow<CrashPromptUiState> = combine(pending, isBusy, controller.target) { crashes, busy, reporting ->
        val crash = crashes?.firstOrNull()?.takeIf { !busy && reporting == null }
        CrashPromptUiState(
            prompt = crash?.let { CrashPrompt(it.title, it.kind == CrashKind.NotResponding) },
            holdsLaunchDialogs = reporting != null || crash != null || crashes == null && !busy)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, CrashPromptUiState())

    init {
        viewModelScope.launch {
            // iOS only tells about native crashes some time after the launch
            repository.earlierCrashes.takeWhile { !answered }.collect {
                // A slow disk must not keep update dialogs away forever
                val crashes = withTimeoutOrNull(CHECK_TIMEOUT) { repository.pendingCrashReports() }.orEmpty()
                if (!answered) pending.value = crashes
            }
        }
    }

    fun view() = answer(openViewer)

    fun report() = answer { controller.open(ReportTarget.Crash(it.id)) }

    fun dismiss() = answer {}

    /** One answer covers all pending crashes: after a crash loop, one question is enough. */
    private fun answer(action: (CrashReport) -> Unit) {
        val crashes = pending.value.orEmpty()
        val newest = crashes.firstOrNull() ?: return
        answered = true
        action(newest)
        pending.value = emptyList()
        viewModelScope.launch { repository.acknowledge(*crashes.map { it.id }.toTypedArray()) }
    }

    private companion object {
        val CHECK_TIMEOUT = 3.seconds
    }
}
