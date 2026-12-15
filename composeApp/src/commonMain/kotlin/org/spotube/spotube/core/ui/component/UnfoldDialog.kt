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

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownColor
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.composables.MillenniumDialog
import org.spotube.millennium.composables.MillenniumDialogBody
import org.spotube.millennium.composables.MillenniumDialogClose
import org.spotube.millennium.composables.MillenniumDialogDescription
import org.spotube.millennium.composables.MillenniumDialogFooter
import org.spotube.millennium.composables.MillenniumDialogHeader
import org.spotube.millennium.composables.MillenniumDialogTheme
import org.spotube.millennium.composables.MillenniumDialogTitle
import org.spotube.millennium.theme.MillenniumControlStateProperty
import org.spotube.millennium.theme.MillenniumTheme
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.common_close_dialog

// The popup motion of the HR web app's Modal.vue: header and footer fade in together, a beat later the body
// unfolds open; closing folds the body shut first, then fades what's left away.
private const val OPEN_DELAY_MS = 200L
private const val BODY_MS = 350
private const val FADE_MS = 150
private const val CLOSE_FADE_DELAY_MS = (BODY_MS - FADE_MS).toLong()

private val LocalUnfoldBodyOpen = compositionLocalOf { true }

/** Millennium's dialog without its springy scale and slide, so only the unfold below moves. */
@Composable
private fun unfoldTheme(): MillenniumDialogTheme {
    val base = MillenniumTheme.dialogTheme
    return remember(base) {
        MillenniumDialogTheme(
            MillenniumControlStateProperty.resolveWith { state ->
                base.states.resolve(state).copy(enterSlideFraction = 0f, exitSlideFraction = 0f)
            })
    }
}

/**
 * Drop-in for [MillenniumDialog]'s building-block overload with the unfold animation. Put a
 * [MillenniumDialogHeader], an [UnfoldDialogBody] and a [MillenniumDialogFooter] inside, as before.
 *
 * Closing through the close cap, the scrim, Escape or back (and `LocalMillenniumDialog.current?.dismiss`) plays the
 * fold first and only then calls [onDismissRequest]; a caller that flips [visible] itself animates too.
 */
@Composable
fun UnfoldDialog(
    visible: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    paneTitle: String = "Dialog",
    content: @Composable ColumnScope.() -> Unit) {
    var shown by remember { mutableStateOf(false) }
    var bodyOpen by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    val currentVisible by rememberUpdatedState(visible)
    val currentDismiss by rememberUpdatedState(onDismissRequest)
    val scope = rememberCoroutineScope()

    LaunchedEffect(visible) {
        if (visible) {
            shown = true
            delay(OPEN_DELAY_MS)
            bodyOpen = true
        } else {
            bodyOpen = false
            delay(CLOSE_FADE_DELAY_MS)
            shown = false
        }
    }

    val dismiss: () -> Unit = {
        if (!closing) {
            closing = true
            scope.launch {
                bodyOpen = false
                delay(CLOSE_FADE_DELAY_MS)
                shown = false
                delay(FADE_MS.toLong())
                currentDismiss()
                // Give the caller a frame to react; if it kept the dialog open, show it again.
                delay(100)
                closing = false
                if (currentVisible) {
                    shown = true
                    bodyOpen = true
                }
            }
        }
    }

    MillenniumDialog(
        visible = shown,
        onDismissRequest = dismiss,
        modifier = modifier,
        paneTitle = paneTitle,
        enterScale = 1f,
        exitScale = 1f,
        animationMillis = FADE_MS,
        closeAnimationMillis = FADE_MS,
        theme = unfoldTheme()) {
        CompositionLocalProvider(LocalUnfoldBodyOpen provides bodyOpen) {
            content()
        }
    }
}

/** [UnfoldDialog] with a title bar (title and close cap) and an unfolding, scrolling body. */
@Composable
fun UnfoldDialog(
    visible: Boolean,
    onDismissRequest: () -> Unit,
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit) {
    UnfoldDialog(visible, onDismissRequest, modifier, paneTitle = title) {
        MillenniumDialogHeader {
            MillenniumDialogTitle(text = title)
            MillenniumDialogClose(contentDescription = stringResource(Res.string.common_close_dialog))
        }
        UnfoldDialogBody(content = content)
    }
}

/** [MillenniumDialogBody] that unfolds open and folds shut with its [UnfoldDialog]. */
@Composable
fun ColumnScope.UnfoldDialogBody(
    modifier: Modifier = Modifier,
    scrollable: Boolean = true,
    contentSpacing: Dp? = null,
    content: @Composable ColumnScope.() -> Unit) {
    AnimatedVisibility(
        visible = LocalUnfoldBodyOpen.current,
        modifier = Modifier.weight(1f, fill = false),
        enter = expandVertically(tween(BODY_MS), expandFrom = Alignment.CenterVertically) +
            fadeIn(tween(BODY_MS)),
        exit = shrinkVertically(tween(BODY_MS), shrinkTowards = Alignment.CenterVertically) +
            fadeOut(tween(BODY_MS))) {
        Column { MillenniumDialogBody(modifier, scrollable, contentSpacing = contentSpacing, content = content) }
    }
}

/** [org.spotube.millennium.composables.MillenniumAlertDialog] with the unfold animation. */
@Composable
fun UnfoldAlertDialog(
    visible: Boolean,
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    icon: (@Composable () -> Unit)? = null,
    description: (@Composable () -> Unit)? = null,
    paneTitle: String = "Alert",
    showClose: Boolean = true,
    content: (@Composable ColumnScope.() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit) {
    UnfoldDialog(visible, onDismissRequest, modifier, paneTitle) {
        MillenniumDialogHeader {
            icon?.invoke()
            MillenniumDialogTitle(content = title)
            if (showClose) {
                MillenniumDialogClose(contentDescription = stringResource(Res.string.common_close_dialog))
            }
        }
        if (description != null || content != null) {
            UnfoldDialogBody {
                description?.let { MillenniumDialogDescription(content = it) }
                content?.invoke(this)
            }
        }
        MillenniumDialogFooter(content = actions)
    }
}

/**
 * Markdown in the app's text colour. The Material 3 renderer would otherwise draw in Material's dark on-background
 * colour, which can't be read on Millennium's dark dialogs.
 */
@Composable
fun AppMarkdown(content: String, modifier: Modifier = Modifier) {
    val text = MillenniumTheme.colors.text
    CompositionLocalProvider(LocalContentColor provides text) {
        Markdown(content = content, colors = markdownColor(text = text), modifier = modifier)
    }
}
