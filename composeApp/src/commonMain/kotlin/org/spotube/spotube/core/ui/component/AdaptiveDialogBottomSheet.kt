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


import org.spotube.millennium.composables.MillenniumDialog
import org.spotube.millennium.composables.MillenniumDialogBody
import org.spotube.millennium.composables.MillenniumDialogClose
import org.spotube.millennium.composables.MillenniumDialogFooter
import org.spotube.millennium.composables.MillenniumDialogHeader
import org.spotube.millennium.composables.MillenniumDialogTitle
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.millennium.composables.MillenniumModalBottomSheet
import org.spotube.millennium.composables.MillenniumSeparator
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import com.composeunstyled.SheetDetent
import com.composeunstyled.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.composeunstyled.currentWindowWidthBreakpoint
import org.spotube.millennium.adaptive.WindowBreakpoints
import androidx.compose.ui.unit.dp
import org.spotube.spotube.resources.iconsax.FluentDismiss
import org.spotube.spotube.resources.iconsax.Iconsax
import org.jetbrains.compose.resources.stringResource
import spotube.composeapp.generated.resources.*

@Composable
fun AdaptiveDialogBottomSheet(
    onDismiss: () -> Unit,
    title: @Composable (() -> Unit)? = null,
    // Plain-text title for the large-screen dialog's own titlebar; when set it replaces [title]
    // there so the titlebar isn't left empty above a duplicated in-body title.
    dialogTitle: String? = null,
    modifier: Modifier = Modifier,
    actions: @Composable (() -> Unit)? = null,
    content: @Composable () -> Unit) {
    val isLargeScreen = currentWindowWidthBreakpoint() isAtLeast WindowBreakpoints.Medium

    if (isLargeScreen) {
        var shown by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { shown = true }
        MillenniumDialog(
            visible = shown,
            onDismissRequest = onDismiss,
            modifier = Modifier.safeDrawingPadding().then(modifier),
            paneTitle = dialogTitle ?: "") {
            MillenniumDialogHeader {
                if (dialogTitle != null) {
                    MillenniumDialogTitle(text = dialogTitle, textStyle = AppTheme.typography.titleMedium)
                } else {
                    MillenniumDialogTitle { title?.invoke() }
                }
                MillenniumDialogClose(
                    contentDescription = stringResource(Res.string.common_close_dialog))
            }
            MillenniumDialogBody { content() }
            actions?.let { MillenniumDialogFooter(content = { it() }) }
        }
    } else {
        val sheetState = rememberModalBottomSheetState(
            initialDetent = SheetDetent.Hidden,
            detents = listOf(SheetDetent.Hidden, SheetDetent.FullyExpanded)
        )
        var hasExpanded by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            sheetState.targetDetent = SheetDetent.FullyExpanded
        }
        LaunchedEffect(sheetState.currentDetent) {
            if (sheetState.currentDetent != SheetDetent.Hidden) {
                hasExpanded = true
            } else if (hasExpanded) {
                onDismiss()
            }
        }
        MillenniumModalBottomSheet(
            state = sheetState,
            modifier = Modifier.statusBarsPadding()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime)),
                horizontalAlignment = Alignment.Start) {
                title?.let {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.weight(1f)) { it() }
                        MillenniumIconButton(
                            onClick = { sheetState.targetDetent = SheetDetent.Hidden },
                            style = MillenniumIconButtonStyle.Quiet) {
                            AppIcon(
                                Iconsax.FluentDismiss,
                                contentDescription = stringResource(Res.string.common_close_dialog))
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                }
                val dialogScrollState = rememberScrollState()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 560.dp)
                        .verticalScrollbar(dialogScrollState)
                        .verticalScroll(dialogScrollState)) {
                    content()
                }
                actions?.let {
                    Spacer(Modifier.height(8.dp))
                    MillenniumSeparator()
                    Spacer(Modifier.height(8.dp))
                    it()
                }
            }
        }
    }
}
