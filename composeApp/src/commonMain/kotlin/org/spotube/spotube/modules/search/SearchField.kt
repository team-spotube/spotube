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

package org.spotube.spotube.modules.search

import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.DpSize
import com.composeunstyled.Text
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.millennium.composables.MillenniumPulseLoader
import org.spotube.millennium.theme.MillenniumTheme
import org.spotube.millennium.theme.millenniumBevelBrush
import org.spotube.millennium.theme.millenniumSurface
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.DiscoverSlots
import org.spotube.spotube.resources.iconsax.FluentDismiss
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxSearch
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.search_clear_field
import spotube.composeapp.generated.resources.search_field_label
import spotube.composeapp.generated.resources.search_placeholder
import spotube.composeapp.generated.resources.search_searching

/**
 * Millennium's text field has no room for icons and no keyboard action, so this draws the same box from the same
 * theme and adds both.
 */
@Composable
internal fun SearchField(
    query: String,
    isSearching: Boolean,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val look = AppComponents.slot(DiscoverSlots.SearchField)[AppState.Default]
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val hovered by interaction.collectIsHoveredAsState()
    val colors = MillenniumTheme.colors
    val box =
        MillenniumTheme.textFieldTheme.states.let {
            if (focused) {
                it.focused
            } else if (hovered) {
                it.hovered
            } else {
                it.default
            }
        }
    val label = stringResource(Res.string.search_field_label)
    val focus = LocalFocusManager.current
    val requester = remember { FocusRequester() }

    val text = rememberTextFieldState(query)
    val report by rememberUpdatedState(onQueryChange)
    LaunchedEffect(text) { snapshotFlow { text.text.toString() }.collect { report(it) } }
    LaunchedEffect(query) {
        if (text.text.toString() != query) text.edit { replace(0, length, query) }
    }

    BasicTextField(
        state = text,
        modifier =
            modifier
                .fillMaxWidth()
                .focusRequester(requester)
                .hoverable(interaction)
                .semantics { contentDescription = label },
        interactionSource = interaction,
        lineLimits = TextFieldLineLimits.SingleLine,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        onKeyboardAction = {
            onSubmit()
            focus.clearFocus()
        },
        textStyle =
            box.textStyle.copy(color = box.foreground ?: box.textStyle.color.takeOrElse { colors.text }),
        cursorBrush = box.cursorBrush ?: SolidColor(box.cursorColor ?: colors.accent),
        decorator = { field ->
            Row(
                Modifier
                    .heightIn(min = look.height)
                    .millenniumSurface(
                        background = box.background ?: millenniumBevelBrush(colors, sunken = true),
                        shape = box.shape,
                        borderColor = box.borderColor ?: if (focused || hovered) colors.accent else colors.border,
                        borderWidth = box.borderWidth,
                        shadowElevation = box.shadowElevation,
                    ).padding(start = look.spacing),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(look.spacing),
            ) {
                Box(Modifier.size(look.iconSize), contentAlignment = Alignment.Center) {
                    if (isSearching) {
                        MillenniumPulseLoader(size = look.iconSize, contentDescription = stringResource(Res.string.search_searching))
                    } else {
                        AppIcon(Iconsax.IconsaxSearch, null, modifier = Modifier.size(look.iconSize), tint = look.iconTint)
                    }
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (text.text.isEmpty()) {
                        Text(
                            stringResource(Res.string.search_placeholder),
                            style =
                                box.placeholderStyle.copy(
                                    color =
                                        box.placeholderColor
                                            ?: box.placeholderStyle.color.takeOrElse { colors.muted },
                                ),
                            maxLines = 1,
                        )
                    }
                    field()
                }
                Box(Modifier.size(look.clearSize)) {
                    if (text.text.isNotEmpty()) {
                        MillenniumIconButton(
                            onClick = {
                                text.edit { replace(0, length, "") }
                                requester.requestFocus()
                            },
                            style = MillenniumIconButtonStyle.Quiet,
                            size = DpSize(look.clearSize, look.clearSize),
                        ) {
                            AppIcon(
                                Iconsax.FluentDismiss,
                                stringResource(Res.string.search_clear_field),
                                modifier = Modifier.size(look.clearIconSize),
                            )
                        }
                    }
                }
            }
        },
    )
}
