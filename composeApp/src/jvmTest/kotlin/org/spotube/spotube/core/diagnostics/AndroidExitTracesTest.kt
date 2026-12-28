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

import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AndroidExitTracesTest {
    private class Proto {
        private val out = ByteArrayOutputStream()
        fun varint(value: Long) {
            var rest = value
            while (rest and 0x7FL.inv() != 0L) {
                out.write(((rest and 0x7F) or 0x80).toInt())
                rest = rest ushr 7
            }
            out.write(rest.toInt())
        }

        fun number(field: Int, value: Long) = apply { varint(field.toLong() shl 3); varint(value) }
        fun bytes(field: Int, value: ByteArray) = apply {
            varint((field.toLong() shl 3) or 2)
            varint(value.size.toLong())
            out.write(value)
        }

        fun text(field: Int, value: String) = bytes(field, value.toByteArray())
        fun message(field: Int, block: Proto.() -> Unit) = bytes(field, Proto().apply(block).build())
        fun build(): ByteArray = out.toByteArray()
    }

    private fun Proto.thread(id: Long, name: String, vararg functions: String) = message(16) {
        number(1, id)
        message(2) {
            number(1, id)
            text(2, name)
            message(3) { text(1, "x0"); number(2, 0x5EC4E7) }
            for (function in functions) message(4) {
                number(1, 0x1234)
                text(4, function)
                number(5, 16)
                text(6, "/data/app/lib/arm64/libengine.so")
                text(8, "abcd")
            }
        }
    }

    private fun tombstone() = Proto().apply {
        number(5, 100)
        number(6, 102)
        message(10) {
            number(1, 11)
            text(2, "SIGSEGV")
            number(3, 1)
            text(4, "SEGV_MAPERR")
            number(8, 1)
            // Above Long.MAX_VALUE: tagged pointers use the top bits
            number(9, -16)
        }
        text(14, "boom")
        message(15) { text(1, "null pointer dereference") }
        thread(100, "main", "epoll_wait")
        thread(102, "decoder", "decode_frame", "run")
        message(18) { text(1, "private log buffer") }
    }.build()

    @Test
    fun readsTheCrashedThreadOfATombstone() {
        val crash = assertNotNull(parseTombstone(tombstone()))
        assertEquals("SIGSEGV", crash.exceptionType)
        assertEquals("SEGV_MAPERR; fault address 0xfffffffffffffff0; boom; null pointer dereference", crash.message)
        assertEquals("decoder", crash.threadName)
        assertEquals(
            "#00 pc 0000000000001234  /data/app/lib/arm64/libengine.so (decode_frame+16) BuildId: abcd",
            crash.stackTrace.lines().first())
        assertEquals(2, crash.stackTrace.lines().size)
        assertFalse("private" in crash.toString())
        assertEquals("SIGSEGV in decode_frame", CrashFingerprint.of(crash.exceptionType, crash.stackTrace).title)
    }

    @Test
    fun damagedTombstonesNeverThrow() {
        val whole = tombstone()
        for (size in whole.indices) parseTombstone(whole.copyOf(size))
        assertNull(parseTombstone(ByteArray(0)))
        assertNull(parseTombstone("*** *** *** text tombstone".toByteArray()))
        // Cut off in the log buffers, after everything that matters
        assertEquals(2, parseTombstone(whole.copyOf(whole.size - 5))?.stackTrace?.lines()?.size)
    }

    @Test
    fun anrTraceKeepsTheMainThreadAndWhoeverBlocksIt() {
        val trace = """
            ----- pid 100 at 2026-12-25 10:00:00 -----
            Cmd line: org.spotube.spotube

            suspend all histogram: Sum: 1ms

            "main" prio=5 tid=1 Blocked
              at org.spotube.spotube.Queue.load(Queue.kt:10)
              - waiting to lock <0x01> (a java.lang.Object) held by thread 12

            "idle" daemon prio=5 tid=2 Waiting
              at java.lang.Object.wait(Native method)

            "worker" prio=5 tid=12 Sleeping
              at org.spotube.spotube.Cache.write(Cache.kt:5)

            ----- end 100 -----
        """.trimIndent()
        val result = anrStackTrace(trace)
        assertTrue(result.startsWith("\"main\""))
        assertTrue("Cache.write" in result)
        assertFalse("idle" in result)
        assertEquals("ApplicationNotResponding in Queue.load", CrashFingerprint.of("ApplicationNotResponding", result).title)
        assertEquals("", anrStackTrace("no threads"))
    }

    @Test
    fun readingStopsAtTheCap() {
        val data = ByteArray(200_000) { it.toByte() }
        assertContentEquals(data, data.inputStream().readCapped(1_000_000))
        assertContentEquals(data.copyOf(100_000), data.inputStream().readCapped(100_000))
    }
}
