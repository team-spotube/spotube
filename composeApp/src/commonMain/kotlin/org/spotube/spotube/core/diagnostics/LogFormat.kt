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

import co.touchlab.kermit.Severity
import kotlin.time.Instant

/**
 * The text format of a session file. Entries start with a fixed-width UTC timestamp, later lines are indented, and
 * lines starting with `#` are session info, where the last value of a key wins:
 * ```
 * # app: 6.2.0 (49)
 * 2026-12-25T10:15:00.123Z W [LocalServer] Could not start
 *     | second line of the message
 *     ! java.net.BindException: Address already in use
 * 2026-12-25T10:15:01.000Z I [#Screen] Home
 * ```
 */
internal object LogFormat {
    private const val MESSAGE_INDENT = "    | "
    private const val THROWABLE_INDENT = "    ! "
    private const val TIMESTAMP_LENGTH = 24
    private const val MAX_TAG_LENGTH = 60

    /** ISO-8601 in UTC, always with three decimals so it has a fixed width. */
    fun timestamp(epochMs: Long): String {
        val text = Instant.fromEpochMilliseconds(epochMs).toString()
        return if ('.' in text) text else text.removeSuffix("Z") + ".000Z"
    }

    fun appendEntry(out: StringBuilder, entry: LogEntry) {
        val tag = entry.breadcrumb?.let { "#${it.name}" } ?: cleanTag(entry.tag)
        out.append(timestamp(entry.timestampMs)).append(' ').append(entry.severity.letter)
            .append(" [").append(tag).append("] ")
        cleanText(entry.message).split('\n').forEachIndexed { index, line ->
            if (index > 0) out.append(MESSAGE_INDENT)
            out.append(line).append('\n')
        }
        entry.throwable?.let { throwable ->
            for (line in cleanText(throwable).trimEnd().split('\n')) out.append(THROWABLE_INDENT).append(line).append('\n')
        }
    }

    fun appendInfo(out: StringBuilder, key: String, value: String) {
        out.append("# ").append(key).append(": ").append(value).append('\n')
    }

    /** Returns the key and value of an info line, or null for any other line. */
    fun parseInfo(line: String): Pair<String, String>? {
        if (!line.startsWith("# ")) return null
        val separator = line.indexOf(": ")
        return if (separator < 3) null else line.substring(2, separator) to line.substring(separator + 2)
    }

    /** Reads what it can: anything unrecognised (a cut-off line, zeros after a power loss) is skipped. */
    fun parseEntries(text: String): List<LogEntry> {
        val entries = ArrayList<LogEntry>()
        var head: LogEntry? = null
        val message = StringBuilder()
        val throwable = StringBuilder()
        fun finish() {
            head?.let {
                entries += it.copy(message = message.toString(), throwable = throwable.toString().ifEmpty { null })
            }
        }
        for (line in text.lineSequence()) {
            val next = parseHead(line)
            when {
                next != null -> {
                    finish()
                    head = next
                    message.clear().append(next.message)
                    throwable.clear()
                }
                head == null -> Unit
                line.startsWith(MESSAGE_INDENT) -> message.append('\n').append(line, MESSAGE_INDENT.length, line.length)
                line.startsWith(THROWABLE_INDENT) -> {
                    if (throwable.isNotEmpty()) throwable.append('\n')
                    throwable.append(line, THROWABLE_INDENT.length, line.length)
                }
            }
        }
        finish()
        return entries
    }

    private fun parseHead(line: String): LogEntry? {
        if (line.length < TIMESTAMP_LENGTH + 5 || line[10] != 'T' || line[TIMESTAMP_LENGTH - 1] != 'Z' ||
            line[TIMESTAMP_LENGTH] != ' ' || !line.startsWith(" [", TIMESTAMP_LENGTH + 2)
        ) return null
        val time = Instant.parseOrNull(line.substring(0, TIMESTAMP_LENGTH)) ?: return null
        val severity = Severity.entries.find { it.letter == line[TIMESTAMP_LENGTH + 1] } ?: return null
        val tagStart = TIMESTAMP_LENGTH + 4
        val tagEnd = line.indexOf(']', tagStart)
        if (tagEnd < 0) return null
        val tag = line.substring(tagStart, tagEnd)
        val breadcrumb = if (tag.startsWith('#')) BreadcrumbType.entries.find { it.name == tag.substring(1) } else null
        return LogEntry(
            timestampMs = time.toEpochMilliseconds(),
            severity = severity,
            tag = breadcrumb?.name ?: tag,
            message = line.substring((tagEnd + 2).coerceAtMost(line.length)),
            breadcrumb = breadcrumb)
    }

    private fun cleanTag(tag: String): String =
        tag.take(MAX_TAG_LENGTH).map { if (it == ']' || it < ' ') '_' else it }.joinToString("").trimStart('#')

    private fun cleanText(text: String): String {
        val lines = text.replace("\r\n", "\n").replace('\r', '\n')
        if (lines.none { it < ' ' && it != '\n' && it != '\t' }) return lines
        return lines.map { if (it < ' ' && it != '\n' && it != '\t') ' ' else it }.joinToString("")
    }
}

internal val Severity.letter: Char
    get() = when (this) {
        Severity.Verbose -> 'V'
        Severity.Debug -> 'D'
        Severity.Info -> 'I'
        Severity.Warn -> 'W'
        Severity.Error -> 'E'
        Severity.Assert -> 'A'
    }
