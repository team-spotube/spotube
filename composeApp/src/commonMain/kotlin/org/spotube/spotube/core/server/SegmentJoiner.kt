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

package org.spotube.spotube.core.server

import okio.Buffer
import okio.FileHandle
import okio.IOException

/** Where the bytes of one part of a stream are: [length] bytes at [offset] of [file]. */
internal class StoredPart(val file: FileHandle, val offset: Long, val length: Long, val durationMs: Long)

/**
 * Joins the parts of a segmented stream into one file that players can open and seek in like any
 * other. Bytes put one after the other would play, but not seek: MP4 fragments need one index
 * (`sidx`) for all of them and WebM needs Cues and a duration, so those are written here.
 *
 * Returns the content type; throws [IOException] for anything that can't be joined faithfully.
 */
internal fun joinSegments(init: StoredPart?, segments: List<StoredPart>, output: FileHandle): String {
    val first = init ?: segments.first()
    val head = first.read(0, minOf(first.length, 8))
    return when {
        head.size == 8 && head.decodeToString(4, 8) == "ftyp" && init != null -> {
            joinMp4(init, segments, output)
            "audio/mp4"
        }
        head.size >= 4 && head.uint(0) == EBML && init != null -> {
            joinWebm(init, segments, output)
            "audio/webm"
        }
        init == null && segments.all { it.length > 0 && it.length % TS_PACKET == 0L && it.read(0, 1)[0] == TS_SYNC } -> {
            var at = 0L
            for (segment in segments) at += copy(segment, 0, segment.length, output, at)
            "video/mp2t"
        }
        else -> throw IOException("Segments of an unknown format")
    }
}

/** The content type of a complete file by its first bytes, or null if they say nothing. */
internal fun sniffContentType(head: ByteArray): String? = when {
    head.size >= 8 && head.decodeToString(4, 8) == "ftyp" -> "audio/mp4"
    head.size >= 4 && head.uint(0) == EBML -> "audio/webm"
    else -> null
}

// --- MP4 ---

private class Mp4Box(val type: String, val start: Long, val headerSize: Int, val size: Long)

private fun joinMp4(init: StoredPart, segments: List<StoredPart>, output: FileHandle) {
    if (segments.size > 0xFFFF) throw IOException("Too many segments for one index")
    var at = 0L
    val initBoxes = init.boxes()
    val moovBox = initBoxes.firstOrNull { it.type == "moov" } ?: throw IOException("No moov in the init segment")
    // Demuxers take the index's times for the track's own, so it has to count in the same unit.
    val (track, timescale) = firstTrack(init.read(moovBox.start, moovBox.size.checkedInMemory()), moovBox.headerSize)
    for (box in initBoxes) if (box.type !in DROPPED_BOXES) at += copy(init, box.start, box.size, output, at)

    val indexAt = at
    at += SIDX_HEADER + 12L * segments.size
    val sizes = LongArray(segments.size)
    val times = LongArray(segments.size)
    // Tracks cut out of a longer recording don't start at 0; a plain file must.
    val origins = mutableMapOf<Long, Long>()
    segments.forEachIndexed { index, segment ->
        val start = at
        var time: Long? = null
        val boxes = segment.boxes()
        if (boxes.none { it.type == "moof" }) throw IOException("Segment $index has no moof")
        for (box in boxes) {
            if (box.type in DROPPED_BOXES) continue
            if (box.type == "moof") {
                val moof = segment.read(box.start, box.size.checkedInMemory())
                rebaseFragment(moof, box.headerSize, origins) { id, start -> if (id == track && time == null) time = start }
                output.write(at, moof, 0, moof.size)
                at += moof.size
            } else {
                at += copy(segment, box.start, box.size, output, at)
            }
        }
        sizes[index] = at - start
        times[index] = time ?: throw IOException("Segment $index has no decode time")
    }
    val end = maxOf(segments.sumOf { it.durationMs } * timescale / 1000, times.last() + 1)

    val index = Buffer().apply {
        writeInt((SIDX_HEADER + 12 * segments.size)).writeUtf8("sidx")
        writeInt(1 shl 24) // version 1, no flags
        writeInt(track.toInt()).writeInt(timescale.toInt())
        writeLong(0).writeLong(0) // earliest time, distance to the first segment
        writeShort(0).writeShort(segments.size)
        for (i in segments.indices) {
            val duration = (if (i < times.lastIndex) times[i + 1] else end) - times[i]
            if (sizes[i] > Int.MAX_VALUE || duration !in 0..Int.MAX_VALUE) throw IOException("Segment $i doesn't fit an index")
            writeInt(sizes[i].toInt()).writeInt(duration.toInt())
            writeInt(0x90000000.toInt()) // starts with a sync sample
        }
    }.readByteArray()
    output.write(indexAt, index, 0, index.size)
}

private fun StoredPart.boxes(): List<Mp4Box> {
    val boxes = mutableListOf<Mp4Box>()
    var at = 0L
    while (at < length) {
        val header = read(at, minOf(16, length - at))
        if (header.size < 8) throw IOException("Cut-off MP4 box")
        val short = header.uint(0)
        val size = when {
            short == 1L && header.size == 16 -> header.long(8)
            short == 0L -> length - at
            else -> short
        }
        val headerSize = if (short == 1L) 16 else 8
        if (size < headerSize || size > length - at) throw IOException("Broken MP4 box")
        boxes += Mp4Box(header.decodeToString(4, 8), at, headerSize, size)
        at += size
    }
    return boxes
}

/** Id and timescale of the first track of a moov. */
private fun firstTrack(moov: ByteArray, headerSize: Int): Pair<Long, Long> {
    var id: Long? = null
    var timescale: Long? = null
    /** The value after the creation and modification times, which are longer in version 1. */
    fun afterTimes(start: Int, end: Int): Long {
        val at = start + if (moov[start].toInt() == 1) 20 else 12
        if (at + 4 > end) throw IOException("Broken track header")
        return moov.uint(at)
    }
    forEachBox(moov, headerSize, moov.size) { type, trakStart, trakEnd ->
        if (type == "trak" && timescale == null) forEachBox(moov, trakStart, trakEnd) { child, start, end ->
            if (child == "tkhd") id = afterTimes(start, end)
            if (child == "mdia") forEachBox(moov, start, end) { media, mediaStart, mediaEnd ->
                if (media == "mdhd") timescale = afterTimes(mediaStart, mediaEnd)
            }
        }
    }
    return (id ?: throw IOException("No track")) to (timescale?.takeIf { it > 0 } ?: throw IOException("No timescale"))
}

/** Makes the decode times (`tfdt`) of a moof count from each track's first fragment. */
private inline fun rebaseFragment(
    moof: ByteArray, headerSize: Int, origins: MutableMap<Long, Long>, onTime: (track: Long, time: Long) -> Unit) {
    forEachBox(moof, headerSize, moof.size) { type, trafStart, trafEnd ->
        if (type != "traf") return@forEachBox
        var track = 0L
        forEachBox(moof, trafStart, trafEnd) { child, start, end ->
            when {
                child == "tfhd" && end - start >= 8 -> {
                    // Sample positions counted from the start of the file would be wrong in a new one.
                    if (moof[start + 3].toInt() and 1 != 0) throw IOException("Fragment has absolute offsets")
                    track = moof.uint(start + 4)
                }
                child == "tfdt" && end - start >= 8 -> {
                    val wide = moof[start].toInt() == 1
                    if (wide && end - start < 12) throw IOException("Broken tfdt")
                    val time = if (wide) moof.long(start + 4) else moof.uint(start + 4)
                    val rebased = time - origins.getOrPut(track) { time }
                    if (rebased < 0) throw IOException("Fragments are out of order")
                    onTime(track, rebased)
                    val bytes = if (wide) 8 else 4
                    for (i in 0 until bytes) moof[start + 4 + i] = (rebased shr (8 * (bytes - 1 - i))).toByte()
                }
            }
        }
    }
}

private inline fun forEachBox(data: ByteArray, from: Int, to: Int, block: (type: String, start: Int, end: Int) -> Unit) {
    var at = from
    while (at + 8 <= to) {
        val size = data.uint(at)
        if (size < 8 || size > to - at) throw IOException("Broken MP4 box")
        block(data.decodeToString(at + 4, at + 8), at + 8, at + size.toInt())
        at += size.toInt()
    }
}

// --- WebM ---

private class Element(val id: Long, val start: Int, val dataStart: Int, val end: Int)

private fun joinWebm(init: StoredPart, segments: List<StoredPart>, output: FileHandle) {
    val head = init.read(0, init.length.checkedInMemory())
    val ebml = head.element(0, head.size)
    val segment = head.element(ebml.end, head.size)
    if (segment.id != SEGMENT) throw IOException("No WebM segment in the init segment")
    var info: ByteArray? = null
    var tracks: ByteArray? = null
    head.forEachElement(segment.dataStart, segment.end) { element ->
        if (element.id == INFO) info = head.copyOfRange(element.dataStart, element.end)
        if (element.id == TRACKS) tracks = head.copyOfRange(element.dataStart, element.end)
    }
    val trackData = tracks ?: throw IOException("No tracks in the init segment")
    var trackNumber = 1L
    trackData.forEachElement(0, trackData.size) { entry ->
        if (entry.id == TRACK_ENTRY) trackData.forEachElement(entry.dataStart, entry.end) { if (it.id == TRACK_NUMBER) trackNumber = trackData.uint(it) }
    }

    var scale = 1_000_000L // ns per tick
    val newInfo = Buffer()
    info?.let { data ->
        data.forEachElement(0, data.size) { element ->
            if (element.id == TIMESTAMP_SCALE) scale = data.uint(element).coerceAtLeast(1)
            // The checksum is of the old contents.
            if (element.id != DURATION && element.id != CRC_32) newInfo.write(data, element.start, element.end - element.start)
        }
    }
    val ticks = segments.sumOf { it.durationMs } * 1_000_000.0 / scale
    newInfo.element(DURATION, Buffer().writeLong(ticks.toRawBits()).readByteArray())

    val beforeCues = Buffer()
        .element(INFO, newInfo.readByteArray())
        .element(TRACKS, trackData)
        .readByteArray()
    val cuesSize = cues(segments.map { 0L to 0L }, trackNumber).size
    val segmentHeader = ebml.end + 4 + 8
    var at = segmentHeader.toLong() + beforeCues.size + cuesSize
    val points = segments.mapIndexed { index, part ->
        // The first cluster's timestamp is within its first few bytes.
        val start = part.read(0, minOf(part.length, 64))
        val time = clusterTime(start)
        if (index == 0 && time * scale > 1_000_000_000L) throw IOException("The stream doesn't start at 0")
        val position = at - segmentHeader
        at += copy(part, 0, part.length, output, at)
        time to position
    }

    val header = Buffer()
        .write(head, 0, ebml.end)
        .writeInt(SEGMENT.toInt()).writeLong((1L shl 56) or (at - segmentHeader))
        .write(beforeCues)
        .write(cues(points, trackNumber))
        .readByteArray()
    output.write(0, header, 0, header.size)
}

/** Fixed-size whatever the values, so it can be laid out before the positions are known. */
private fun cues(points: List<Pair<Long, Long>>, track: Long): ByteArray {
    fun number(value: Long) = Buffer().writeLong(value).readByteArray()
    val body = Buffer()
    for ((time, position) in points) {
        val positions = Buffer().element(CUE_TRACK, number(track)).element(CUE_CLUSTER_POSITION, number(position))
        body.element(CUE_POINT, Buffer()
            .element(CUE_TIME, number(time))
            .element(CUE_TRACK_POSITIONS, positions.readByteArray()).readByteArray())
    }
    return Buffer().element(CUES, body.readByteArray()).readByteArray()
}

private fun clusterTime(start: ByteArray): Long {
    val cluster = start.element(0, start.size)
    if (cluster.id != CLUSTER) throw IOException("A segment doesn't start with a cluster")
    var at = cluster.dataStart
    while (at < start.size) {
        val child = start.element(at, start.size)
        if (child.id == CLUSTER_TIMESTAMP) return start.uint(child)
        at = child.end
    }
    throw IOException("A cluster has no timestamp")
}

private fun Buffer.element(id: Long, data: ByteArray): Buffer = apply {
    val bytes = (Long.SIZE_BITS - id.countLeadingZeroBits() + 7) / 8
    for (i in bytes - 1 downTo 0) writeByte((id shr (8 * i)).toInt() and 0xFF)
    writeLong((1L shl 56) or data.size.toLong())
    write(data)
}

private inline fun ByteArray.forEachElement(from: Int, to: Int, block: (Element) -> Unit) {
    var at = from
    while (at < to) {
        val element = element(at, to)
        block(element)
        at = element.end
    }
}

/** The element at [at]; one of unknown or larger size reaches up to [limit]. */
private fun ByteArray.element(at: Int, limit: Int): Element {
    fun width(position: Int): Int {
        if (position >= limit) throw IOException("Cut-off WebM element")
        val width = (this[position].toInt() and 0xFF).countLeadingZeroBits() - 24 + 1
        if (width > 8 || position + width > limit) throw IOException("Broken WebM element")
        return width
    }
    val idWidth = width(at)
    if (idWidth > 4) throw IOException("Broken WebM element id")
    var id = 0L
    for (i in 0 until idWidth) id = (id shl 8) or (this[at + i].toLong() and 0xFF)
    val sizeAt = at + idWidth
    val sizeWidth = width(sizeAt)
    var size = this[sizeAt].toLong() and (0xFFL shr sizeWidth)
    for (i in 1 until sizeWidth) size = (size shl 8) or (this[sizeAt + i].toLong() and 0xFF)
    val dataStart = sizeAt + sizeWidth
    val unknown = size == (1L shl (7 * sizeWidth)) - 1
    return Element(id, at, dataStart, if (unknown || size > limit - dataStart) limit else dataStart + size.toInt())
}

private fun ByteArray.uint(element: Element): Long {
    var value = 0L
    for (i in element.dataStart until element.end) value = (value shl 8) or (this[i].toLong() and 0xFF)
    return value
}

// --- Bytes ---

private fun ByteArray.uint(at: Int): Long {
    var value = 0L
    for (i in at until at + 4) value = (value shl 8) or (this[i].toLong() and 0xFF)
    return value
}

private fun ByteArray.long(at: Int): Long = (uint(at) shl 32) or uint(at + 4)

private fun Long.checkedInMemory(): Long =
    if (this <= MAX_IN_MEMORY) this else throw IOException("Unreasonably large header")

private fun StoredPart.read(at: Long, count: Long): ByteArray {
    val bytes = ByteArray(count.toInt())
    var done = 0
    while (done < bytes.size) {
        val read = file.read(offset + at + done, bytes, done, bytes.size - done)
        if (read <= 0) throw IOException("Stored segment is cut off")
        done += read
    }
    return bytes
}

/** Copies [size] bytes at [from] of [part] to [at] in [output]; returns [size]. */
private fun copy(part: StoredPart, from: Long, size: Long, output: FileHandle, at: Long): Long {
    var done = 0L
    while (done < size) {
        val chunk = part.read(from + done, minOf(COPY_CHUNK, size - done))
        output.write(at + done, chunk, 0, chunk.size)
        done += chunk.size
    }
    return size
}

private const val COPY_CHUNK = 256L * 1024
private const val MAX_IN_MEMORY = 16L * 1024 * 1024
private const val TS_PACKET = 188L
private const val TS_SYNC: Byte = 0x47

/** Per-segment indexes and types: replaced by the index of the whole file. */
private val DROPPED_BOXES = setOf("styp", "sidx", "ssix", "mfra")
private const val SIDX_HEADER = 40

private const val EBML = 0x1A45DFA3L
private const val SEGMENT = 0x18538067L
private const val INFO = 0x1549A966L
private const val TIMESTAMP_SCALE = 0x2AD7B1L
private const val CRC_32 = 0xBFL
private const val DURATION = 0x4489L
private const val TRACKS = 0x1654AE6BL
private const val TRACK_ENTRY = 0xAEL
private const val TRACK_NUMBER = 0xD7L
private const val CLUSTER = 0x1F43B675L
private const val CLUSTER_TIMESTAMP = 0xE7L
private const val CUES = 0x1C53BB6BL
private const val CUE_POINT = 0xBBL
private const val CUE_TIME = 0xB3L
private const val CUE_TRACK_POSITIONS = 0xB7L
private const val CUE_TRACK = 0xF7L
private const val CUE_CLUSTER_POSITION = 0xF1L
