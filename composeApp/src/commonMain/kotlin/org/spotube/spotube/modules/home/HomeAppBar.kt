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

package org.spotube.spotube.modules.home

import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.composeunstyled.Text
import com.composeunstyled.currentWindowWidthBreakpoint
import org.jetbrains.compose.resources.Font
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.spotube.millennium.adaptive.WindowBreakpoints
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.core.ui.component.ApplicationMainBar
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.modules.shell.ConnectStatusBanner
import org.spotube.spotube.modules.support.LocalSupportPrompt
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxHeart2
import org.spotube.spotube.resources.iconsax.IconsaxMirrorScreenRegular
import org.spotube.spotube.resources.iconsax.IconsaxSoundTwotone
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.cookie_regular
import spotube.composeapp.generated.resources.devices_title
import spotube.composeapp.generated.resources.home_title_browse
import spotube.composeapp.generated.resources.jam_screen_title
import spotube.composeapp.generated.resources.support_button_label

/**
 * Home's top bar and, on small screens, the banner that says the user is in a room.
 * Also shown by the no-plugin placeholder of Home, so Jam, Devices and Support stay reachable.
 */
@Composable
fun HomeAppBar() {
    val navigationCommands = koinInject<NavigationCommands>()
    val openSupport = LocalSupportPrompt.current
    val isSmallScreen = currentWindowWidthBreakpoint() isBelow WindowBreakpoints.Expanded
    ApplicationMainBar(
        backButton = false,
        title = {
            if (isSmallScreen) {
                Text(
                    "Spotube",
                    style = AppTheme.typography.headlineLarge.copy(
                        fontFamily = FontFamily(
                            listOf(Font(Res.font.cookie_regular, weight = FontWeight.Normal))
                        )
                    ),
                    color = AppTheme.colors.onSurface
                )
            } else {
                Text(stringResource(Res.string.home_title_browse))
            }

        },
        actions = {
            if (isSmallScreen) {
                MillenniumIconButton(
                    onClick = { navigationCommands.navigateTo(Routes.Devices) },
                    style = MillenniumIconButtonStyle.Quiet
                ) {
                    AppIcon(
                        imageVector = Iconsax.IconsaxMirrorScreenRegular,
                        contentDescription = stringResource(Res.string.devices_title)
                    )
                }
                MillenniumIconButton(
                    onClick = { navigationCommands.navigateTo(Routes.Jam) },
                    style = MillenniumIconButtonStyle.Quiet
                ) {
                    AppIcon(
                        imageVector = Iconsax.IconsaxSoundTwotone,
                        contentDescription = stringResource(Res.string.jam_screen_title)
                    )
                }
                val supportLabel = stringResource(Res.string.support_button_label)
                MillenniumIconButton(
                    onClick = openSupport,
                    style = MillenniumIconButtonStyle.Quiet
                ) {
                    AppIcon(
                        imageVector = Iconsax.IconsaxHeart2,
                        contentDescription = supportLabel
                    )
                }
            }
        })
    if (isSmallScreen) {
        ConnectStatusBanner(
            onOpenRemote = { navigationCommands.navigateTo(Routes.RemoteControl) },
            onOpenJam = { navigationCommands.navigateTo(Routes.Jam) }
        )
    }
}
