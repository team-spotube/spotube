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

import org.spotube.spotube.modules.diagnostics.report.ReportTarget
import org.spotube.spotube.modules.diagnostics.report.IssueReportController
import org.spotube.spotube.core.diagnostics.Breadcrumbs
import org.spotube.millennium.composables.MillenniumButtonStyle
import org.spotube.millennium.composables.MillenniumButton
import org.spotube.millennium.composables.MillenniumCard
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composeunstyled.Text
import compose.icons.FeatherIcons
import compose.icons.feathericons.X
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.AppTheme
import spotube.composeapp.generated.resources.*

/** Progress of the running downloads, then briefly how the last one ended. */
@Composable
fun DownloadProgressBanner(
    modifier: Modifier = Modifier,
    downloadManager: DownloadManager = koinInject(),
    issueReports: IssueReportController = koinInject(),
) {
    val items by downloadManager.downloadsFlow.collectAsStateWithLifecycle()
    val running = items.filter { it.status == DownloadStatus.Downloading || it.status == DownloadStatus.Queued }
    val current = running.firstOrNull { it.status == DownloadStatus.Downloading } ?: running.firstOrNull()

    var lastId by remember { mutableStateOf<String?>(null) }
    var hidden by remember { mutableStateOf(false) }
    LaunchedEffect(current?.id) {
        if (current != null) {
            lastId = current.id
        }
    }
    val finished = if (current == null) items.firstOrNull { it.id == lastId } else null
    LaunchedEffect(finished?.id, finished?.status, finished?.lyricsSaved) {
        if (finished != null) {
            // A completed file waits for its lyrics answer, but not for ever.
            val waiting = finished.status == DownloadStatus.Completed && finished.lyricsSaved == null
            val failed = finished.status is DownloadStatus.Failed
            if (failed) Breadcrumbs.error("Download failed: ${finished.errorMessage}")
            delay(if (waiting) 20_000 else if (failed) 8_000 else 3_000)
            lastId = null
        }
    }
    // Closing it lasts until the downloads that were running are done.
    LaunchedEffect(current == null && finished == null) {
        if (current == null && finished == null) hidden = false
    }
    val item = current ?: finished ?: return
    if (hidden) return

    val colors = AppTheme.colors
    val percent = (item.progress * 100).toInt()
    val status =
        when {
            item.status == DownloadStatus.Queued || item.status == DownloadStatus.Downloading ->
                stringResource(Res.string.downloads_status_downloading, percent)
            item.status == DownloadStatus.Completed ->
                when (item.lyricsSaved) {
                    true -> stringResource(Res.string.downloads_banner_saved_lyrics)
                    false -> stringResource(Res.string.downloads_banner_saved_no_lyrics)
                    null -> stringResource(Res.string.downloads_banner_getting_lyrics)
                }
            item.status == DownloadStatus.Cancelled -> return
            else -> stringResource(
                Res.string.downloads_status_failed_error,
                item.errorMessage ?: stringResource(Res.string.downloads_banner_failed),
            )
        }

    MillenniumCard(modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Text(
                    item.title,
                    style = AppTheme.typography.labelMedium.copy(color = colors.onSurface),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (running.size > 1) status + " " + stringResource(Res.string.downloads_banner_more, running.size - 1) else status,
                    style = AppTheme.typography.bodySmall.copy(color = colors.onSurfaceVariant),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (item.status is DownloadStatus.Failed) {
                MillenniumButton(
                    onClick = {
                        issueReports.open(ReportTarget.CurrentSession)
                        hidden = true
                    },
                    style = MillenniumButtonStyle.Quiet,
                ) { Text(stringResource(Res.string.crash_prompt_report)) }
            }
            MillenniumIconButton(
                onClick = { hidden = true },
                modifier = Modifier.size(28.dp),
                style = MillenniumIconButtonStyle.Quiet,
            ) {
                AppIcon(
                    imageVector = FeatherIcons.X,
                    contentDescription = stringResource(Res.string.network_status_dismiss),
                    tint = colors.onSurface,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
        if (current != null) {
            Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(colors.onSurfaceVariant.copy(alpha = 0.3f))) {
                Box(Modifier.fillMaxWidth(item.progress.coerceIn(0f, 1f)).fillMaxHeight().background(colors.primary))
            }
        }
    }
}
