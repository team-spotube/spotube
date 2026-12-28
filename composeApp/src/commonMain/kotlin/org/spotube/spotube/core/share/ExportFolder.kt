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

package org.spotube.spotube.core.share

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.SYSTEM
import org.spotube.spotube.core.paths.Paths

/**
 * Where diagnostics zips are written before they are shared. It is the only folder other Android apps can be given
 * access to (`res/xml/diagnostics_export_paths.xml`), so nothing else belongs here.
 */
class ExportFolder(
    private val fileSystem: FileSystem = FileSystem.SYSTEM,
    private val directory: () -> Path = { Paths().getApplicationCacheDirPath().toPath() / NAME },
) {
    /**
     * The path for a new export called [name]. Older exports are deleted, except the newest few: an app the user shared
     * one with may still be reading it.
     *
     * @throws okio.IOException if the folder can't be created.
     */
    suspend fun newFile(name: String): Path = withContext(Dispatchers.IO) {
        require('/' !in name && '\\' !in name && name != "..") { "Not a file name" }
        val folder = directory()
        fileSystem.createDirectories(folder)
        val target = folder / name
        existing(folder)
            .filter { it != target }
            .sortedByDescending { fileSystem.metadataOrNull(it)?.lastModifiedAtMillis ?: 0L }
            .drop(KEPT_EXPORTS - 1)
            .forEach(::deleteQuietly)
        target
    }

    suspend fun clear() = withContext(Dispatchers.IO) { existing(directory()).forEach(::deleteQuietly) }

    private fun existing(folder: Path): List<Path> = fileSystem.listOrNull(folder).orEmpty()

    /** A file in use on Windows stays until the next time. */
    private fun deleteQuietly(file: Path) {
        runCatching { fileSystem.delete(file, mustExist = false) }
    }

    companion object {
        /** Keep in sync with `res/xml/diagnostics_export_paths.xml`. */
        const val NAME = "diagnostics_export"
        private const val KEPT_EXPORTS = 3
    }
}
