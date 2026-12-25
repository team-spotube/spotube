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

import okio.Path

interface ShareService {
    fun share(url: String, title: String)

    /**
     * Hands a file to the user: a share sheet on phones, the file manager with the file selected on desktop, which has
     * no share sheet. Never throws.
     *
     * Android can only share files from [ExportFolder], and it's the safe place to put them on every platform.
     */
    suspend fun shareFile(file: Path, title: String, mimeType: String = "application/zip"): ShareFileResult
}

enum class ShareFileResult {
    /** The share sheet is open. What the user does with it is not reported. */
    ShareSheetShown,
    /** The file manager shows the file. */
    ShownInFolder,
    Failed,
}
