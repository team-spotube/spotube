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
import okio.Path

/** Tells the OS media index about a finished download so other apps can see it right away. */
internal expect fun addToMediaLibrary(path: String, onAdded: () -> Unit)

/**
 * Persists read/write permission for a user-picked download directory when the platform uses
 * scoped document grants (Android SAF). No-op on desktop/iOS.
 */
internal expect fun persistDownloadFolderPermission(directory: PlatformFile)

/** True while the file a download was saved to (path or content URI) still exists. */
internal expect fun downloadedFileExists(location: String): Boolean

/**
 * Copies a finished, tagged download from [sourceFile] into [targetFolder] under [filename].
 * Supports both regular filesystem paths and Android SAF `content://` tree URIs (#3243).
 * Returns the saved file path or content URI.
 */
internal expect fun saveDownloadFile(
    sourceFile: Path,
    targetFolder: String,
    filename: String,
    mimeType: String
): String
