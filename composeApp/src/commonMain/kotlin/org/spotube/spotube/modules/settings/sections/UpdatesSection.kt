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

package org.spotube.spotube.modules.settings.sections

import spotube.composeapp.generated.resources.settings_updates_changelog_title
import spotube.composeapp.generated.resources.settings_updates_changelog_subtitle
import org.spotube.spotube.core.ui.component.AppMarkdown
import org.spotube.spotube.core.ui.component.AdaptiveDialogBottomSheet
import com.composeunstyled.Text
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.spotube.spotube.modules.settings.components.SettingCardItem
import org.spotube.spotube.modules.update.AppUpdateCheckState
import org.spotube.spotube.resources.iconsax.IconsaxInformation
import org.spotube.spotube.modules.settings.SettingsViewModel
import org.spotube.spotube.modules.settings.UserSettings
import org.spotube.spotube.modules.settings.components.SwitchSettingCard
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxRefreshArrow2
import org.jetbrains.compose.resources.stringResource
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.settings_section_updates
import spotube.composeapp.generated.resources.settings_updates_auto_check_subtitle
import spotube.composeapp.generated.resources.settings_updates_auto_check_title
import spotube.composeapp.generated.resources.settings_updates_check_failed
import spotube.composeapp.generated.resources.settings_updates_check_idle
import spotube.composeapp.generated.resources.settings_updates_check_title
import spotube.composeapp.generated.resources.settings_updates_checking
import spotube.composeapp.generated.resources.settings_updates_current_version_subtitle
import spotube.composeapp.generated.resources.settings_updates_current_version_title
import spotube.composeapp.generated.resources.settings_updates_up_to_date

internal fun LazyListScope.updatesSection(
    settings: UserSettings,
    settingsViewModel: SettingsViewModel,
    includeHeader: Boolean = true) {
    if (includeHeader) {
        settingsSectionHeader(Res.string.settings_section_updates)
    }
    settingsSectionCard(
        items = listOf(
            {
                SwitchSettingCard(
                    title = stringResource(Res.string.settings_updates_auto_check_title),
                    subtitle = stringResource(Res.string.settings_updates_auto_check_subtitle),
                    icon = {
                        SettingsItemIcon(
                            Iconsax.IconsaxRefreshArrow2,
                            stringResource(Res.string.settings_updates_auto_check_title)
                        )
                    },
                    checked = settings.autoCheckForUpdates,
                    onCheckedChange = { enabled ->
                        settingsViewModel.updateSettings {
                            copy(autoCheckForUpdates = enabled)
                        }
                    }
                )
            },
            {
                val checkState by settingsViewModel.updateCheckState.collectAsStateWithLifecycle()
                val checkTitle = stringResource(Res.string.settings_updates_check_title)
                SettingCardItem(
                    title = checkTitle,
                    subtitle = stringResource(
                        when (checkState) {
                            AppUpdateCheckState.Idle -> Res.string.settings_updates_check_idle
                            AppUpdateCheckState.Checking -> Res.string.settings_updates_checking
                            AppUpdateCheckState.UpToDate -> Res.string.settings_updates_up_to_date
                            AppUpdateCheckState.Failed -> Res.string.settings_updates_check_failed
                        }),
                    icon = { SettingsItemIcon(Iconsax.IconsaxRefreshArrow2, checkTitle) },
                    enabled = checkState != AppUpdateCheckState.Checking,
                    onClick = settingsViewModel::checkForUpdates)
            },
            {
                val versionTitle = stringResource(Res.string.settings_updates_current_version_title)
                SettingCardItem(
                    title = versionTitle,
                    subtitle = stringResource(
                        Res.string.settings_updates_current_version_subtitle,
                        settingsViewModel.appVersion,
                        settingsViewModel.appBuildNumber),
                    icon = { SettingsItemIcon(Iconsax.IconsaxInformation, versionTitle) })
            },
            {
                val changelog by settingsViewModel.changelog.collectAsStateWithLifecycle()
                val changelogTitle = stringResource(Res.string.settings_updates_changelog_title)
                SettingCardItem(
                    title = changelogTitle,
                    subtitle = stringResource(Res.string.settings_updates_changelog_subtitle),
                    icon = { SettingsItemIcon(Iconsax.IconsaxInformation, changelogTitle) },
                    onClick = settingsViewModel::showChangelog)
                changelog?.let { text ->
                    AdaptiveDialogBottomSheet(
                        onDismiss = settingsViewModel::dismissChangelog,
                        dialogTitle = changelogTitle,
                        title = { Text(changelogTitle) }) {
                        AppMarkdown(content = text, modifier = Modifier.fillMaxWidth().padding(16.dp))
                    }
                }
            }
        )
    )
}

