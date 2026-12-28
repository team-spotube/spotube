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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.BufferedSink
import okio.FileSystem
import okio.Path
import okio.SYSTEM
import okio.buffer
import okio.use
import okio.utf8Size
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.fetchAndIncrement
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import kotlin.time.TimeSource

/**
 * @property maxSessionBytes a session file past this size loses its oldest entries.
 * @property keptAfterTrimBytes how much of the newest text survives that.
 * @property queueCapacity entries waiting for the writer; more are dropped and counted.
 */
data class DiagnosticsLimits(
    val maxSessionBytes: Long = 2L * 1024 * 1024,
    val keptAfterTrimBytes: Long = 1L * 1024 * 1024,
    val maxSessions: Int = 5,
    val maxCrashReports: Int = 10,
    val queueCapacity: Int = 1024,
    val maxMessageChars: Int = 8 * 1024,
    val maxStackTraceChars: Int = 32 * 1024,
)

/**
 * Writes this launch's session file and crash reports, and reads all of them back. Everything is redacted before it
 * reaches the disk.
 *
 * Recording never blocks or throws: entries go into a bounded queue that a background coroutine drains, flushing after
 * every batch (so warnings and errors are on disk as soon as the writer runs). A crashing thread writes its report
 * itself and then drains the queue with [flushBlocking]. All file access of the running session happens under [lock].
 *
 * Nothing here may log through Kermit: its own log writer feeds this class.
 */
@OptIn(ExperimentalAtomicApi::class)
class DiagnosticsRecorder(
    private val directory: Path,
    info: Map<String, String> = emptyMap(),
    private val redactor: LogRedactor = LogRedactor(),
    private val limits: DiagnosticsLimits = DiagnosticsLimits(),
    private val fileSystem: FileSystem = FileSystem.SYSTEM,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private class RawEntry(
        val timestampMs: Long,
        val severity: Severity,
        val tag: String,
        val message: String,
        val throwable: Throwable?,
        val breadcrumb: BreadcrumbType?,
    )

    private val startedAtMs = now()

    /** Sorts by start time, e.g. `20261225-101500-3fa9`. */
    val sessionId: String = newSessionId(startedAtMs)
    private val file = sessionFile(sessionId)

    private val lock = Mutex()
    private val queue = Channel<RawEntry>(limits.queueCapacity)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val dropped = AtomicInt(0)
    private val crashCount = AtomicInt(0)
    private val nonFatalCount = AtomicInt(0)
    @Volatile
    private var lastCrash: Throwable? = null

    /** The header as it should be; the writer appends whatever differs from [writtenInfo]. */
    private val wantedInfo = MutableStateFlow(cleanInfo(info))

    // Guarded by lock
    private var writtenInfo: Map<String, String> = emptyMap()
    private var sink: BufferedSink? = null
    private var size = 0L
    private var failures = 0
    private var failedAtMs = 0L
    private var unwritten = 0

    private val _liveEntries = MutableSharedFlow<LogEntry>(extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Entries of the running session as they are written, for a live view. */
    val liveEntries: SharedFlow<LogEntry> = _liveEntries.asSharedFlow()

    private val _earlierCrashes = MutableStateFlow(0)

    /** Counts the crashes of earlier sessions reported during this one. Some systems only tell a while after the start. */
    val earlierCrashes: StateFlow<Int> = _earlierCrashes.asStateFlow()

    init {
        wake.trySend(Unit)
        scope.launch {
            runCatching { lock.withLock { removeOldFiles() } }
            for (signal in wake) runCatching { lock.withLock { drain() } }
        }
    }

    // Recording

    fun record(
        severity: Severity,
        tag: String,
        message: String,
        throwable: Throwable? = null,
        breadcrumb: BreadcrumbType? = null,
    ) {
        // Clipped here so a huge message isn't held by the queue; redaction happens on the writer
        val entry = RawEntry(now(), severity, tag, clipMiddle(message, limits.maxMessageChars), throwable, breadcrumb)
        if (!queue.trySend(entry).isSuccess) dropped.fetchAndIncrement()
        wake.trySend(Unit)
    }

    /** Adds or replaces header lines of the running session. A blank value is stored as `-`. */
    fun updateInfo(info: Map<String, String>) {
        val clean = cleanInfo(info)
        wantedInfo.update { it + clean }
        wake.trySend(Unit)
    }

    /**
     * Writes everything recorded so far on the calling thread, for when the process is about to end. Gives up after
     * [timeout] if the writer holds the file, and never throws.
     */
    fun flushBlocking(timeout: Duration = 500.milliseconds): Boolean = try {
        val started = TimeSource.Monotonic.markNow()
        var locked = lock.tryLock()
        while (!locked && started.elapsedNow() < timeout) {
            runCatching { blockingSleep(2) }
            locked = lock.tryLock()
        }
        if (locked) {
            try {
                drain(evenIfFailing = true)
            } finally {
                lock.unlock()
            }
        }
        locked && failures == 0
    } catch (_: Throwable) {
        false
    }

    suspend fun flush() {
        withContext(Dispatchers.IO) { lock.withLock { drain() } }
    }

    // Crashes

    fun recordCrash(throwable: Throwable, threadName: String, fatal: Boolean): CrashReport? {
        // Chained handlers may hand over the same exception twice
        if (lastCrash === throwable) return null
        lastCrash = throwable
        val type = runCatching { throwable::class.qualifiedName ?: throwable::class.simpleName }.getOrNull() ?: "Throwable"
        val trace = runCatching { throwable.stackTraceToString() }.getOrElse { type }
        return recordCrash(CrashKind.Exception, type, runCatching { throwable.message }.getOrNull().orEmpty(), trace, threadName, fatal)
    }

    /** Writes the report first, then the rest of the log: the report is what matters if the process dies midway. */
    fun recordCrash(
        kind: CrashKind,
        exceptionType: String,
        message: String,
        stackTrace: String,
        threadName: String,
        fatal: Boolean,
        sessionId: String = this.sessionId,
        timestampMs: Long = now(),
    ): CrashReport? = try {
        // Counted apart: a background thread failing in a loop must neither fill the disk nor hide the crash that ends the app
        val number = (if (fatal) crashCount else nonFatalCount).fetchAndIncrement()
        if (!isSafeId(sessionId) || number >= MAX_REPORTS_PER_LAUNCH || isAlreadyReported(sessionId, fatal)) {
            null
        } else {
            val fingerprint = CrashFingerprint.of(exceptionType, stackTrace)
            val report = CrashReport(
                id = "$CRASH_PREFIX$sessionId-${(timestampMs % 100_000).toString().padStart(5, '0')}${fatalMark(fatal)}$number",
                sessionId = sessionId,
                timestampMs = timestampMs,
                kind = kind,
                fatal = fatal,
                threadName = redactor.redact(threadName).toSingleLine(),
                exceptionType = exceptionType,
                message = redactor.redact(clipMiddle(message, limits.maxMessageChars)).toSingleLine(),
                stackTrace = redactor.redact(clipMiddle(stackTrace, limits.maxStackTraceChars)),
                signature = fingerprint.signature,
                title = fingerprint.title,
                info = if (sessionId == this.sessionId) publicInfo(wantedInfo.value) else publicInfo(readInfo(sessionId)))
            fileSystem.createDirectories(directory)
            fileSystem.write(crashFile(report.id)) { writeUtf8(report.encode()) }
            if (sessionId == this.sessionId) {
                record(Severity.Assert, "Crash", "${report.title} (${report.signature}) on thread ${report.threadName}")
                flushBlocking()
            } else if (fatal) {
                _earlierCrashes.update { it + 1 }
            }
            report
        }
    } catch (_: Throwable) {
        null
    }

    /** The system tells about old crashes on every launch, including those the exception handler already reported. */
    private fun isAlreadyReported(sessionId: String, fatal: Boolean): Boolean {
        val prefix = "$CRASH_PREFIX$sessionId-"
        // A caught exception earlier in that session must not hide the crash that ended it
        return sessionId != this.sessionId &&
            crashFiles().any { it.name.startsWith(prefix) && fatalMark(fatal) in it.name.removePrefix(prefix).removeSuffix(CRASH_SUFFIX) }
    }

    private fun fatalMark(fatal: Boolean): Char = if (fatal) 'f' else 'n'

    // Reading and deleting

    /** All sessions, newest first. */
    suspend fun sessions(): List<LogSession> = onDisk {
        flush()
        val crashed = crashReportsOnDisk().filter { it.fatal }.mapTo(HashSet()) { it.sessionId }
        sessionIds().mapNotNull { id -> runCatching { describe(id, crashed) }.getOrNull() }
    }

    suspend fun readSession(id: String): SessionLog? = onDisk {
        val text = readSessionText(id) ?: return@onDisk null
        val crashed = crashReportsOnDisk().any { it.fatal && it.sessionId == id }
        SessionLog(describe(id, if (crashed) setOf(id) else emptySet()), LogFormat.parseEntries(text))
    }

    /** The file as it is, for sharing. */
    suspend fun readSessionText(id: String): String? = onDisk {
        when {
            !isSafeId(id) -> null
            // The writer may replace the file while trimming it
            id == sessionId -> lock.withLock {
                drain()
                readTextOrNull(file)
            }
            else -> readTextOrNull(sessionFile(id))
        }
    }

    /** All readable crash reports, newest first. */
    suspend fun crashReports(): List<CrashReport> = onDisk { crashReportsOnDisk() }

    suspend fun readCrashReportText(id: String): String? = onDisk {
        if (isSafeId(id)) readTextOrNull(crashFile(id)) else null
    }

    /** Deletes a session's log; the running one is emptied instead. Crash reports stay. A file that can't be deleted stays too. */
    suspend fun deleteSession(id: String) = onDisk {
        when {
            !isSafeId(id) -> Unit
            id == sessionId -> lock.withLock {
                drain()
                runCatching { rewrite("") }
                Unit
            }
            else -> deleteQuietly(sessionFile(id))
        }
    }

    suspend fun deleteCrashReport(id: String) = onDisk {
        if (isSafeId(id)) deleteQuietly(crashFile(id))
    }

    suspend fun clear() = onDisk {
        crashFiles().forEach(::deleteQuietly)
        // The running session may only exist in the queue so far
        (sessionIds() + sessionId).distinct().forEach { deleteSession(it) }
    }

    // Everything below that touches the running session needs the lock

    private fun drain(evenIfFailing: Boolean = false) {
        if (failures >= MAX_FAILURES && !evenIfFailing && now() - failedAtMs in 0 until RETRY_AFTER_MS) {
            // The disk is full or read-only. Keep the queue moving, but only try again after a while.
            while (queue.tryReceive().isSuccess) unwritten++
            return
        }
        val out = StringBuilder()
        val written = ArrayList<LogEntry>()
        // At most one queue's worth, so a crashing thread can't be kept here by others that keep logging
        var budget = limits.queueCapacity
        while (budget-- > 0) {
            val entry = clean(queue.tryReceive().getOrNull() ?: break)
            LogFormat.appendEntry(out, entry)
            written += entry
        }
        if (budget < 0) wake.trySend(Unit)
        val lost = dropped.exchange(0)
        if (lost > 0) {
            val entry = LogEntry(now(), Severity.Warn, TAG, "$lost log entries were dropped because too many arrived at once")
            LogFormat.appendEntry(out, entry)
            written += entry
        }
        if (unwritten > 0) {
            LogFormat.appendEntry(out, LogEntry(now(), Severity.Warn, TAG, "$unwritten log entries could not be written"))
        }
        try {
            val target = open()
            val info = wantedInfo.value
            for ((key, value) in info) if (writtenInfo[key] != value) LogFormat.appendInfo(out, key, value)
            if (out.isNotEmpty()) {
                val text = out.toString()
                target.writeUtf8(text)
                target.flush()
                size += text.utf8Size()
            }
            writtenInfo = info
            unwritten = 0
            if (size > limits.maxSessionBytes) trim()
            failures = 0
        } catch (_: Throwable) {
            failures++
            failedAtMs = now()
            unwritten += written.size
            closeQuietly()
        }
        written.forEach(_liveEntries::tryEmit)
    }

    private fun clean(raw: RawEntry): LogEntry = try {
        LogEntry(
            timestampMs = raw.timestampMs,
            severity = raw.severity,
            tag = raw.breadcrumb?.name ?: raw.tag,
            message = redactor.redact(raw.message),
            throwable = raw.throwable?.let { redactor.redact(clipMiddle(it.stackTraceToString(), limits.maxStackTraceChars)) },
            breadcrumb = raw.breadcrumb)
    } catch (e: Throwable) {
        // Never fall back to the raw text: it wasn't redacted
        LogEntry(raw.timestampMs, raw.severity, raw.tag, "This entry could not be recorded (${e::class.simpleName})")
    }

    private fun open(): BufferedSink = sink ?: run {
        fileSystem.createDirectories(directory)
        val existing = fileSystem.metadataOrNull(file)?.size ?: 0L
        val opened = fileSystem.appendingSink(file).buffer()
        size = existing
        if (existing == 0L) {
            val header = header()
            opened.writeUtf8(header)
            // Must be on disk even if nothing is ever logged: it tells how this session ended
            opened.flush()
            size = header.utf8Size()
        }
        opened.also { sink = it }
    }

    private fun header(): String = buildString {
        append("# Spotube diagnostics log\n")
        LogFormat.appendInfo(this, "session", sessionId)
        LogFormat.appendInfo(this, "started", LogFormat.timestamp(startedAtMs))
        val info = wantedInfo.value
        for ((key, value) in info) LogFormat.appendInfo(this, key, value)
        writtenInfo = info
    }

    /** Drops the oldest entries. The newest matter most, and the header is kept. */
    private fun trim() {
        closeQuietly()
        val tail = fileSystem.openReadOnly(file).use { handle ->
            val start = (handle.size() - limits.keptAfterTrimBytes).coerceAtLeast(0)
            handle.source(start).buffer().use { it.readUtf8() }
        }.substringAfter('\n')
        val note = LogEntry(now(), Severity.Info, TAG, "Older entries of this session were removed to save space")
        rewrite(buildString { LogFormat.appendEntry(this, note) } + tail)
    }

    private fun rewrite(entries: String) {
        closeQuietly()
        val text = header() + entries
        val temporary = directory / "${file.name}$TEMPORARY_SUFFIX"
        try {
            fileSystem.write(temporary) { writeUtf8(text) }
            fileSystem.atomicMove(temporary, file)
        } catch (_: Throwable) {
            // Something else has the file open (Windows). Writing in place still keeps the size bounded.
            runCatching { fileSystem.delete(temporary, mustExist = false) }
            fileSystem.write(file) { writeUtf8(text) }
        }
    }

    private fun closeQuietly() {
        runCatching { sink?.close() }
        sink = null
    }

    private fun removeOldFiles() {
        fileSystem.listOrNull(directory)?.filter { it.name.endsWith(TEMPORARY_SUFFIX) }?.forEach(::deleteQuietly)
        val others = sessionIds().filter { it != sessionId }.reversed()
        val excess = others.size - (limits.maxSessions - 1)
        if (excess > 0) {
            // Oldest first, but brief launches before any other
            val (brief, rest) = others.partition(::isBriefLaunch)
            (brief + rest).take(excess).forEach { deleteQuietly(sessionFile(it)) }
        }
        crashFiles().drop(limits.maxCrashReports).forEach(::deleteQuietly)
    }

    /**
     * Opening the desktop app while it already runs starts a process that quits at once. A few of those must not push
     * out the log of the running app or of a crash. A startup crash is just as brief, and its exit hook ran too.
     */
    private fun isBriefLaunch(id: String): Boolean = runCatching {
        if (crashFiles().any { it.name.startsWith("$CRASH_PREFIX$id-") }) return false
        val lastWrite = fileSystem.metadataOrNull(sessionFile(id))?.lastModifiedAtMillis ?: return false
        lastWrite - parseSessionTime(id) in 0..BRIEF_LAUNCH_MS && readInfo(id)[SessionInfoKeys.EXIT] == EXIT_CLEAN
    }.getOrDefault(false)

    private fun deleteQuietly(path: Path) {
        runCatching { fileSystem.delete(path, mustExist = false) }
    }

    // Files

    private fun describe(id: String, crashed: Set<String>): LogSession {
        val info = readInfo(id)
        return LogSession(
            id = id,
            startedAtMs = parseSessionTime(id),
            sizeBytes = fileSystem.metadataOrNull(sessionFile(id))?.size ?: 0L,
            info = publicInfo(info),
            end = when {
                id == sessionId -> SessionEnd.Running
                id in crashed -> SessionEnd.Crashed
                info[SessionInfoKeys.EXIT] == EXIT_CLEAN -> SessionEnd.Clean
                info[SessionInfoKeys.STATE] == STATE_FOREGROUND -> SessionEnd.Unexpected
                else -> SessionEnd.Background
            })
    }

    private fun readInfo(id: String): Map<String, String> {
        if (id == sessionId) return wantedInfo.value
        val info = LinkedHashMap<String, String>()
        runCatching {
            fileSystem.read(sessionFile(id)) {
                while (true) {
                    val line = readUtf8Line() ?: break
                    LogFormat.parseInfo(line)?.let { (key, value) -> info[key] = value }
                }
            }
        }
        return info
    }

    private fun publicInfo(info: Map<String, String>) = info.filterKeys { it !in INTERNAL_KEYS }

    /** Newest first; the names start with the time. */
    private fun sessionIds(): List<String> = fileSystem.listOrNull(directory).orEmpty().map { it.name }
        .filter { it.startsWith(SESSION_PREFIX) && it.endsWith(SESSION_SUFFIX) }
        .map { it.removePrefix(SESSION_PREFIX).removeSuffix(SESSION_SUFFIX) }
        .sortedDescending()

    private fun crashFiles(): List<Path> = fileSystem.listOrNull(directory).orEmpty()
        .filter { it.name.startsWith(CRASH_PREFIX) && it.name.endsWith(CRASH_SUFFIX) }
        .sortedByDescending { it.name }

    private fun crashReportsOnDisk(): List<CrashReport> = crashFiles()
        .mapNotNull { path -> readTextOrNull(path)?.let { CrashReport.decode(path.name.removeSuffix(CRASH_SUFFIX), it) } }
        .sortedByDescending { it.timestampMs }

    private fun readTextOrNull(path: Path): String? =
        runCatching { if (fileSystem.exists(path)) fileSystem.read(path) { readUtf8() } else null }.getOrNull()

    private fun sessionFile(id: String) = directory / "$SESSION_PREFIX$id$SESSION_SUFFIX"

    private fun crashFile(id: String) = directory / "$id$CRASH_SUFFIX"

    private suspend fun <T> onDisk(block: suspend () -> T): T = withContext(Dispatchers.IO) { block() }

    private fun cleanInfo(info: Map<String, String>): Map<String, String> = info.entries.associate { (key, value) ->
        key.toSingleLine().replace(": ", " ") to
            runCatching { redactor.redact(clipMiddle(value, MAX_INFO_CHARS)).toSingleLine() }.getOrDefault("").ifEmpty { "-" }
    }

    internal companion object {
        const val STATE_FOREGROUND = "foreground"
        const val STATE_BACKGROUND = "background"
        const val EXIT_CLEAN = "clean"
        private const val TAG = "Diagnostics"
        private const val SESSION_PREFIX = "session-"
        private const val SESSION_SUFFIX = ".log"
        private const val CRASH_PREFIX = "crash-"
        private const val CRASH_SUFFIX = ".txt"
        private const val TEMPORARY_SUFFIX = ".tmp"
        private const val MAX_FAILURES = 5
        private const val RETRY_AFTER_MS = 30_000L
        private const val BRIEF_LAUNCH_MS = 10_000L
        private const val MAX_REPORTS_PER_LAUNCH = 5
        private const val MAX_INFO_CHARS = 2_000
        private val INTERNAL_KEYS = setOf("session", "started", SessionInfoKeys.STATE, SessionInfoKeys.EXIT)

        /** Ids come back from the UI and become file names. */
        private fun isSafeId(id: String) = id.isNotEmpty() && id.length <= 80 && id.all { it.isLetterOrDigit() || it == '-' }

        private fun newSessionId(epochMs: Long): String {
            val time = LogFormat.timestamp(epochMs).substringBefore('.').replace("-", "").replace(":", "").replace('T', '-')
            return "$time-${Random.nextInt(0x10000).toString(16).padStart(4, '0')}"
        }

        private fun parseSessionTime(id: String): Long = runCatching {
            val digits = id.filter { it.isDigit() }
            fun part(from: Int, length: Int) = digits.substring(from, from + length)
            Instant.parse(
                "${part(0, 4)}-${part(4, 2)}-${part(6, 2)}T${part(8, 2)}:${part(10, 2)}:${part(12, 2)}Z").toEpochMilliseconds()
        }.getOrDefault(0L)
    }
}
