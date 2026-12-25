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

import java.io.InputStream

// Readers for the traces in Android's ApplicationExitInfo. Free of Android APIs, so that desktop tests cover them.

/** Reads at most [limit] bytes; the rest is ignored. */
internal fun InputStream.readCapped(limit: Int): ByteArray {
    var buffer = ByteArray(minOf(limit, 64 * 1024))
    var size = 0
    while (size < limit) {
        if (size == buffer.size) buffer = buffer.copyOf(minOf(limit, buffer.size * 2))
        val read = read(buffer, size, buffer.size - size)
        if (read < 0) break
        size += read
    }
    return buffer.copyOf(size)
}

private val HELD_BY = Regex("""held by thread (\d+)""")
private const val MAX_LOCK_HOLDERS = 4

/**
 * The main thread of an ANR trace, and the threads whose locks it is waiting for. The hundreds of idle ones would only
 * hide those.
 */
internal fun anrStackTrace(trace: String): String {
    val threads = trace.split(Regex("""\r?\n\s*\r?\n""")).map { it.trim('\r', '\n') }.filter { it.startsWith('"') }
    var thread = threads.find { it.startsWith("\"main\"") } ?: return ""
    val chain = mutableListOf(thread)
    while (chain.size <= MAX_LOCK_HOLDERS) {
        val holder = HELD_BY.find(thread)?.groupValues?.get(1) ?: break
        thread = threads.find { Regex("""\btid=$holder\b""") in it.lineSequence().first() } ?: break
        if (thread in chain) break
        chain += thread
    }
    return chain.joinToString("\n\n")
}

/**
 * Reads a native crash's tombstone, a protobuf message (`tombstone.proto` in AOSP). Only the signal, the abort message
 * and the crashed thread's backtrace are taken: registers, memory, open files and log buffers can hold anything. A
 * tombstone cut off by the size cap gives whatever it still has.
 */
internal fun parseTombstone(bytes: ByteArray): SystemCrash? = runCatching {
    var crashedThreadId = -1L
    var signal = ""
    var signalCode = ""
    var faultAddress: String? = null
    var abortMessage = ""
    val causes = ArrayList<String>()
    val threads = HashMap<Long, ProtoMessage>()
    ProtoMessage(bytes).forEachField { field ->
        when (field.number) {
            6 -> crashedThreadId = field.value
            10 -> {
                var hasAddress = false
                var address = 0L
                field.message().forEachField {
                    when (it.number) {
                        2 -> signal = it.text()
                        4 -> signalCode = it.text()
                        8 -> hasAddress = it.value != 0L
                        9 -> address = it.value
                    }
                }
                if (hasAddress) faultAddress = "0x${address.toULong().toString(16)}"
            }
            14 -> abortMessage = field.text()
            15 -> field.message().forEachField { if (it.number == 1) causes += it.text() }
            16 -> {
                var id = 0L
                var thread: ProtoMessage? = null
                field.message().forEachField {
                    when (it.number) {
                        1 -> id = it.value
                        2 -> thread = it.message()
                    }
                }
                thread?.let { threads[id] = it }
            }
        }
    }
    var threadName = ""
    val frames = ArrayList<String>()
    threads[crashedThreadId]?.forEachField { field ->
        when (field.number) {
            2 -> threadName = field.text()
            4 -> frames += tombstoneFrame(frames.size, field.message())
        }
    }
    if (signal.isEmpty() && frames.isEmpty()) return null
    SystemCrash(
        kind = CrashKind.Native,
        exceptionType = signal.ifEmpty { "Native crash" },
        message = (listOf(signalCode, faultAddress?.let { "fault address $it" }.orEmpty(), abortMessage) + causes)
            .filter { it.isNotBlank() }.joinToString("; "),
        stackTrace = frames.joinToString("\n"),
        threadName = threadName)
}.getOrNull()

private fun tombstoneFrame(index: Int, frame: ProtoMessage): String {
    var address = 0L
    var function = ""
    var offset = 0L
    var file = ""
    var buildId = ""
    frame.forEachField {
        when (it.number) {
            1 -> address = it.value
            4 -> function = it.text()
            5 -> offset = it.value
            6 -> file = it.text()
            8 -> buildId = it.text()
        }
    }
    val symbol = if (function.isEmpty()) null else "$function+$offset"
    return nativeFrame(index, address.toULong().toString(16), file.ifEmpty { "<unknown>" }, symbol) +
        if (buildId.isEmpty()) "" else " BuildId: $buildId"
}

/** Just enough of the protobuf wire format to walk a message. */
private class ProtoMessage(private val bytes: ByteArray, private val start: Int = 0, private val end: Int = bytes.size) {
    /** [value] is the number of a varint or fixed field; [text] and [message] are for length-delimited ones. */
    class Field(val number: Int, val value: Long, private val bytes: ByteArray, private val start: Int, private val end: Int) {
        fun text() = String(bytes, start, end - start, Charsets.UTF_8)
        fun message() = ProtoMessage(bytes, start, end)
    }

    private var position = start

    /** Stops at the end or at the first thing that isn't valid. */
    fun forEachField(action: (Field) -> Unit) {
        position = start
        while (position < end) {
            val key = varint() ?: return
            val number = (key ushr 3).toInt()
            when ((key and 7).toInt()) {
                0 -> action(Field(number, varint() ?: return, bytes, position, position))
                1 -> action(Field(number, fixed(8) ?: return, bytes, position, position))
                2 -> {
                    val length = varint() ?: return
                    if (length < 0) return
                    val from = position
                    position = if (length > end - from) end else from + length.toInt()
                    action(Field(number, 0, bytes, from, position))
                }
                5 -> action(Field(number, fixed(4) ?: return, bytes, position, position))
                else -> return
            }
        }
    }

    private fun varint(): Long? {
        var result = 0L
        var shift = 0
        while (position < end && shift < 64) {
            val byte = bytes[position++].toLong()
            result = result or ((byte and 0x7F) shl shift)
            if (byte and 0x80 == 0L) return result
            shift += 7
        }
        return null
    }

    private fun fixed(size: Int): Long? {
        if (end - position < size) return null
        var result = 0L
        for (i in 0 until size) result = result or ((bytes[position + i].toLong() and 0xFF) shl (8 * i))
        position += size
        return result
    }
}
