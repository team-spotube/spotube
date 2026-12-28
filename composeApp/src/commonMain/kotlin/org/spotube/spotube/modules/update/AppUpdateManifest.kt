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

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonTransformingSerializer

/**
 * Where this build looks for new versions. Apps before 6.3.3 read `version.json` and only accept an APK stored in
 * the repository, so that file and `spotube.apk` stay at 6.3.3 for good: it is the step they take to get here.
 */
internal const val APP_UPDATE_MANIFEST_URL =
    "https://raw.githubusercontent.com/ejjat0909/spotube-download/main/latest.json"

/** Opened in the browser when this platform can't install an update itself. */
internal const val APP_UPDATE_PAGE_URL = "https://github.com/ejjat0909/spotube-download/releases/latest"

/** APKs are only ever fetched from the download repository, whatever the manifest says. */
private val APP_UPDATE_APK_PREFIXES = listOf(
    "https://raw.githubusercontent.com/ejjat0909/spotube-download/",
    // Release assets: files in the repository itself can't be over 100 MiB. Apps before 6.3.3 refuse this address.
    "https://github.com/ejjat0909/spotube-download/releases/download/")

/**
 * `latest.json` of the download repository: `version` and `url` always; `sha256` (hex digest of the APK)
 * and `notes` (a list of lines, one per change; a plain string still works) when the publisher adds them.
 */
@Serializable
internal data class AppUpdateManifest(
    val version: String,
    val url: String,
    val sha256: String? = null,
    @Serializable(with = NotesSerializer::class)
    val notes: List<String> = emptyList()) {
    /** [notes] as a markdown bullet list for the update dialog, or null when there are none. */
    val notesMarkdown: String?
        get() = notes.map { it.trim() }.filter { it.isNotEmpty() }
            .takeIf { it.isNotEmpty() }?.joinToString("\n") { "- $it" }

    /** True when [url] points into the download repository over https. */
    val hasTrustedUrl: Boolean get() = APP_UPDATE_APK_PREFIXES.any(url::startsWith)
}

/** Reads `"notes": ["a", "b"]`, and the older `"notes": "a"` as a one-item list. */
internal object NotesSerializer : JsonTransformingSerializer<List<String>>(ListSerializer(String.serializer())) {
    override fun transformDeserialize(element: JsonElement): JsonElement =
        if (element is JsonPrimitive) JsonArray(listOf(element)) else element
}
