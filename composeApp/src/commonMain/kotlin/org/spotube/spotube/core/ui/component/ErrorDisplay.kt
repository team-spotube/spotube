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

package org.spotube.spotube.core.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composeunstyled.Text
import compose.icons.FeatherIcons
import compose.icons.feathericons.AlertCircle
import compose.icons.feathericons.Copy
import compose.icons.feathericons.Maximize2
import compose.icons.feathericons.RefreshCw
import compose.icons.feathericons.WifiOff
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import org.spotube.millennium.composables.MillenniumButton
import org.spotube.millennium.composables.MillenniumButtonStyle
import org.spotube.millennium.composables.MillenniumDialog
import org.spotube.millennium.composables.MillenniumDialogBody
import org.spotube.millennium.composables.MillenniumDialogClose
import org.spotube.millennium.composables.MillenniumDialogFooter
import org.spotube.millennium.composables.MillenniumDialogHeader
import org.spotube.millennium.composables.MillenniumDialogTitle
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.millennium.theme.millenniumSurface
import org.spotube.spotube.core.network.connectivity.NetworkMonitor
import org.spotube.spotube.core.network.connectivity.NetworkStatus
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.core.ui.theming.appBackground
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.CollectionsSlots
import org.spotube.spotube.core.ui.theming.engine.ContentSlots
import org.spotube.spotube.modules.plugin.MetadataAuthViewModel
import spotube.composeapp.generated.resources.*

@Composable
fun ErrorDisplay(
    errorMessage: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    authViewModel: MetadataAuthViewModel = koinViewModel(),
    networkMonitor: NetworkMonitor = koinInject(),
) {
    val authState by authViewModel.uiState.collectAsStateWithLifecycle()
    if (authState.loginRequired) {
        LoginRequiredDisplay(
            pluginName = authState.pluginName,
            onLogin = authViewModel::login,
            isLoggingIn = authState.isLoggingIn,
            modifier = modifier,
        )
        return
    }
    val network by networkMonitor.status.collectAsStateWithLifecycle()
    ErrorContent(
        kind = errorKind(errorMessage, network == NetworkStatus.Online),
        errorMessage = errorMessage,
        onRetry = onRetry,
        modifier = modifier,
    )
}

/** A calm sentence about what happened and what to do, with the technical message behind "Details". */
@Composable
internal fun ErrorContent(
    kind: ErrorKind,
    errorMessage: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    initiallyExpanded: Boolean = false,
) {
    var showDetails by rememberSaveable { mutableStateOf(initiallyExpanded) }
    var showFullLog by remember { mutableStateOf(false) }
    val clipboardManager = LocalClipboardManager.current
    val look = AppComponents.slot(ContentSlots.ErrorDisplay)[AppState.Default]
    val panel = AppComponents.slot(CollectionsSlots.ErrorLog)[AppState.Default]

    val icon = if (kind == ErrorKind.Other) FeatherIcons.AlertCircle else FeatherIcons.WifiOff
    val title =
        stringResource(
            when (kind) {
                ErrorKind.Offline -> Res.string.error_offline_title
                ErrorKind.Connection -> Res.string.error_connection_title
                ErrorKind.Other -> Res.string.error_title
            },
        )
    val description =
        stringResource(
            when (kind) {
                ErrorKind.Offline -> Res.string.error_offline_description
                ErrorKind.Connection -> Res.string.error_connection_description
                ErrorKind.Other -> Res.string.error_description
            },
        )

    // It fills a page (and scrolls on short screens) or sits in a list, which does the scrolling itself.
    BoxWithConstraints(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val scroll = if (constraints.hasBoundedHeight) Modifier.verticalScroll(rememberScrollState()) else Modifier
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .then(scroll)
                    .padding(look.padding),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(look.spacing),
        ) {
            AppIcon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(look.iconSize),
                tint = look.iconTint,
            )

            Column(
                modifier = Modifier.widthIn(max = panel.maxWidth),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(look.spacing / 2),
            ) {
                Text(text = title, style = look.titleStyle, textAlign = TextAlign.Center)
                Text(text = description, style = look.descriptionStyle, textAlign = TextAlign.Center)
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(look.spacing / 4),
            ) {
                MillenniumButton(onClick = onRetry, modifier = Modifier.heightIn(min = look.retryHeight)) {
                    AppIcon(
                        imageVector = FeatherIcons.RefreshCw,
                        contentDescription = null,
                        modifier = Modifier.size(look.retryIconSize),
                    )
                    Text(stringResource(Res.string.common_retry))
                }
                // Without the glow a quiet button draws nothing until it is hovered or focused.
                MillenniumButton(
                    onClick = { showDetails = !showDetails },
                    style = MillenniumButtonStyle.Quiet,
                    innerGlowColor = Color.Transparent,
                ) {
                    Text(
                        text =
                            stringResource(if (showDetails) Res.string.error_hide_details else Res.string.error_show_details),
                        style = look.detailsHeaderStyle,
                    )
                }
            }

            if (showDetails) {
                Column(
                    modifier =
                        Modifier
                            .widthIn(max = panel.maxWidth)
                            .fillMaxWidth()
                            .millenniumSurface(
                                background = panel.background,
                                shape = panel.shape,
                                borderColor = panel.borderColor,
                                borderWidth = panel.borderWidth,
                            ),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(look.detailsHeaderPadding),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(text = stringResource(Res.string.error_details), style = look.detailsHeaderStyle)
                        Row {
                            MillenniumIconButton(
                                onClick = { clipboardManager.setText(AnnotatedString(errorMessage)) },
                                modifier = Modifier.size(look.detailsActionSize),
                                style = MillenniumIconButtonStyle.Quiet,
                            ) {
                                AppIcon(
                                    imageVector = FeatherIcons.Copy,
                                    contentDescription = stringResource(Res.string.error_copy_to_clipboard),
                                    modifier = Modifier.size(look.detailsIconSize),
                                )
                            }
                            MillenniumIconButton(
                                onClick = { showFullLog = true },
                                modifier = Modifier.size(look.detailsActionSize),
                                style = MillenniumIconButtonStyle.Quiet,
                            ) {
                                AppIcon(
                                    imageVector = FeatherIcons.Maximize2,
                                    contentDescription = stringResource(Res.string.error_view_full_log),
                                    modifier = Modifier.size(look.detailsIconSize),
                                )
                            }
                        }
                    }
                    SelectionContainer {
                        Text(
                            text = errorMessage,
                            style = look.logStyle,
                            maxLines = look.logMaxLines,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(look.logPadding),
                        )
                    }
                }
            }
        }
    }

    if (showFullLog) {
        ErrorLogDialog(
            errorMessage = errorMessage,
            onDismiss = { showFullLog = false },
        )
    }
}

@Composable
private fun ErrorLogDialog(
    errorMessage: String,
    onDismiss: () -> Unit,
) {
    val clipboardManager = LocalClipboardManager.current

    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    MillenniumDialog(
        visible = shown,
        onDismissRequest = onDismiss,
        modifier = Modifier.safeDrawingPadding(),
    ) {
        MillenniumDialogHeader {
            MillenniumDialogTitle(
                text = stringResource(Res.string.error_full_log_title),
                textStyle = AppTheme.typography.titleMedium,
            )
            MillenniumIconButton(
                onClick = {
                    clipboardManager.setText(AnnotatedString(errorMessage))
                },
                style = MillenniumIconButtonStyle.Quiet,
            ) {
                AppIcon(
                    imageVector = FeatherIcons.Copy,
                    contentDescription = stringResource(Res.string.error_copy_to_clipboard),
                )
            }
            MillenniumDialogClose()
        }
        MillenniumDialogBody(scrollable = false) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(400.dp)
                        .clip(AppTheme.shapes.small)
                        .background(AppTheme.colors.surfaceContainerHighest.copy(alpha = 0.3f)),
            ) {
                SelectionContainer {
                    Text(
                        text = errorMessage,
                        style =
                            AppTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = AppTheme.colors.onSurfaceVariant,
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(12.dp),
                    )
                }
            }
        }
        MillenniumDialogFooter {
            MillenniumButton(
                onClick = onDismiss,
                style = MillenniumButtonStyle.Secondary,
            ) {
                Text(stringResource(Res.string.common_close))
            }
        }
    }
}

@Preview
@Composable
private fun ErrorLogDialogPreview() {
    Box(modifier = Modifier.fillMaxSize().appBackground()) {
        ErrorLogDialog(
            errorMessage = "This is an error message",
            onDismiss = {},
        )
    }
}
