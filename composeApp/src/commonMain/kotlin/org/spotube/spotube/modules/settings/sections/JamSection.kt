/*
 * Copyright (C) 2026 Kingkor Roy Tirtho and Spotube Contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.spotube.spotube.modules.settings.sections


import org.spotube.spotube.core.ui.theming.AppIcon
import androidx.compose.foundation.lazy.LazyListScope

import org.spotube.spotube.core.ui.theming.AppTheme
import compose.icons.FeatherIcons
import compose.icons.feathericons.ChevronRight
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.modules.settings.UserSettings
import org.spotube.spotube.modules.settings.components.SettingCardItem
import org.spotube.spotube.resources.iconsax.CustomServer
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxSoundTwotone
import org.jetbrains.compose.resources.stringResource
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.jam_setup_join_button
import spotube.composeapp.generated.resources.settings_jam_join_subtitle
import spotube.composeapp.generated.resources.settings_jam_server_title
import spotube.composeapp.generated.resources.settings_section_jam

internal fun LazyListScope.jamSection(
    settings: UserSettings,
    navigationCommands: NavigationCommands) {
    settingsSectionHeader(Res.string.settings_section_jam)
    settingsSectionCard(
        items = listOf(
            {
                // The Jam tab and the Home button are hidden until a metadata plugin is set up, so a new
                // user would have no way to enter a room code. This is the always-available way in.
                SettingCardItem(
                    title = stringResource(Res.string.jam_setup_join_button),
                    subtitle = stringResource(Res.string.settings_jam_join_subtitle),
                    icon = {
                        SettingsItemIcon(
                            Iconsax.IconsaxSoundTwotone,
                            stringResource(Res.string.jam_setup_join_button))
                    },
                    trailingContent = {
                        AppIcon(
                            imageVector = FeatherIcons.ChevronRight,
                            contentDescription = stringResource(Res.string.jam_setup_join_button),
                            tint = AppTheme.colors.onSurfaceVariant)
                    },
                    onClick = { navigationCommands.navigateTo(Routes.Jam) })
            },
            {
                SettingCardItem(
                    title = stringResource(Res.string.settings_jam_server_title),
                    subtitle = settings.jamServerUrl,
                    icon = {
                        SettingsItemIcon(
                            Iconsax.CustomServer,
                            stringResource(Res.string.settings_jam_server_title))
                    },
                    trailingContent = {
                        AppIcon(
                            imageVector = FeatherIcons.ChevronRight,
                            contentDescription = stringResource(Res.string.settings_jam_server_title),
                            tint = AppTheme.colors.onSurfaceVariant)
                    },
                    onClick = { navigationCommands.navigateTo(Routes.JamSettings) })
            })
    )
}
