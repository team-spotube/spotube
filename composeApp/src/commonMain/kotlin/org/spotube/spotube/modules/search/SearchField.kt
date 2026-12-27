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

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.composables.MillenniumAutocomplete
import org.spotube.millennium.composables.MillenniumListTile
import org.spotube.millennium.composables.MillenniumText
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxTrash
import org.spotube.spotube.resources.iconsax.InconsaxClock
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.search_clear_history
import spotube.composeapp.generated.resources.search_placeholder

/**
 * Search's field, with matching recent searches dropping down from it.
 *
 * [query] comes back a little after it was typed, so it only replaces the text when [queryRevision] says that
 * something else than typing changed it. Otherwise fast typing would lose letters.
 */
@Composable
internal fun SearchField(
    query: String,
    queryRevision: Int,
    suggestions: List<String>,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onSuggestionClick: (String) -> Unit,
    onClearHistory: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val focus = LocalFocusManager.current
    val text = rememberTextFieldState(query)
    val report by rememberUpdatedState(onQueryChange)
    LaunchedEffect(text) { snapshotFlow { text.text.toString() }.collect { report(it) } }
    var shownRevision by remember { mutableIntStateOf(queryRevision) }
    LaunchedEffect(queryRevision) {
        if (queryRevision == shownRevision) return@LaunchedEffect
        shownRevision = queryRevision
        if (text.text.toString() != query) text.setTextAndPlaceCursorAtEnd(query)
    }
    // Enter picks the first suggestion even when none was chosen; it should search for what was typed.
    var isChoosing by remember { mutableStateOf(false) }

    MillenniumAutocomplete(
        state = text,
        suggestions = suggestions,
        onSuggestionSelected = {
            onSuggestionClick(it)
            focus.clearFocus()
        },
        suggestionLabel = { it },
        leadingContent = {
            AppIcon(
                imageVector = Iconsax.InconsaxClock,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = AppTheme.colors.onSurfaceVariant,
            )
        },
        placeholder = stringResource(Res.string.search_placeholder),
        modifier =
            modifier.fillMaxWidth().onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val isEnter = event.key == Key.Enter || event.key == Key.NumPadEnter
                if (isEnter && !isChoosing) {
                    onSubmit()
                    focus.clearFocus()
                    return@onPreviewKeyEvent true
                }
                isChoosing = event.key == Key.DirectionDown || event.key == Key.DirectionUp
                false
            },
        menuHeader = if (suggestions.isEmpty()) null else ({ ClearHistoryRow(onClearHistory) }),
    )
}

@Composable
private fun ClearHistoryRow(onClick: () -> Unit) {
    val focus = LocalFocusManager.current
    MillenniumListTile(
        title = {
            MillenniumText(
                text = stringResource(Res.string.search_clear_history),
                color = AppTheme.colors.error,
                style = AppTheme.typography.bodyMedium,
            )
        },
        leading = {
            AppIcon(
                imageVector = Iconsax.IconsaxTrash,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = AppTheme.colors.error,
            )
        },
        onClick = {
            onClick()
            focus.clearFocus()
        },
        minimumHeight = 36.dp,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
        leadingSpacing = 8.dp,
        shape = AppTheme.shapes.small,
    )
}
