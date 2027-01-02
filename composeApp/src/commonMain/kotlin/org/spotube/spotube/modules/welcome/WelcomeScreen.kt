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

package org.spotube.spotube.modules.welcome

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composeunstyled.LocalTextStyle
import com.composeunstyled.Text
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.composables.MillenniumButton
import org.spotube.millennium.composables.MillenniumButtonStyle
import org.spotube.millennium.composables.MillenniumCard
import org.spotube.millennium.composables.MillenniumSeparator
import org.spotube.millennium.composables.MillenniumTabGroup
import org.spotube.millennium.theme.MillenniumTheme
import org.spotube.spotube.core.ui.component.ApplicationMainBar
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.modules.welcome.pages.AppearancePage
import org.spotube.spotube.modules.welcome.pages.BrandingPage
import org.spotube.spotube.modules.welcome.pages.DonationPage
import org.spotube.spotube.modules.welcome.pages.HowItWorksPage
import org.spotube.spotube.modules.welcome.pages.PluginsPage
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxCheckCircle
import org.spotube.spotube.resources.iconsax.IconsaxNext
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.welcome_skip

/** Below this width the welcome card trims its margins and step tabs. */
private val WelcomeCompactWidth = 520.dp

private val CompactTabTextStyle =
    TextStyle(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.SemiBold)

/**
 * First-run Welcome/Onboarding screen. It is a route
 * ([org.spotube.spotube.core.navigation.Routes.Welcome]) rendered inside the app shell.
 *
 * The steps are exposed through a Millennium tab group rather than ad-hoc dots or a footer
 * walk-through, so the screen reads as one deliberate panel on every window size.
 * Each step owns its content and the footer only carries the forward action.
 */
@Composable
fun WelcomeScreen(viewModel: WelcomeViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    WelcomeTheme {
        Box(Modifier.fillMaxSize()) {
            WelcomeBackground()
            // The app bar handles the status bar; everything else must stay clear of the
            // navigation bar (three-button bars are opaque enough to hide the footer) and cutouts.
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)),
            ) {
                ApplicationMainBar(
                    title = {
                        WelcomeWordmark(fontSize = AppTheme.typography.titleLarge.fontSize)
                    },
                    backButton = false,
                    transparent = true,
                    actions = {
                        if (!state.isLastPage) {
                            MillenniumButton(
                                onClick = viewModel::completeOnboarding,
                                style = MillenniumButtonStyle.Quiet,
                            ) {
                                Text(
                                    text = stringResource(Res.string.welcome_skip),
                                    color = AppTheme.colors.onSurfaceVariant,
                                )
                            }
                        }
                    },
                )

                BoxWithConstraints(
                    modifier =
                        Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    // Phones get tighter margins so the five step tabs keep whole words.
                    val compact = maxWidth < WelcomeCompactWidth
                    val outerPadding = if (compact) 8.dp else 16.dp
                    MillenniumCard(
                        modifier =
                            Modifier
                                .padding(outerPadding)
                                .widthIn(max = 1040.dp)
                                .fillMaxWidth()
                                .fillMaxHeight(),
                        contentPadding = PaddingValues(0.dp),
                    ) {
                        Column(Modifier.fillMaxSize()) {
                            WelcomeStepSwitcher(
                                modifier =
                                    Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .padding(if (compact) 8.dp else 12.dp),
                                state = state,
                                compact = compact,
                                viewModel = viewModel,
                            )
                            MillenniumSeparator()
                            WelcomeActionBar(
                                state = state,
                                viewModel = viewModel,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WelcomeStepSwitcher(
    state: WelcomeUiState,
    compact: Boolean,
    viewModel: WelcomeViewModel,
    modifier: Modifier = Modifier,
) {
    val labels = welcomeStepLabels.map { stringResource(it) }
    val pagePadding = if (compact) 12.dp else 32.dp
    val tabTheme = MillenniumTheme.tabGroupTheme.states.default
    val listPadding = if (compact) 2.dp else tabTheme.listPadding
    val listSpacing = if (compact) 2.dp else tabTheme.listInnerSpacing
    val tabPadding = if (compact) PaddingValues(vertical = 8.dp, horizontal = 2.dp) else tabTheme.tabPadding
    val tabTextStyle = (if (compact) CompactTabTextStyle else tabTheme.tabTextStyle).copy(textAlign = TextAlign.Center)
    BoxWithConstraints(modifier) {
        // The tabs share the strip equally, so this is the room each label really gets.
        val direction = LocalLayoutDirection.current
        val labelWidth =
            (maxWidth - listPadding * 2 - listSpacing * (labels.size - 1)) / labels.size -
                tabPadding.calculateLeftPadding(direction) - tabPadding.calculateRightPadding(direction)
        MillenniumTabGroup(
            listPadding = listPadding,
            listInnerSpacing = listSpacing,
            tabPadding = tabPadding,
            tabTextStyle = rememberWholeWordTextStyle(labels, tabTextStyle, labelWidth),
            selectedTab = state.currentPageIndex,
            onSelectedTabChange = viewModel::goToPage,
            tabs = labels.indices.toList(),
            modifier = Modifier.fillMaxSize(),
            tabLabel = { labels[it] },
        ) { index ->
            when (index) {
                0 -> {
                    BrandingPage(contentPadding = pagePadding)
                }

                1 -> {
                    DonationPage(
                        donations = state.donations,
                        onDonate = viewModel::openDonation,
                        contentPadding = pagePadding,
                    )
                }

                2 -> {
                    AppearancePage()
                }

                3 -> {
                    PluginsPage()
                }

                else -> {
                    HowItWorksPage(contentPadding = pagePadding)
                }
            }
        }
    }
}

/**
 * [style] shrunk just enough that the longest word of [labels] fits in [width]. Compose breaks a
 * word that is wider than its line in the middle ("Willkomme-n"), which longer languages and large
 * system fonts would otherwise hit.
 */
@Composable
internal fun rememberWholeWordTextStyle(
    labels: List<String>,
    style: TextStyle,
    width: Dp,
): TextStyle {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val inherited = LocalTextStyle.current
    return remember(labels, style, width, measurer, density, inherited) {
        val widestWord =
            labels
                .flatMap { it.split(Regex("\\s+")) }
                .maxOfOrNull { measurer.measure(it, inherited.merge(style), softWrap = false).size.width } ?: 0
        val available = with(density) { width.toPx() }
        if (widestWord <= available || available <= 0f) {
            style
        } else {
            // Glyph widths don't scale perfectly linearly, so leave a little slack.
            val scale = available / widestWord * 0.97f
            style.copy(
                fontSize = style.fontSize * scale,
                lineHeight = if (style.lineHeight.isSpecified) style.lineHeight * scale else style.lineHeight,
            )
        }
    }
}

@Composable
private fun WelcomeActionBar(
    state: WelcomeUiState,
    viewModel: WelcomeViewModel,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(Modifier.weight(1f))
        MillenniumButton(
            onClick = viewModel::onPrimary,
            style = MillenniumButtonStyle.Secondary,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = stringResource(state.primaryLabel),
                    fontWeight = FontWeight.SemiBold,
                )
                AppIcon(
                    imageVector =
                        if (state.isLastPage) {
                            Iconsax.IconsaxCheckCircle
                        } else {
                            Iconsax.IconsaxNext
                        },
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}
