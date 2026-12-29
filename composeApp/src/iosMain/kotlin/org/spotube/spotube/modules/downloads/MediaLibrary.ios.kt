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

package org.spotube.spotube.modules.downloads

import io.github.vinceglb.filekit.PlatformFile
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.SYSTEM

// No system media index to update; files are picked up from the folder directly.
internal actual fun addToMediaLibrary(path: String, onAdded: () -> Unit) = Unit

internal actual fun downloadedFileExists(location: String): Boolean =
    FileSystem.SYSTEM.exists(location.toPath())

internal actual fun persistDownloadFolderPermission(directory: PlatformFile) = Unit

internal actual fun saveDownloadFile(
    sourceFile: Path,
    targetFolder: String,
    filename: String,
    mimeType: String
): String {
    val fs = FileSystem.SYSTEM
    val targetDir = targetFolder.toPath()
    fs.createDirectories(targetDir)
    val finalPath = targetDir / filename.toPath()
    fs.copy(sourceFile, finalPath)
    return finalPath.toString()
}
