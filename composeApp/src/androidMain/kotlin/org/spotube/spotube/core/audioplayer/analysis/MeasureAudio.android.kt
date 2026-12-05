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
package org.spotube.spotube.core.audioplayer.analysis

import android.content.Context
import android.net.Uri
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.name
import okio.FileSystem
import okio.Path.Companion.toPath
import org.koin.core.context.GlobalContext
import uniffi.compose_app.analyzeAudioDescriptor
import uniffi.compose_app.analyzeAudioFile

/** Files by path; MediaStore/SAF `content:` URIs through a descriptor (their paths aren't readable). */
internal actual fun measureAudio(location: String): MeasuredAudio {
    if (!location.startsWith("content:")) {
        val size = FileSystem.SYSTEM.metadataOrNull(location.toPath())?.size ?: -1L
        return MeasuredAudio(analyzeAudioFile(location).toAudioAnalysis(), size)
    }
    val context = GlobalContext.get().get<Context>()
    val handle = context.contentResolver.openFileDescriptor(Uri.parse(location), "r")
        ?: error("Cannot open $location")
    return handle.use {
        MeasuredAudio(analyzeAudioDescriptor(it.fd, PlatformFile(location).name).toAudioAnalysis(), it.statSize)
    }
}
