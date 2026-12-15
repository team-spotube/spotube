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

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.contentLength
import io.ktor.http.isSuccess
import io.ktor.utils.io.jvm.javaio.toInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.spotube.spotube.core.network.HttpClientFactory
import java.io.File
import java.security.MessageDigest

private const val UPDATE_DIR = "updates"
private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
private const val BUFFER_BYTES = 64 * 1024
private const val SOCKET_TIMEOUT_MS = 60_000L

/**
 * Downloads the update APK into the app cache and opens Android's package installer on it. The installer only
 * accepts it when it is signed with the same key as the installed app, so a swapped file can't take over the app;
 * the sha256 check just catches a broken download earlier.
 */
class AndroidAppUpdateInstaller(
    private val context: Context,
    private val httpClientFactory: HttpClientFactory) : AppUpdateInstaller {

    override suspend fun downloadAndInstall(
        url: String,
        sha256: String?,
        onProgress: (Float) -> Unit): InstallStart = withContext(Dispatchers.IO) {
        if (!context.packageManager.canRequestPackageInstalls()) {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return@withContext InstallStart.NeedsInstallPermission
        }

        val dir = File(context.cacheDir, UPDATE_DIR).apply {
            deleteRecursively()
            mkdirs()
        }
        val apk = File(dir, "spotube-update.apk")
        try {
            download(url, apk, sha256, onProgress)
        } catch (e: Exception) {
            apk.delete()
            throw e
        }

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, APK_MIME_TYPE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        InstallStart.Started
    }

    private suspend fun download(url: String, target: File, sha256: String?, onProgress: (Float) -> Unit) {
        // A ~80 MB download on a slow link must not hit a whole-request cap.
        val client = httpClientFactory.create {
            install(HttpTimeout) {
                requestTimeoutMillis = HttpTimeout.INFINITE_TIMEOUT_MS
                socketTimeoutMillis = SOCKET_TIMEOUT_MS
            }
        }
        client.use {
            val digest = MessageDigest.getInstance("SHA-256")
            client.prepareGet(url).execute { response ->
                check(response.status.isSuccess()) { "Update download answered ${response.status}" }
                val total = response.contentLength()
                var received = 0L
                val buffer = ByteArray(BUFFER_BYTES)
                response.bodyAsChannel().toInputStream().use { input ->
                    target.outputStream().use { output ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            received += read
                            if (total != null && total > 0) onProgress(received.toFloat() / total)
                        }
                    }
                }
            }
            if (sha256 != null) {
                val actual = digest.digest().joinToString("") { "%02x".format(it) }
                check(actual.equals(sha256.trim(), ignoreCase = true)) { "Update checksum mismatch" }
            }
        }
    }
}
