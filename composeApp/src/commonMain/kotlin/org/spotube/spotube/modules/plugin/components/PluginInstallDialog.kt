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

package org.spotube.spotube.modules.plugin.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.composeunstyled.Text
import okio.Path
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.composables.MillenniumButton
import org.spotube.millennium.composables.MillenniumButtonStyle
import org.spotube.millennium.composables.MillenniumCircularProgress
import org.spotube.millennium.composables.MillenniumDropdownMenu
import org.spotube.millennium.composables.MillenniumDropdownMenuContent
import org.spotube.millennium.composables.MillenniumDropdownMenuItem
import org.spotube.spotube.core.ui.component.AdaptiveDialogBottomSheet
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.modules.plugin.GitHubRelease
import org.spotube.spotube.modules.plugin.GitHubRepo
import org.spotube.spotube.modules.plugin.PluginManager
import org.spotube.spotube.modules.plugin.logoUrl
import org.spotube.spotube.modules.plugin.pluginDisplayName
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxArrowDown4
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.common_cancel
import spotube.composeapp.generated.resources.common_close
import spotube.composeapp.generated.resources.plugin_action_install
import spotube.composeapp.generated.resources.common_retry
import spotube.composeapp.generated.resources.plugin_install_no_releases
import spotube.composeapp.generated.resources.plugin_install_prerelease
import spotube.composeapp.generated.resources.plugin_install_release_notes
import spotube.composeapp.generated.resources.plugin_install_select_release_label
import spotube.composeapp.generated.resources.plugin_install_select_release_placeholder

/**
 * Single unified dialog for installing a discovered GitHub plugin:
 * 1. Choose a release and download its `.smplug` archive.
 * 2. Seamlessly transition in-place to review permissions and confirm installation.
 */
@Composable
fun PluginInstallDialog(
    repo: GitHubRepo,
    releases: List<GitHubRelease>,
    isLoadingReleases: Boolean,
    isDownloadingRelease: Boolean = false,
    downloadError: String? = null,
    pendingPlugin: PluginManager.PendingPlugin? = null,
    pendingPluginLogoPath: Path? = null,
    isConfirmingInstall: Boolean = false,
    onDismiss: () -> Unit,
    onInstallRelease: (GitHubRelease) -> Unit,
    onConfirmInstall: () -> Unit,
    onRetryReleases: (() -> Unit)? = null) {
    var selectedRelease by remember(repo.id) { mutableStateOf<GitHubRelease?>(null) }
    var expanded by remember(repo.id) { mutableStateOf(false) }

    LaunchedEffect(releases) {
        if (selectedRelease == null && releases.isNotEmpty()) {
            selectedRelease = releases.first()
        }
    }

    val title = pendingPlugin?.title ?: stringResource(Res.string.plugin_action_install)
    val confirmLabel = pendingPlugin?.confirmLabel
    val canConfirmPending = pendingPlugin != null &&
        pendingPlugin.kind != PluginManager.InstallPromptKind.INFO &&
        confirmLabel != null

    AdaptiveDialogBottomSheet(
        onDismiss = onDismiss,
        title = { PluginDialogTitle(title) },
        dialogTitle = title,
        actions = {
            if (pendingPlugin != null) {
                PluginDialogActions(
                    secondaryLabel = stringResource(
                        if (confirmLabel == null) Res.string.common_close else Res.string.common_cancel),
                    onSecondary = onDismiss,
                    primaryLabel = confirmLabel,
                    onPrimary = if (canConfirmPending) onConfirmInstall else null,
                    primaryLoading = isConfirmingInstall)
            } else {
                PluginDialogActions(
                    secondaryLabel = stringResource(Res.string.common_cancel),
                    onSecondary = onDismiss,
                    primaryLabel = stringResource(Res.string.plugin_action_install),
                    onPrimary = { selectedRelease?.let(onInstallRelease) },
                    primaryEnabled = selectedRelease != null && !isLoadingReleases && !isDownloadingRelease,
                    primaryLoading = isDownloadingRelease)
            }
        }) {
        AnimatedContent(
            targetState = pendingPlugin,
            label = "pluginInstallStep",
        ) { pending ->
            if (pending != null) {
                PluginPermissionDialogBody(
                    pluginInfo = pending.entry,
                    message = pending.message,
                    confirmLabel = pending.confirmLabel,
                    existingPlugin = pending.existingEntry,
                    permissions = pending.permissions,
                    logoPath = pendingPluginLogoPath)
            } else {
                PluginDialogBody {
                    PluginPanel {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            val platformContext = LocalPlatformContext.current
                            AsyncImage(
                                model = ImageRequest.Builder(platformContext)
                                    .data(repo.logoUrl)
                                    .crossfade(true)
                                    .build(),
                                contentDescription = repo.pluginDisplayName,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.size(56.dp).clip(RoundedCornerShape(16.dp)))
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    repo.fullName,
                                    style = AppTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                                if (!repo.description.isNullOrBlank()) {
                                    Text(
                                        repo.description,
                                        style = AppTheme.typography.bodySmall,
                                        color = AppTheme.colors.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }

                    if (!downloadError.isNullOrBlank()) {
                        PluginCallout(downloadError, isWarning = true)
                    }

                    if (isLoadingReleases) {
                        Box(
                            modifier = Modifier.fillMaxWidth().height(96.dp),
                            contentAlignment = Alignment.Center) {
                            MillenniumCircularProgress(size = 36.dp)
                        }
                    } else if (releases.isEmpty()) {
                        if (downloadError.isNullOrBlank()) {
                            PluginCallout(stringResource(Res.string.plugin_install_no_releases), isWarning = true)
                        } else if (onRetryReleases != null) {
                            MillenniumButton(
                                onClick = onRetryReleases,
                                style = MillenniumButtonStyle.Secondary,
                                modifier = Modifier.fillMaxWidth()) {
                                Text(stringResource(Res.string.common_retry))
                            }
                        }
                    } else {
                        PluginSectionLabel(stringResource(Res.string.plugin_install_select_release_label))
                        MillenniumDropdownMenu(
                            expanded = expanded,
                            onExpandedChange = { expanded = it },
                            modifier = Modifier.fillMaxWidth(),
                            anchor = {
                                MillenniumButton(
                                    onClick = { expanded = true },
                                    enabled = !isDownloadingRelease,
                                    modifier = Modifier.fillMaxWidth(),
                                    style = MillenniumButtonStyle.Secondary) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(
                                            selectedRelease?.tagName
                                                ?: stringResource(Res.string.plugin_install_select_release_placeholder),
                                            style = AppTheme.typography.bodyMedium)
                                        AppIcon(
                                            imageVector = Iconsax.IconsaxArrowDown4,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp))
                                    }
                                }
                            }) {
                            MillenniumDropdownMenuContent {
                                releases.forEach { release ->
                                    MillenniumDropdownMenuItem(
                                        label = release.tagName,
                                        selected = release.tagName == selectedRelease?.tagName,
                                        description = if (release.prerelease) {
                                            stringResource(Res.string.plugin_install_prerelease)
                                        } else null,
                                        onClick = {
                                            selectedRelease = release
                                            expanded = false
                                        })
                                }
                            }
                        }

                        selectedRelease?.let { release ->
                            if (release.prerelease) {
                                PluginCallout(stringResource(Res.string.plugin_install_prerelease), isWarning = true)
                            }
                            if (!release.body.isNullOrBlank()) {
                                PluginSectionLabel(stringResource(Res.string.plugin_install_release_notes))
                                PluginPanel {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(max = 200.dp)
                                            .verticalScroll(rememberScrollState())
                                            .padding(12.dp)) {
                                        Text(
                                            release.body,
                                            style = AppTheme.typography.bodySmall,
                                            color = AppTheme.colors.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
