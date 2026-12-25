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

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import compose.icons.FeatherIcons
import compose.icons.feathericons.AlertCircle
import compose.icons.feathericons.ChevronRight
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.modules.diagnostics.report.IssueReportController
import org.spotube.spotube.modules.diagnostics.report.ReportTarget
import org.spotube.spotube.modules.settings.components.SettingCardItem
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxDocumentText
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.logs_action_report
import spotube.composeapp.generated.resources.logs_title
import spotube.composeapp.generated.resources.settings_logs_subtitle
import spotube.composeapp.generated.resources.settings_report_problem_subtitle
import spotube.composeapp.generated.resources.settings_section_developers

/** The bug report form on GitHub sends users to "Settings > Developers > Logs", so keep these names. */
internal fun LazyListScope.developersSection(
    navigationCommands: NavigationCommands,
    includeHeader: Boolean = true) {
    if (includeHeader) {
        settingsSectionHeader(Res.string.settings_section_developers)
    }
    settingsSectionCard(
        items = listOf(
            {
                NavigationItem(
                    title = stringResource(Res.string.logs_title),
                    subtitle = stringResource(Res.string.settings_logs_subtitle),
                    icon = Iconsax.IconsaxDocumentText,
                    onClick = { navigationCommands.navigateTo(Routes.Logs()) })
            },
            {
                val issueReportController: IssueReportController = koinInject()
                NavigationItem(
                    title = stringResource(Res.string.logs_action_report),
                    subtitle = stringResource(Res.string.settings_report_problem_subtitle),
                    icon = FeatherIcons.AlertCircle,
                    onClick = { issueReportController.open(ReportTarget.CurrentSession) })
            }))
}

@Composable
private fun NavigationItem(title: String, subtitle: String, icon: ImageVector, onClick: () -> Unit) {
    SettingCardItem(
        title = title,
        subtitle = subtitle,
        icon = { SettingsItemIcon(icon, title) },
        trailingContent = {
            AppIcon(
                imageVector = FeatherIcons.ChevronRight,
                contentDescription = null,
                tint = AppTheme.colors.onSurfaceVariant)
        },
        onClick = onClick)
}
