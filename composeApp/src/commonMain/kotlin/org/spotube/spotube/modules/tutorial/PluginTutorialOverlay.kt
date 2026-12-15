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

package org.spotube.spotube.modules.tutorial

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateRectAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composeunstyled.Text
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.composables.MillenniumButton
import org.spotube.millennium.composables.MillenniumButtonStyle
import org.spotube.millennium.composables.MillenniumCard
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxBoxAdd
import org.spotube.spotube.resources.iconsax.IconsaxCheckCircle
import org.spotube.spotube.resources.iconsax.IconsaxNext
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.plugin_tutorial_discover_body
import spotube.composeapp.generated.resources.plugin_tutorial_discover_title
import spotube.composeapp.generated.resources.plugin_tutorial_done
import spotube.composeapp.generated.resources.plugin_tutorial_next
import spotube.composeapp.generated.resources.plugin_tutorial_open_plugins_action
import spotube.composeapp.generated.resources.plugin_tutorial_open_plugins_body
import spotube.composeapp.generated.resources.plugin_tutorial_open_plugins_title
import spotube.composeapp.generated.resources.plugin_tutorial_select_body
import spotube.composeapp.generated.resources.plugin_tutorial_select_title
import spotube.composeapp.generated.resources.plugin_tutorial_skip
import spotube.composeapp.generated.resources.plugin_tutorial_step_counter
import kotlin.math.roundToInt

val LocalPluginTutorialController = staticCompositionLocalOf<PluginTutorialController?> { null }

/** Registers this composable's root bounds as a spotlight target for the guided plugin tutorial. */
fun Modifier.pluginTutorialTarget(target: PluginTutorialTarget): Modifier = composed {
    val controller = LocalPluginTutorialController.current ?: return@composed this
    DisposableEffect(controller, target) {
        onDispose { controller.unregisterTarget(target) }
    }
    this.onGloballyPositioned { coords ->
        if (coords.isAttached) {
            controller.registerTarget(target, coords.boundsInRoot())
        }
    }
}

/**
 * Full-screen coach-mark spotlight overlay rendered above [org.spotube.spotube.modules.shell.AppShell].
 * Taps inside the spotlight cutout pass directly through to the real UI control underneath, while
 * taps outside are absorbed so the user stays focused on the guided step.
 */
@Composable
fun PluginTutorialOverlay(
    controller: PluginTutorialController,
    modifier: Modifier = Modifier,
) {
    val state by controller.uiState.collectAsStateWithLifecycle()
    AnimatedVisibility(
        visible = state.isVisible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier.fillMaxSize(),
    ) {
        val step = state.step ?: return@AnimatedVisibility
        PluginTutorialScrimAndCard(
            state = state,
            step = step,
            onPrimaryAction = controller::onPrimaryAction,
            onSkip = controller::skip,
        )
    }
}

@Composable
private fun PluginTutorialScrimAndCard(
    state: PluginTutorialUiState,
    step: PluginTutorialStep,
    onPrimaryAction: () -> Unit,
    onSkip: () -> Unit,
) {
    val density = LocalDensity.current
    var overlayOrigin by remember { mutableStateOf(Offset.Zero) }
    var cardSize by remember { mutableStateOf(IntSize.Zero) }
    val primaryColor = AppTheme.colors.primary

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                if (coords.isAttached) {
                    overlayOrigin = coords.positionInRoot()
                }
            },
    ) {
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        val spotlightPadPx = with(density) { 8.dp.toPx() }
        val cornerRadiusPx = with(density) { 14.dp.toPx() }
        val strokeWidthPx = with(density) { 2.dp.toPx() }
        val marginPx = with(density) { 16.dp.toPx() }
        val gapPx = with(density) { 14.dp.toPx() }

        val rawLocalTarget = state.targetBounds?.let { bounds ->
            Rect(
                left = (bounds.left - overlayOrigin.x - spotlightPadPx).coerceIn(0f, widthPx),
                top = (bounds.top - overlayOrigin.y - spotlightPadPx).coerceIn(0f, heightPx),
                right = (bounds.right - overlayOrigin.x + spotlightPadPx).coerceIn(0f, widthPx),
                bottom = (bounds.bottom - overlayOrigin.y + spotlightPadPx).coerceIn(0f, heightPx),
            ).takeIf { it.width > 4f && it.height > 4f }
        }

        val animatedTarget by animateRectAsState(
            targetValue = rawLocalTarget ?: Rect.Zero,
            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
            label = "tutorialSpotlight",
        )
        val hasSpotlight = rawLocalTarget != null && animatedTarget.width > 4f && animatedTarget.height > 4f

        // Draw dimmed scrim with a smooth rounded-rect cutout and accent highlight ring.
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen },
        ) {
            drawRect(color = Color.Black.copy(alpha = 0.58f))
            if (hasSpotlight) {
                val topLeft = Offset(animatedTarget.left, animatedTarget.top)
                val size = Size(animatedTarget.width, animatedTarget.height)
                val radius = CornerRadius(cornerRadiusPx, cornerRadiusPx)
                drawRoundRect(
                    color = Color.Transparent,
                    topLeft = topLeft,
                    size = size,
                    cornerRadius = radius,
                    blendMode = BlendMode.Clear,
                )
                drawRoundRect(
                    color = primaryColor,
                    topLeft = topLeft,
                    size = size,
                    cornerRadius = radius,
                    style = Stroke(width = strokeWidthPx),
                )
            }
        }

        // Absorb taps outside the spotlight cutout while letting taps inside reach the real control.
        if (hasSpotlight) {
            ScrimHitBlocker(
                widthPx = widthPx,
                heightPx = heightPx,
                hole = animatedTarget,
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
            )
        }

        // Position the coach-mark card below or above the spotlight (falling back to bottom-center).
        val cardOffset = remember(hasSpotlight, animatedTarget, cardSize, widthPx, heightPx) {
            if (!hasSpotlight || cardSize.width == 0 || cardSize.height == 0) {
                val x = ((widthPx - cardSize.width) / 2f).coerceAtLeast(marginPx)
                val y = (heightPx - cardSize.height - marginPx * 2f).coerceAtLeast(marginPx)
                IntOffset(x.roundToInt(), y.roundToInt())
            } else {
                val centerX = (animatedTarget.left + animatedTarget.right) / 2f
                val maxX = (widthPx - cardSize.width - marginPx).coerceAtLeast(marginPx)
                val x = (centerX - cardSize.width / 2f).coerceIn(marginPx, maxX)

                val spaceBelow = heightPx - animatedTarget.bottom - gapPx - marginPx
                val spaceAbove = animatedTarget.top - gapPx - marginPx
                val y = when {
                    spaceBelow >= cardSize.height -> animatedTarget.bottom + gapPx
                    spaceAbove >= cardSize.height -> animatedTarget.top - gapPx - cardSize.height
                    else -> (heightPx - cardSize.height - marginPx).coerceAtLeast(marginPx)
                }
                IntOffset(x.roundToInt(), y.roundToInt())
            }
        }

        TutorialCoachCard(
            step = step,
            stepNumber = state.stepNumber,
            totalSteps = state.totalSteps,
            onPrimaryAction = onPrimaryAction,
            onSkip = onSkip,
            modifier = Modifier
                .offset { cardOffset }
                .padding(horizontal = 0.dp)
                .widthIn(max = (maxWidth - 32.dp).coerceAtMost(380.dp))
                .onSizeChanged { cardSize = it },
        )
    }
}

/** Four invisible click-absorbing strips framing [hole] so interactions inside [hole] pass through. */
@Composable
private fun ScrimHitBlocker(
    widthPx: Float,
    heightPx: Float,
    hole: Rect,
) {
    val density = LocalDensity.current
    val topH = with(density) { hole.top.coerceAtLeast(0f).toDp() }
    val bottomTop = with(density) { hole.bottom.coerceIn(0f, heightPx).toDp() }
    val bottomH = with(density) { (heightPx - hole.bottom).coerceAtLeast(0f).toDp() }
    val holeTop = with(density) { hole.top.coerceIn(0f, heightPx).toDp() }
    val holeH = with(density) { hole.height.coerceAtLeast(0f).toDp() }
    val leftW = with(density) { hole.left.coerceAtLeast(0f).toDp() }
    val rightLeft = with(density) { hole.right.coerceIn(0f, widthPx).toDp() }
    val rightW = with(density) { (widthPx - hole.right).coerceAtLeast(0f).toDp() }

    val absorb = Modifier.clickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = null,
        onClick = {},
    )

    if (topH > 0.dp) {
        Box(Modifier.fillMaxWidth().height(topH).then(absorb))
    }
    if (bottomH > 0.dp) {
        Box(Modifier.offset(y = bottomTop).fillMaxWidth().height(bottomH).then(absorb))
    }
    if (leftW > 0.dp && holeH > 0.dp) {
        Box(Modifier.offset(y = holeTop).width(leftW).height(holeH).then(absorb))
    }
    if (rightW > 0.dp && holeH > 0.dp) {
        Box(Modifier.offset(x = rightLeft, y = holeTop).width(rightW).height(holeH).then(absorb))
    }
}

@Composable
private fun TutorialCoachCard(
    step: PluginTutorialStep,
    stepNumber: Int,
    totalSteps: Int,
    onPrimaryAction: () -> Unit,
    onSkip: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val titleRes = when (step) {
        PluginTutorialStep.OPEN_PLUGINS -> Res.string.plugin_tutorial_open_plugins_title
        PluginTutorialStep.DISCOVER_AND_INSTALL -> Res.string.plugin_tutorial_discover_title
        PluginTutorialStep.SELECT_DEFAULTS -> Res.string.plugin_tutorial_select_title
    }
    val bodyRes = when (step) {
        PluginTutorialStep.OPEN_PLUGINS -> Res.string.plugin_tutorial_open_plugins_body
        PluginTutorialStep.DISCOVER_AND_INSTALL -> Res.string.plugin_tutorial_discover_body
        PluginTutorialStep.SELECT_DEFAULTS -> Res.string.plugin_tutorial_select_body
    }
    val actionRes = when (step) {
        PluginTutorialStep.OPEN_PLUGINS -> Res.string.plugin_tutorial_open_plugins_action
        PluginTutorialStep.DISCOVER_AND_INSTALL -> Res.string.plugin_tutorial_next
        PluginTutorialStep.SELECT_DEFAULTS -> Res.string.plugin_tutorial_done
    }

    MillenniumCard(modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(AppTheme.colors.primary.copy(alpha = 0.14f))
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        Text(
                            text = stringResource(Res.string.plugin_tutorial_step_counter, stepNumber, totalSteps),
                            style = AppTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = AppTheme.colors.primary,
                        )
                    }
                    AppIcon(
                        imageVector = Iconsax.IconsaxBoxAdd,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = AppTheme.colors.primary,
                    )
                }

                MillenniumButton(
                    onClick = onSkip,
                    style = MillenniumButtonStyle.Quiet,
                ) {
                    Text(
                        text = stringResource(Res.string.plugin_tutorial_skip),
                        color = AppTheme.colors.onSurfaceVariant,
                    )
                }
            }

            Text(
                text = stringResource(titleRes),
                style = AppTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = AppTheme.colors.onSurface,
            )

            Text(
                text = stringResource(bodyRes),
                style = AppTheme.typography.bodyMedium,
                color = AppTheme.colors.onSurfaceVariant,
            )

            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Spacer(Modifier.weight(1f))
                MillenniumButton(
                    onClick = onPrimaryAction,
                    style = MillenniumButtonStyle.Primary,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = stringResource(actionRes),
                            fontWeight = FontWeight.SemiBold,
                        )
                        AppIcon(
                            imageVector = if (step == PluginTutorialStep.SELECT_DEFAULTS) {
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
    }
}
