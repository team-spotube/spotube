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

package org.spotube.spotube.modules.library.local_tracks.media

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Encodes a [ByteArray] as a compact Base64 string instead of a JSON integer array (which is ~4x
 * larger and caused OOMs on Android when serializing large local libraries, #3260), while still
 * decoding legacy JSON number arrays written by earlier builds.
 */
@OptIn(ExperimentalEncodingApi::class)
internal object CompactByteArraySerializer : KSerializer<ByteArray> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("CompactByteArray", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: ByteArray) {
        encoder.encodeString(Base64.encode(value))
    }

    override fun deserialize(decoder: Decoder): ByteArray {
        if (decoder is JsonDecoder) {
            return when (val element = decoder.decodeJsonElement()) {
                is JsonPrimitive -> Base64.decode(element.content)
                is JsonArray -> ByteArray(element.size) { index ->
                    (element[index] as JsonPrimitive).int.toByte()
                }
                else -> ByteArray(0)
            }
        }
        return Base64.decode(decoder.decodeString())
    }
}

@Serializable
data class LocalMediaTrack(
    val path: String,
    val name: String,
    val artists: List<String>,
    val durationMs: Long,
    val album: String? = null,
    @Serializable(with = CompactByteArraySerializer::class)
    val coverBytes: ByteArray? = null,
    /** Filesystem location for browsing and file actions, even if playback uses a MediaStore URI. */
    val browserPath: String? = null,
    /** Alternate references to the same file, populated by the collection projection. */
    val aliases: Set<String> = emptySet(),
    val albumArtist: String? = null,
    val trackNumber: Int? = null,
    val discNumber: Int? = null) {
    internal val referencePaths: Set<String> get() = aliases + listOfNotNull(path, browserPath)
}

@Serializable
data class LocalMediaDirectory(val path: String, val name: String)

@Serializable
data class LocalMediaFolder(
    val path: String,
    val name: String,
    val tracks: List<LocalMediaTrack>,
    /** Document providers may use opaque IDs, so keep their hierarchy explicitly. */
    val documentTrail: List<LocalMediaDirectory> = emptyList()) {
    val trackCount: Int
        get() = tracks.size
}

@Serializable
data class LocalMediaCache(
    val folders: List<LocalMediaFolder> = emptyList(),
    val indexedAtEpochMs: Long = 0)
