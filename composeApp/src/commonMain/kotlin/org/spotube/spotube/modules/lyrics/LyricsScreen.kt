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

package org.spotube.spotube.modules.lyrics

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import coil3.compose.AsyncImage
import com.composeunstyled.Text
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel
import org.spotube.millennium.composables.MillenniumBarsLoader
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.millennium.theme.MillenniumTheme
import org.spotube.millennium.theme.millenniumSurface
import org.spotube.spotube.core.ui.component.ApplicationMainBar
import org.spotube.spotube.core.ui.component.CanvasVideo
import org.spotube.spotube.core.ui.misc.LocalReducedMotion
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.core.ui.theming.appPanelBrush
import org.spotube.spotube.modules.plugin.PluginManager
import org.spotube.spotube.modules.plugin.components.PluginPermissionDialog
import org.spotube.spotube.modules.settings.LyricsCanvasMode
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxArrowDown4
import org.spotube.spotube.resources.iconsax.IconsaxSetting2
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.common_close
import spotube.composeapp.generated.resources.common_unknown_error
import spotube.composeapp.generated.resources.lyrics_no_lyrics
import spotube.composeapp.generated.resources.lyrics_options

@Composable
fun LyricsScreen(
    viewModel: LyricsViewModel = koinViewModel(),
    modifier: Modifier = Modifier,
    onClose: (() -> Unit)? = null,
) {
    val uiState by viewModel.uiState.collectAsState()
    val colors = MillenniumTheme.colors
    val density = LocalDensity.current
    val bottomInset = with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }
    var showOptions by remember { mutableStateOf(false) }
    val backState = rememberNavigationEventState(currentInfo = NavigationEventInfo.None)
    NavigationBackHandler(
        state = backState,
        isBackEnabled = onClose != null,
        onBackCompleted = { onClose?.invoke() },
    )

    if (showOptions) {
        LyricsOptionsSheet(
            settings = uiState.settings,
            spicyPlugin = uiState.spicyPlugin,
            pluginInstalling = uiState.pluginInstalling,
            pluginInstallFailed = uiState.pluginInstallFailed,
            onInstallPlugin = viewModel::installSpicyPlugin,
            onUsePlugin = viewModel::activateSpicyPlugin,
            onDismiss = { showOptions = false },
            onSizeChange = viewModel::setSizePercent,
            onBlurChange = viewModel::setBlurInactiveLines,
            onRomanizationChange = viewModel::setShowRomanization,
            onOffsetChange = viewModel::setOffsetMs,
            onOptionsChange = viewModel::updateLyricsOptions,
        )
    }

    uiState.pendingPlugin?.let { pending ->
        PluginPermissionDialog(
            pluginInfo = pending.entry,
            title = pending.title,
            message = pending.message,
            confirmLabel = pending.confirmLabel,
            existingPlugin = pending.existingEntry,
            permissions = pending.permissions,
            logoPath = pending.previewLogoPath,
            onConfirm =
                viewModel::confirmPluginInstall.takeIf {
                    pending.kind != PluginManager.InstallPromptKind.INFO && pending.confirmLabel != null
                },
            isConfirming = uiState.isConfirmingInstall,
            onDismiss = viewModel::dismissPluginInstall,
        )
    }

    BoxWithConstraints(
        modifier =
            modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to colors.accent.copy(alpha = 0.14f),
                        0.55f to colors.background,
                        1f to colors.background,
                    ),
                ),
    ) {
        val isWide = maxWidth >= 840.dp
        val reducedMotion = LocalReducedMotion.current
        val canvasUrl = uiState.canvasUrl.takeUnless { reducedMotion }
        val canvasBackground = canvasUrl != null && uiState.settings.canvasMode == LyricsCanvasMode.BACKGROUND
        if (uiState.settings.dynamicBackground || canvasBackground) {
            // The cover stays underneath a canvas: it shows while the video loads and if it fails.
            if (uiState.settings.dynamicBackground) {
                CoverBackground(uiState.coverUrl, colors.background, Modifier.matchParentSize())
            }
            if (canvasBackground) {
                CanvasBackground(canvasUrl, colors.background, Modifier.matchParentSize())
            }
        }

        Column(Modifier.fillMaxSize()) {
            // Always draw the app bar: on desktop it carries the window controls, which must stay
            // available over full-screen lyrics (including the compact in-window overlay).
            ApplicationMainBar(
                transparent = true,
                backButton = onClose == null,
                title = {
                    if (onClose != null) {
                        MillenniumIconButton(
                            onClick = onClose,
                            style = MillenniumIconButtonStyle.Quiet,
                        ) {
                            AppIcon(
                                imageVector = Iconsax.IconsaxArrowDown4,
                                contentDescription = stringResource(Res.string.common_close),
                            )
                        }
                    }
                },
                actions = {
                    MillenniumIconButton(
                        onClick = { showOptions = true },
                        style = MillenniumIconButtonStyle.Quiet,
                    ) {
                        AppIcon(
                            imageVector = Iconsax.IconsaxSetting2,
                            contentDescription = stringResource(Res.string.lyrics_options),
                        )
                    }
                },
            )

            if (isWide) {
                Row(
                    modifier =
                        Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(horizontal = 40.dp),
                    horizontalArrangement = Arrangement.spacedBy(40.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TrackPane(
                        uiState,
                        canvasUrl.takeIf { uiState.settings.canvasMode == LyricsCanvasMode.COVER },
                        Modifier.weight(0.38f),
                    )
                    Column(Modifier.weight(0.62f).fillMaxHeight()) {
                        LyricsBody(uiState, viewModel, bottomInset)
                    }
                }
            } else {
                CompactTrackHeader(
                    uiState,
                    canvasUrl.takeIf { uiState.settings.canvasMode == LyricsCanvasMode.COVER },
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                )
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp),
                ) {
                    LyricsBody(uiState, viewModel, bottomInset)
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.LyricsBody(
    uiState: LyricsUiState,
    viewModel: LyricsViewModel,
    bottomInset: Dp,
) {
    when {
        uiState.isLoading -> {
            CenteredMessage {
                MillenniumBarsLoader(size = 48.dp)
            }
        }

        uiState.error != null -> {
            CenteredMessage {
                Text(
                    text = uiState.error ?: stringResource(Res.string.common_unknown_error),
                    style = AppTheme.typography.bodyLarge,
                    color = MillenniumTheme.colors.danger,
                    textAlign = TextAlign.Center,
                )
            }
        }

        uiState.lines.isEmpty() -> {
            CenteredMessage {
                Text(
                    text = stringResource(Res.string.lyrics_no_lyrics),
                    style = AppTheme.typography.bodyLarge,
                    color = MillenniumTheme.colors.muted,
                    textAlign = TextAlign.Center,
                )
            }
        }

        else -> {
            LyricsView(
                lines = uiState.lines,
                focusIndex = uiState.focusIndex,
                activeIndices = uiState.activeIndices,
                // Collected inside the view, so position updates never recompose this screen.
                clock = viewModel.clock,
                settings = uiState.settings,
                songwriters = uiState.songwriters,
                attribution = uiState.attribution,
                onSeek = viewModel::seekToMs,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                bottomInset = bottomInset,
            )
        }
    }
}

@Composable
private fun CoverArt(
    url: String,
    size: Dp,
    radius: Dp,
    elevation: Dp,
    modifier: Modifier = Modifier,
    canvasUrl: String? = null,
) {
    val colors = MillenniumTheme.colors
    Box(
        modifier =
            modifier
                .size(size)
                .millenniumSurface(
                    background = appPanelBrush(),
                    shape = RoundedCornerShape(radius),
                    borderColor = colors.border,
                    borderWidth = 1.dp,
                    shadowElevation = elevation,
                ),
    ) {
        AsyncImage(
            model = url.takeIf { it.isNotBlank() },
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
        )
        if (canvasUrl != null) {
            // Drawn over the still cover, which shows while the video loads or if it fails.
            CanvasVideo(canvasUrl, Modifier.fillMaxSize().clip(RoundedCornerShape(radius)))
        }
    }
}

@Composable
private fun TrackPane(
    uiState: LyricsUiState,
    canvasUrl: String?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxHeight(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        CoverArt(
            url = uiState.coverUrl,
            size = 280.dp,
            radius = 24.dp,
            elevation = 14.dp,
            canvasUrl = canvasUrl,
        )
        Spacer(Modifier.height(24.dp))
        Text(
            text = uiState.trackTitle,
            style = AppTheme.typography.headlineSmall,
            color = MillenniumTheme.colors.text,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = uiState.trackArtists,
            style = AppTheme.typography.bodyLarge,
            color = MillenniumTheme.colors.muted,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun CompactTrackHeader(
    uiState: LyricsUiState,
    canvasUrl: String?,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverArt(
            url = uiState.coverUrl,
            size = if (canvasUrl != null) 72.dp else 48.dp,
            radius = 12.dp,
            elevation = 4.dp,
            canvasUrl = canvasUrl,
        )
        Column(Modifier.weight(1f)) {
            Text(
                text = uiState.trackTitle,
                style = AppTheme.typography.titleSmall,
                color = MillenniumTheme.colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = uiState.trackArtists,
                style = AppTheme.typography.bodySmall,
                color = MillenniumTheme.colors.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ColumnScope.CenteredMessage(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier.weight(1f).fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** The track's canvas video behind the lyrics, dimmed so the text stays readable. */
@Composable
private fun CanvasBackground(
    url: String,
    base: Color,
    modifier: Modifier = Modifier,
) {
    Box(modifier.clipToBounds()) {
        CanvasVideo(url, Modifier.fillMaxSize())
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    0f to base.copy(alpha = 0.35f),
                    0.5f to base.copy(alpha = 0.55f),
                    1f to base.copy(alpha = 0.8f),
                ),
            ),
        )
    }
}

/**
 * The cover art, blurred and slowly turning, behind the lyrics view (as in Spicy Lyrics).
 * Where the platform can't blur (Android before 12), it is only dimmed further.
 */
@Composable
private fun CoverBackground(
    url: String,
    base: Color,
    modifier: Modifier = Modifier,
) {
    if (url.isBlank()) return
    val angle = if (LocalReducedMotion.current) 0f else turningAngle()
    Box(modifier.clipToBounds()) {
        AsyncImage(
            model = url,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier =
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = 2.4f
                        scaleY = 2.4f
                        rotationZ = angle
                        val radius = 72.dp.toPx()
                        renderEffect = BlurEffect(radius, radius, TileMode.Clamp)
                    },
        )
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    0f to base.copy(alpha = 0.45f),
                    0.5f to base.copy(alpha = 0.55f),
                    1f to base.copy(alpha = 0.8f),
                ),
            ),
        )
    }
}

@Composable
private fun turningAngle(): Float {
    val angle by rememberInfiniteTransition().animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(90_000, easing = LinearEasing), RepeatMode.Restart),
    )
    return angle
}
