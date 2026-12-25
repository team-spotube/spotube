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

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

// The parts of iOS crash reporting that need no Apple API, kept here so that they can be tested anywhere

private const val MAX_FRAMES = 200
private const val SIGABRT = 6
private val SIGNALS = mapOf(
    4 to "SIGILL", 5 to "SIGTRAP", SIGABRT to "SIGABRT", 8 to "SIGFPE", 9 to "SIGKILL", 10 to "SIGBUS", 11 to "SIGSEGV", 12 to "SIGSYS")

// 3   CoreFoundation   0x00000001803d4a48 -[NSArray objectAtIndex:] + 164
private val CALL_STACK_SYMBOL = Regex("""^\s*\d+\s+(\S.*?)\s+0x([0-9a-fA-F]+)\s+(.+?)(?:\s\+\s(\d+))?\s*$""")

/** `NSException.callStackSymbols` as frames. The addresses change on every launch, so they mustn't end up in names. */
internal fun nsExceptionStackTrace(symbols: List<String>): String = symbols.mapIndexed { index, line ->
    val match = CALL_STACK_SYMBOL.find(line) ?: return@mapIndexed line
    val (module, address, symbol, offset) = match.destructured
    nativeFrame(index, address, module.replace(' ', '_'), if (offset.isEmpty()) symbol else "$symbol+$offset")
}.joinToString("\n")

/** @property aborted the process called `abort()`, which is also how our own exception handlers end it. */
internal class MetricKitCrash(val crash: SystemCrash, val aborted: Boolean)

/**
 * Reads the JSON of one `MXCrashDiagnostic`. The JSON is used rather than the properties because some of those only
 * exist on newer systems than the oldest one supported. MetricKit doesn't symbolicate: frames are offsets into a binary.
 */
internal fun parseMetricKitCrash(json: String): MetricKitCrash? = runCatching {
    val root = Json.parseToJsonElement(json) as? JsonObject ?: return null
    val meta = root["diagnosticMetaData"] as? JsonObject ?: return null
    val signal = meta.text("signal")?.toIntOrNull()
    val reason = (meta["objectiveCexceptionReason"] ?: meta["exceptionReason"]) as? JsonObject
    val message = listOfNotNull(
        reason?.text("composedMessage"),
        meta.text("terminationReason"),
        meta.text("exceptionType")?.let { "exception type $it, code ${meta.text("exceptionCode") ?: "unknown"}" },
        meta.text("virtualMemoryRegionInfo"))
    MetricKitCrash(
        crash = SystemCrash(
            kind = CrashKind.Native,
            exceptionType = reason?.text("exceptionName") ?: signal?.let { SIGNALS[it] ?: "Signal $it" } ?: "Native crash",
            message = message.joinToString("; "),
            stackTrace = metricKitStackTrace(root["callStackTree"] as? JsonObject)),
        aborted = signal == SIGABRT)
}.getOrNull()

private fun metricKitStackTrace(tree: JsonObject?): String {
    val stacks = (tree?.get("callStacks") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    val crashed = stacks.find { it.text("threadAttributed") == "true" } ?: stacks.firstOrNull() ?: return ""
    val binaries = LinkedHashMap<String, String>()
    val frames = ArrayList<String>()
    var frame = (crashed["callStackRootFrames"] as? JsonArray)?.firstOrNull() as? JsonObject
    while (frame != null && frames.size < MAX_FRAMES) {
        val binary = frame.text("binaryName")?.replace(' ', '_') ?: "unknown"
        val offset = (frame.text("offsetIntoBinaryTextSegment")?.toLongOrNull() ?: 0L).toULong().toString(16)
        frame.text("binaryUUID")?.let { binaries[binary] = it }
        frames += nativeFrame(frames.size, offset, binary, "$binary 0x$offset")
        frame = (frame["subFrames"] as? JsonArray)?.firstOrNull() as? JsonObject
    }
    // Needed to find the dSYM that turns the offsets into names
    return (frames + "" + binaries.map { (name, uuid) -> "$name $uuid" }).joinToString("\n").trimEnd()
}

private fun JsonObject.text(key: String): String? =
    (get(key) as? JsonPrimitive)?.contentOrNull?.ifBlank { null }

/**
 * The session a MetricKit crash belongs to, or null if it is unknown or our own handler already reported the crash.
 * MetricKit only gives a time span, which can cover several launches.
 *
 * @param sessions newest first.
 */
internal fun sessionOfMetricKitCrash(sessions: List<LogSession>, beginMs: Long, endMs: Long, aborted: Boolean): String? {
    val within = sessions.filterIndexed { index, session ->
        val nextStart = sessions.getOrNull(index - 1)?.startedAtMs ?: Long.MAX_VALUE
        !session.isCurrent && session.startedAtMs <= endMs && nextStart >= beginMs
    }.ifEmpty { listOfNotNull(sessions.firstOrNull { !it.isCurrent && it.startedAtMs <= endMs }) }
    if (aborted && within.any { it.end == SessionEnd.Crashed }) return null
    return (within.find { it.end == SessionEnd.Unexpected } ?: within.find { it.end == SessionEnd.Background })?.id
}
