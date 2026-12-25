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

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.app.ShareCompat
import androidx.core.content.FileProvider
import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.Path

class AndroidShareService(private val context: Context) : ShareService {
    private val logger = Logger.withTag("AndroidShareService")

    override fun share(url: String, title: String) {
        // context is the application context (Koin), which can only start activities in a new task
        val chooser = ShareCompat.IntentBuilder(context)
            .setType("text/plain")
            .setSubject(title)
            .setText(url)
            .createChooserIntent()
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
    }

    override suspend fun shareFile(file: Path, title: String, mimeType: String): ShareFileResult =
        withContext(Dispatchers.Main) {
            try {
                // Throws for anything outside ExportFolder
                val uri = FileProvider.getUriForFile(
                    context, DiagnosticsFileProvider.authority(context.packageName), file.toFile())
                val send = Intent(Intent.ACTION_SEND)
                    .setType(mimeType)
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .putExtra(Intent.EXTRA_SUBJECT, title)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                // The read permission is granted through the clip data
                send.clipData = ClipData.newUri(context.contentResolver, title, uri)
                context.startActivity(
                    Intent.createChooser(send, title)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
                ShareFileResult.ShareSheetShown
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.w(e) { "Could not share the file" }
                ShareFileResult.Failed
            }
        }
}
