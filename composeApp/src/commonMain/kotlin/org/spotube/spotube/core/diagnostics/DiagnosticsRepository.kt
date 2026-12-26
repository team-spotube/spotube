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

package org.spotube.spotube.core.diagnostics

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import no.synth.kmpzip.okio.ZipOutputStream
import no.synth.kmpzip.zip.ZipEntry
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.SYSTEM
import okio.buffer
import okio.use

/** How the previous launch ended, when that is worth telling the user. */
sealed interface PreviousProblem {
    /** Pass to [DiagnosticsRepository.acknowledge] once the user has seen it. */
    val id: String

    data class Crashed(val report: CrashReport) : PreviousProblem {
        override val id: String get() = report.id
    }

    /** No crash report exists, so don't call it a crash: see [SessionEnd.Unexpected]. */
    data class ClosedUnexpectedly(val session: LogSession) : PreviousProblem {
        override val id: String get() = session.id
    }
}

/**
 * What the UI needs from [Diagnostics]: sessions, crash reports and the zip to share. Everything is empty when
 * diagnostics isn't running. Which problems the user has already dealt with is kept in [store].
 */
class DiagnosticsRepository internal constructor(
    private val store: DataStore<Preferences>,
    private val fileSystem: FileSystem = FileSystem.SYSTEM,
    private val recorder: () -> DiagnosticsRecorder?,
) {
    constructor(store: DataStore<Preferences>) : this(store, recorder = { Diagnostics.recorder })

    /** Entries of the running session from now on, for a live view. */
    val liveEntries: Flow<LogEntry> get() = recorder()?.liveEntries ?: emptyFlow()

    /** Changes when a crash of an earlier session was reported, so [pendingCrashReports] may have more than before. */
    val earlierCrashes: Flow<Int> get() = recorder()?.earlierCrashes ?: flowOf(0)

    /** Newest first; the running session is the one with [LogSession.isCurrent]. */
    suspend fun sessions(): List<LogSession> = recorder()?.sessions().orEmpty()

    suspend fun readSession(id: String): SessionLog? = recorder()?.readSession(id)

    /** The session file as it would be shared. */
    suspend fun readSessionText(id: String): String? = recorder()?.readSessionText(id)

    /** Newest first, including the non-fatal ones and those the user already dismissed. */
    suspend fun crashReports(): List<CrashReport> = recorder()?.crashReports().orEmpty()

    suspend fun crashReport(id: String): CrashReport? = crashReports().find { it.id == id }

    /** The crash report file as it would be shared. */
    suspend fun readCrashReportText(id: String): String? = recorder()?.readCrashReportText(id)

    /** Fatal crashes of earlier launches the user hasn't dealt with yet, newest first. */
    suspend fun pendingCrashReports(): List<CrashReport> {
        val current = recorder()?.sessionId ?: return emptyList()
        val acknowledged = acknowledged()
        return crashReports().filter { it.fatal && it.sessionId != current && it.id !in acknowledged }
    }

    /** What to offer the user at startup: the newest pending crash, or else the last launch if it just stopped. */
    suspend fun previousProblem(): PreviousProblem? {
        pendingCrashReports().firstOrNull()?.let { return PreviousProblem.Crashed(it) }
        val last = sessions().firstOrNull { !it.isCurrent } ?: return null
        return if (last.end == SessionEnd.Unexpected && last.id !in acknowledged()) {
            PreviousProblem.ClosedUnexpectedly(last)
        } else {
            null
        }
    }

    /** Remembers that the user viewed, reported or dismissed these crash reports or sessions. */
    suspend fun acknowledge(vararg ids: String) {
        try {
            store.edit { preferences ->
                val known = preferences[ACKNOWLEDGED_KEY].orEmpty() + ids
                // Ids start with the time after their prefix, so the oldest are the ones to forget
                preferences[ACKNOWLEDGED_KEY] = known.sortedByDescending { it.removePrefix("crash-") }.take(MAX_ACKNOWLEDGED).toSet()
            }
        } catch (_: IOException) {
            // At worst the user is asked again
        }
    }

    private suspend fun acknowledged(): Set<String> =
        runCatching { store.data.first()[ACKNOWLEDGED_KEY] }.getOrNull().orEmpty()

    /** The running session is emptied rather than deleted. */
    suspend fun deleteSession(id: String) {
        recorder()?.deleteSession(id)
    }

    suspend fun deleteCrashReport(id: String) {
        recorder()?.deleteCrashReport(id)
    }

    suspend fun clear() {
        recorder()?.clear()
    }

    /**
     * Writes the chosen logs and crash reports to [destination], replacing it. Ids that no longer exist are skipped.
     *
     * @param notes more text files by name, e.g. what the user wrote. They are stored as given.
     * @throws okio.IOException if the file can't be written.
     */
    suspend fun exportZip(
        destination: Path,
        sessionIds: Collection<String>,
        crashReportIds: Collection<String> = emptyList(),
        notes: Map<String, String> = emptyMap(),
    ): Path = withContext(Dispatchers.IO) {
        val parent = destination.parent
        if (parent != null) fileSystem.createDirectories(parent)
        try {
            ZipOutputStream(fileSystem.sink(destination).buffer()).use { zip ->
                fun add(name: String, text: String) {
                    zip.putNextEntry(ZipEntry(name))
                    val bytes = text.encodeToByteArray()
                    zip.write(bytes, 0, bytes.size)
                    zip.closeEntry()
                }
                for ((name, text) in notes) add(name, text)
                for (id in crashReportIds.distinct()) readCrashReportText(id)?.let { add("crashes/$id.txt", it) }
                for (id in sessionIds.distinct()) readSessionText(id)?.let { add("logs/session-$id.log", it) }
            }
        } catch (e: Throwable) {
            runCatching { fileSystem.delete(destination, mustExist = false) }
            throw e
        }
        destination
    }

    private companion object {
        val ACKNOWLEDGED_KEY = stringSetPreferencesKey("acknowledged_problems")
        const val MAX_ACKNOWLEDGED = 40
    }
}
