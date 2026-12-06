package org.spotube.spotube.modules.welcome.pages

import androidx.compose.runtime.Composable
import org.spotube.spotube.modules.settings.ThemeSettingsScreen

/** The same appearance, theme selection and discovery flow as Settings, in-place. */
@Composable
fun AppearancePage() {
    ThemeSettingsScreen(onboarding = true)
}
