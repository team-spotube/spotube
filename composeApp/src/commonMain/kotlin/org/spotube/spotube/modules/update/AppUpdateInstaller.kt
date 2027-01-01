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

package org.spotube.spotube.modules.update

enum class InstallStart {
    /** The system installer is open on the downloaded update. */
    Started,

    /** The user has to allow installs from Spotube first; the update was not downloaded. */
    NeedsInstallPermission,
}

/** Downloads an update and hands it to the system. Only platforms that can do that (Android) provide one. */
interface AppUpdateInstaller {
    /**
     * Downloads [url] (progress 0..1 through [onProgress]), checks it against [sha256] when given,
     * then opens the system installer. Throws when the download or the check fails.
     */
    suspend fun downloadAndInstall(url: String, sha256: String?, onProgress: (Float) -> Unit): InstallStart
}
