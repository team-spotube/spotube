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

import kotlin.time.Instant

enum class CrashKind {
    /** An exception nobody caught. */
    Exception,
    /** A signal or abort in native code. */
    Native,
    /** The app stopped responding (Android ANR). */
    NotResponding,
}

/** One crash, already redacted. Stored as a readable text file, so it can be shared as it is. */
data class CrashReport(
    val id: String,
    val sessionId: String,
    val timestampMs: Long,
    val kind: CrashKind,
    /** False when the app kept running, e.g. an exception on a desktop background thread. */
    val fatal: Boolean,
    val threadName: String,
    val exceptionType: String,
    val message: String,
    val stackTrace: String,
    /** Eight hex digits that are the same for the same crash across messages, line numbers and builds. */
    val signature: String,
    /** Short and readable, e.g. `IllegalStateException in QueueViewModel.load`. */
    val title: String,
    /** The session's header when it crashed; see [SessionInfoKeys]. */
    val info: Map<String, String>,
) {
    internal fun encode(): String = buildString {
        append(FIRST_LINE).append('\n')
        fun field(key: String, value: String) = append(key).append(": ").append(value.toSingleLine()).append('\n')
        field("id", id)
        field("session", sessionId)
        field("time", LogFormat.timestamp(timestampMs))
        field("kind", kind.name)
        field("fatal", fatal.toString())
        field("thread", threadName)
        field("exception", exceptionType)
        field("message", message)
        field("signature", signature)
        field("title", title)
        for ((key, value) in info) field("$INFO_PREFIX$key", value)
        append(TRACE_MARKER).append('\n').append(stackTrace)
    }

    companion object {
        private const val FIRST_LINE = "Spotube crash report"
        private const val INFO_PREFIX = "info."
        private const val TRACE_MARKER = "--- stack trace ---"

        /** Null when [text] isn't a crash report. A cut-off report keeps whatever fields it has. */
        internal fun decode(id: String, text: String): CrashReport? {
            if (!text.startsWith(FIRST_LINE)) return null
            val head = text.substringBefore("\n$TRACE_MARKER")
            val fields = head.lineSequence().drop(1).mapNotNull { line ->
                val separator = line.indexOf(": ")
                if (separator <= 0) null else line.substring(0, separator) to line.substring(separator + 2)
            }.toMap()
            val type = fields["exception"].orEmpty().ifEmpty { "Unknown" }
            return CrashReport(
                id = id,
                sessionId = fields["session"].orEmpty(),
                timestampMs = fields["time"]?.let(Instant::parseOrNull)?.toEpochMilliseconds() ?: 0L,
                kind = CrashKind.entries.find { it.name == fields["kind"] } ?: CrashKind.Exception,
                fatal = fields["fatal"] != "false",
                threadName = fields["thread"].orEmpty(),
                exceptionType = type,
                message = fields["message"].orEmpty(),
                stackTrace = text.substringAfter("$TRACE_MARKER\n", ""),
                signature = fields["signature"].orEmpty(),
                title = fields["title"] ?: type.substringAfterLast('.'),
                info = fields.filterKeys { it.startsWith(INFO_PREFIX) }.mapKeys { it.key.removePrefix(INFO_PREFIX) })
        }
    }
}

internal fun String.toSingleLine(): String = replace(LINE_BREAKS, " ").trim()

private val LINE_BREAKS = Regex("""\s*[\r\n]+\s*""")

/** What identifies a crash: the root cause's type and the top app frames, without line numbers or generated names. */
internal class CrashFingerprint(val signature: String, val title: String) {
    companion object {
        private const val APP_PACKAGE = "org.spotube."
        private const val MAX_FRAMES = 3
        private const val CAUSED_BY = "Caused by: "
        private val NATIVE_FRAME = Regex("""^#\d+\s+pc\s+[0-9a-fA-F]+\s+(\S+)(?:\s+\(([^+)]+))?""")
        // Lambda classes, numbered closures and coroutine plumbing change between builds
        private val GENERATED = Regex("""\$\${'$'}Lambda.*|\$\d+|\${'$'}lambda\b|\.invokeSuspend\b|\baccess\$""")

        fun of(exceptionType: String, stackTrace: String): CrashFingerprint {
            val lines = stackTrace.lines()
            val rootAt = lines.indexOfLast { it.startsWith(CAUSED_BY) }
            val rootType = if (rootAt < 0) exceptionType else
                lines[rootAt].removePrefix(CAUSED_BY).substringBefore(':').trim().ifEmpty { exceptionType }
            val rootFrames = frames(lines.drop(rootAt.coerceAtLeast(0)))
            // A cause thrown deep inside a library leaves the app's frames to the outer trace
            val frames = rootFrames.filter(::isAppFrame).ifEmpty { frames(lines).filter(::isAppFrame) }
                .ifEmpty { rootFrames }.distinct().take(MAX_FRAMES)
            val shortType = rootType.substringAfterLast('.').substringAfterLast('$')
            return CrashFingerprint(
                signature = fnv1a((listOf(shortType) + frames).joinToString("|")),
                title = frames.firstOrNull()?.let { "$shortType in ${shortFrame(it)}" } ?: shortType)
        }

        private fun isAppFrame(frame: String) =
            // The crash handler itself must not become the signature
            frame.startsWith(APP_PACKAGE) && ".core.diagnostics." !in frame

        private fun frames(lines: List<String>): List<String> {
            var suppressed = false
            return lines.mapNotNull { raw ->
                val line = raw.trim()
                if (raw.startsWith(CAUSED_BY)) suppressed = false
                if (line.startsWith("Suppressed: ")) suppressed = true
                if (suppressed) null else parseFrame(line)
            }
        }

        private fun parseFrame(line: String): String? {
            NATIVE_FRAME.find(line)?.let { match ->
                return match.groupValues[2].ifEmpty { match.groupValues[1].substringAfterLast('/') }
            }
            if (!line.startsWith("at ")) return null
            val name = if ("kfun:" in line) {
                // Kotlin/Native: at 3  ComposeApp  0x1046  kfun:org.spotube.Foo#bar(kotlin.String){} + 12
                line.substringAfter("kfun:").takeWhile { it != '(' && it != ' ' }.replace('#', '.')
            } else {
                line.removePrefix("at ").substringBefore('(').substringAfterLast('/')
            }
            return GENERATED.replace(name, "").trim().ifEmpty { null }
        }

        /** `org.spotube.spotube.modules.Queue$load.run` -> `Queue.load` */
        private fun shortFrame(frame: String): String {
            val parts = frame.split('.', '$').filter { it.isNotEmpty() && it != "Companion" }
            val classAt = parts.indexOfFirst { it.first().isUpperCase() }
            return (if (classAt < 0) parts.takeLast(2) else parts.drop(classAt).take(2)).joinToString(".")
        }

        private fun fnv1a(text: String): String {
            var hash = 0x811C9DC5u
            for (byte in text.encodeToByteArray()) hash = (hash xor byte.toUByte().toUInt()) * 0x01000193u
            return hash.toString(16).padStart(8, '0')
        }
    }
}
