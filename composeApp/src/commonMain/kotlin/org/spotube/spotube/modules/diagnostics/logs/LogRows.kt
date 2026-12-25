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

import androidx.compose.runtime.Immutable
import co.touchlab.kermit.Severity
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.compose.resources.StringResource
import org.spotube.spotube.core.diagnostics.CrashReport
import org.spotube.spotube.core.diagnostics.LogEntry
import org.spotube.spotube.core.diagnostics.LogFormat
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.logs_level_all
import spotube.composeapp.generated.resources.logs_level_errors
import spotube.composeapp.generated.resources.logs_level_info
import spotube.composeapp.generated.resources.logs_level_warnings
import kotlin.time.Instant

/** One line of the viewer. Within a session, a later entry always has a higher [id]. */
@Immutable
class LogRow(val id: Long, val entry: LogEntry) {
    /** Local time of day, e.g. `10:15:00.123`. */
    val time: String by lazy(LazyThreadSafetyMode.PUBLICATION) { localTime(entry.timestampMs).timeText(withMillis = true) }

    /** What a collapsed row shows of the stack trace: its first line names the exception. */
    val traceSummary: String? = entry.throwable?.lineSequence()?.firstOrNull { it.isNotBlank() }

    /** The message, cut only if it would fill the screen. */
    val preview: String = entry.message.let { message ->
        var end = minOf(message.length, MAX_PREVIEW_CHARS)
        var line = -1
        repeat(MAX_PREVIEW_LINES) { if (line < end) line = message.indexOf('\n', line + 1).let { at -> if (at < 0) end else at } }
        end = minOf(end, line)
        if (end == message.length) message else message.take(end).trimEnd() + "…"
    }

    /** Whether there is more to show than [preview] and [traceSummary]. */
    val isShortened: Boolean = preview != entry.message || entry.throwable?.trim().orEmpty() != traceSummary?.trim().orEmpty()

    private companion object {
        const val MAX_PREVIEW_CHARS = 400
        const val MAX_PREVIEW_LINES = 6
    }
}

enum class LogLevelFilter(val minimum: Severity, val labelResource: StringResource) {
    All(Severity.Verbose, Res.string.logs_level_all),
    Info(Severity.Info, Res.string.logs_level_info),
    Warnings(Severity.Warn, Res.string.logs_level_warnings),
    Errors(Severity.Error, Res.string.logs_level_errors);

    companion object {
        /** What the viewer opens with: debug lines bury what matters. */
        val Default = Info
    }
}

/** @property timelineOnly keeps what the app noted on purpose (screens, playback, errors) and hides ordinary log lines. */
data class LogFilter(
    val query: String = "",
    val level: LogLevelFilter = LogLevelFilter.All,
    val tag: String? = null,
    val timelineOnly: Boolean = false,
) {
    /** Hides more than the viewer does by default. */
    val isLevelNarrowed: Boolean get() = level.minimum > LogLevelFilter.Default.minimum
    val isNarrowed: Boolean get() = isLevelNarrowed || tag != null || timelineOnly

    val isActive: Boolean get() = query.isNotBlank() || level != LogLevelFilter.All || tag != null || timelineOnly

    fun matches(entry: LogEntry): Boolean {
        if (entry.severity < level.minimum) return false
        if (timelineOnly && entry.breadcrumb == null) return false
        if (tag != null && entry.tag != tag) return false
        val text = query.trim()
        return text.isEmpty() ||
            entry.message.contains(text, ignoreCase = true) ||
            entry.tag.contains(text, ignoreCase = true) ||
            entry.throwable?.contains(text, ignoreCase = true) == true
    }
}

/**
 * The entries of one session. Live entries are only ever appended, so a new version with the same [generation] starts
 * with the rows of the previous one.
 */
internal class LoadedLog(
    val sessionId: String,
    val rows: List<LogRow>,
    val tags: List<String>,
    /** Changes when rows were dropped from the start, or another log was loaded. */
    val generation: Any,
) {
    fun append(entries: List<LogEntry>, maxRows: Int = MAX_ROWS): LoadedLog {
        if (entries.isEmpty()) return this
        var id = (rows.lastOrNull()?.id ?: -1L) + 1
        val added = entries.map { LogRow(id++, it) }
        val newTags = entries.mapTo(HashSet()) { it.tag } - tags.toHashSet()
        val allTags = if (newTags.isEmpty()) tags else sortTags(tags + newTags)
        val all = rows + added
        return if (all.size <= maxRows) {
            LoadedLog(sessionId, all, allTags, generation)
        } else {
            // Dropping a large part at once keeps this rare
            LoadedLog(sessionId, all.takeLast(maxRows * 3 / 4), allTags, Any())
        }
    }

    companion object {
        /** More than a full session file holds; only a viewer left open for long gets here. */
        const val MAX_ROWS = 40_000

        fun of(sessionId: String, entries: List<LogEntry>): LoadedLog = LoadedLog(
            sessionId = sessionId,
            rows = entries.mapIndexed { index, entry -> LogRow(index.toLong(), entry) },
            tags = sortTags(entries.mapTo(HashSet()) { it.tag }),
            generation = Any())

        private fun sortTags(tags: Collection<String>) = tags.filter { it.isNotBlank() }.sortedBy { it.lowercase() }
    }
}

/** The rows of [log] that pass [filter]. While both stay the same, [next] only looks at the rows that were added. */
internal class FilteredLog(val log: LoadedLog?, val filter: LogFilter, val rows: List<LogRow>) {
    fun next(newLog: LoadedLog?, newFilter: LogFilter): FilteredLog {
        if (newLog == null) return FilteredLog(null, newFilter, emptyList())
        if (!newFilter.isActive) return FilteredLog(newLog, newFilter, newLog.rows)
        val appended = log != null && newLog.generation === log.generation && newFilter == filter
        val rows = if (appended) {
            val added = newLog.rows.subList(log.rows.size, newLog.rows.size).filter { newFilter.matches(it.entry) }
            if (added.isEmpty()) rows else rows + added
        } else {
            newLog.rows.filter { newFilter.matches(it.entry) }
        }
        return FilteredLog(newLog, newFilter, rows)
    }

    companion object {
        val Empty = FilteredLog(null, LogFilter(), emptyList())
    }
}

/**
 * Puts the crash reports of a session among its entries, so their stack traces can be read there. The log itself only
 * has a line per crash, which the report replaces, and none for a crash the system told about later.
 */
internal fun mergeCrashReports(entries: List<LogEntry>, reports: List<CrashReport>): List<LogEntry> {
    if (reports.isEmpty()) return entries
    val result = entries.filterNot { entry ->
        entry.severity == Severity.Assert && entry.tag == CRASH_TAG && reports.any { "(${it.signature})" in entry.message }
    }.toMutableList()
    for (report in reports.sortedBy { it.timestampMs }) {
        val row = LogEntry(
            timestampMs = report.timestampMs,
            severity = Severity.Assert,
            tag = CRASH_TAG,
            message = if (report.message.isBlank()) report.title else "${report.title}: ${report.message}",
            throwable = report.stackTrace.ifBlank { null })
        // From the end: entries written after the crash are few, and their order must stay as it is
        val index = result.indexOfLast { it.timestampMs <= report.timestampMs } + 1
        result.add(index, row)
    }
    return result
}

private const val CRASH_TAG = "Crash"

/** A live entry the way it reads back from the file, so the two can be compared. */
internal fun LogEntry.asWritten(): LogEntry =
    LogFormat.parseEntries(asLogText()).singleOrNull() ?: this

/** As in the log file. */
internal fun LogEntry.asLogText(): String = buildString { LogFormat.appendEntry(this, this@asLogText) }

/** The newest of these rows that fit into [maxChars], oldest first, and how many they are. */
internal fun List<LogRow>.newestAsText(maxChars: Int): Pair<String, Int> {
    val parts = ArrayDeque<String>()
    var length = 0
    for (row in asReversed()) {
        val text = row.entry.asLogText()
        if (parts.isNotEmpty() && length + text.length > maxChars) break
        // A single entry can be larger than the limit too
        parts.addFirst(text.take(maxChars))
        length += text.length
    }
    return parts.joinToString("") to parts.size
}

internal fun localTime(epochMs: Long): LocalDateTime =
    Instant.fromEpochMilliseconds(epochMs).toLocalDateTime(TimeZone.currentSystemDefault())

internal fun LocalDateTime.timeText(withMillis: Boolean): String = buildString {
    append(pad(hour)).append(':').append(pad(minute))
    if (withMillis) append(':').append(pad(second)).append('.').append((nanosecond / 1_000_000).toString().padStart(3, '0'))
}

/** E.g. `2026-12-25 10:15`, which reads the same in every language. */
internal fun sessionDateText(epochMs: Long): String = localTime(epochMs).let { "${it.date} ${it.timeText(withMillis = false)}" }

private fun pad(value: Int) = value.toString().padStart(2, '0')
