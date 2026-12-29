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

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.path
import java.io.FileNotFoundException
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.SYSTEM
import okio.buffer
import okio.source
import org.koin.core.context.GlobalContext
import java.io.File

internal actual fun addToMediaLibrary(path: String, onAdded: () -> Unit) {
    if (path.startsWith("content:")) return
    val context = GlobalContext.get().get<Context>()
    MediaScannerConnection.scanFile(context, arrayOf(path), null) { _, _ -> onAdded() }
}

internal actual fun downloadedFileExists(location: String): Boolean {
    if (!location.startsWith("content:")) return FileSystem.SYSTEM.exists(location.toPath())
    val context = GlobalContext.get().get<Context>()
    return try {
        context.contentResolver.openAssetFileDescriptor(Uri.parse(location), "r")?.use { true } ?: false
    } catch (_: FileNotFoundException) {
        false
    } catch (_: Exception) {
        // Anything else (a revoked grant, a busy provider) isn't proof the file is gone: don't re-download.
        true
    }
}

internal actual fun persistDownloadFolderPermission(directory: PlatformFile) {
    val raw = directory.path
    if (!raw.startsWith("content:")) return
    val context = GlobalContext.get().get<Context>()
    val uri = Uri.parse(raw)
    val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    runCatching { context.contentResolver.takePersistableUriPermission(uri, flags) }
}

internal actual fun saveDownloadFile(
    sourceFile: Path,
    targetFolder: String,
    filename: String,
    mimeType: String
): String {
    val context = GlobalContext.get().get<Context>()
    if (targetFolder.startsWith("content:")) {
        return writeToDocumentTree(context, Uri.parse(targetFolder), sourceFile, filename, mimeType)
    }

    val fs = FileSystem.SYSTEM
    val targetDir = targetFolder.toPath()
    val finalPath = targetDir / filename.toPath()
    try {
        fs.createDirectories(targetDir)
        fs.copy(sourceFile, finalPath)
        return finalPath.toString()
    } catch (e: IOException) {
        // On Android 10+ Scoped Storage (especially OEM ROMs like MIUI), direct POSIX writes to
        // public Downloads can fail with EACCES even when the path exists; fall back to MediaStore.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return writeToMediaStoreDownloads(context, sourceFile, targetFolder, filename, mimeType)
                ?: throw e
        }
        throw e
    }
}

private fun writeToDocumentTree(
    context: Context,
    treeUri: Uri,
    sourceFile: Path,
    filename: String,
    mimeType: String
): String {
    val resolver = context.contentResolver
    val parentDocId = if (DocumentsContract.isTreeUri(treeUri)) {
        DocumentsContract.getTreeDocumentId(treeUri)
    } else {
        DocumentsContract.getDocumentId(treeUri)
    }
    val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
    val createdUri = DocumentsContract.createDocument(resolver, parentDocUri, mimeType, filename)
        ?: throw IOException("Could not create '$filename' in the selected download folder")

    try {
        resolver.openOutputStream(createdUri, "w")?.use { out ->
            File(sourceFile.toString()).inputStream().use { input ->
                input.copyTo(out)
            }
        } ?: throw IOException("Could not open output stream for '$filename'")
    } catch (e: Exception) {
        runCatching { DocumentsContract.deleteDocument(resolver, createdUri) }
        throw e
    }
    return createdUri.toString()
}

private fun writeToMediaStoreDownloads(
    context: Context,
    sourceFile: Path,
    targetFolder: String,
    filename: String,
    mimeType: String
): String? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
    val storageRoot = Environment.getExternalStorageDirectory().absolutePath.trimEnd('/') + "/"
    val relativePath = if (targetFolder.startsWith(storageRoot)) {
        targetFolder.removePrefix(storageRoot).trim('/')
    } else {
        "${Environment.DIRECTORY_DOWNLOADS}/Spotube"
    }
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, filename)
        put(MediaStore.Downloads.MIME_TYPE, mimeType)
        put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
        put(MediaStore.Downloads.IS_PENDING, 1)
    }
    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
    try {
        resolver.openOutputStream(uri, "w")?.use { out ->
            File(sourceFile.toString()).inputStream().use { input ->
                input.copyTo(out)
            }
        } ?: throw IOException("Could not open MediaStore stream for '$filename'")
        values.clear()
        values.put(MediaStore.Downloads.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        return uri.toString()
    } catch (e: Exception) {
        runCatching { resolver.delete(uri, null, null) }
        throw e
    }
}
