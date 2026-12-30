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

package org.spotube.spotube.modules.offlinebackup

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composeunstyled.Text
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel
import org.spotube.millennium.composables.MillenniumButton
import org.spotube.millennium.composables.MillenniumButtonStyle
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.millennium.composables.MillenniumTextField
import org.spotube.millennium.theme.MillenniumTheme
import org.spotube.millennium.theme.millenniumSurface
import org.spotube.spotube.core.ui.component.ApplicationMainBar
import org.spotube.spotube.core.ui.component.cards.MediaArtwork
import org.spotube.spotube.core.ui.component.cards.MediaEmptyState
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.core.ui.theming.appPanelBrush
import org.spotube.spotube.modules.shell.LocalAppShellBottomInset
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxDirectboxReceive
import org.spotube.spotube.resources.iconsax.IconsaxPlay
import org.spotube.spotube.resources.iconsax.IconsaxSearch
import org.spotube.spotube.resources.iconsax.IconsaxShuffle
import org.spotube.spotube.resources.iconsax.IconsaxTrash
import spotube.composeapp.generated.resources.*

@Composable
fun OfflineBackupScreen(
    modifier: Modifier = Modifier,
    viewModel: OfflineBackupViewModel = koinViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val inset = LocalAppShellBottomInset.current
    val filterState = rememberTextFieldState()

    LaunchedEffect(filterState.text) {
        viewModel.onSearchQueryChange(filterState.text.toString())
    }

    Column(modifier.fillMaxSize()) {
        ApplicationMainBar(
            backButton = false,
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AppIcon(
                        Iconsax.IconsaxDirectboxReceive,
                        null,
                        tint = AppTheme.colors.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        stringResource(Res.string.offline_backup_title),
                        style = AppTheme.typography.titleMedium,
                    )
                }
            },
            subtitle = {
                Text(
                    stringResource(Res.string.offline_backup_summary, state.totalCount, state.totalSizeMB),
                    style = AppTheme.typography.bodySmall,
                    color = AppTheme.colors.onSurfaceVariant,
                    modifier = Modifier.padding(start = 28.dp),
                )
            },
            actions = {
                if (state.totalCount > 0) {
                    MillenniumButton(
                        onClick = viewModel::clearAll,
                        style = MillenniumButtonStyle.Secondary,
                    ) {
                        Text(
                            stringResource(Res.string.offline_backup_clear),
                            style = AppTheme.typography.labelMedium,
                        )
                    }
                }
            },
        )

        Box(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(Modifier.widthIn(max = 960.dp).fillMaxSize()) {
                if (state.totalCount > 0) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MillenniumButton(
                            onClick = { viewModel.playAll(shuffle = false) },
                            style = MillenniumButtonStyle.Primary,
                            modifier = Modifier.weight(1f),
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                AppIcon(Iconsax.IconsaxPlay, null, modifier = Modifier.size(16.dp))
                                Text(stringResource(Res.string.offline_backup_play_all))
                            }
                        }
                        MillenniumButton(
                            onClick = { viewModel.playAll(shuffle = true) },
                            style = MillenniumButtonStyle.Secondary,
                            modifier = Modifier.weight(1f),
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                AppIcon(Iconsax.IconsaxShuffle, null, modifier = Modifier.size(16.dp))
                                Text(stringResource(Res.string.offline_backup_shuffle))
                            }
                        }
                    }

                    MillenniumTextField(
                        state = filterState,
                        label = "",
                        placeholder = stringResource(Res.string.nav_search),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    )
                }

                if (state.items.isEmpty()) {
                    MediaEmptyState(
                        Iconsax.IconsaxDirectboxReceive,
                        stringResource(Res.string.offline_backup_empty),
                        Modifier.padding(bottom = inset),
                    )
                } else {
                    LazyColumn(
                        Modifier.weight(1f).fillMaxWidth(),
                        contentPadding = PaddingValues(top = 4.dp, bottom = inset + 16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(state.items, key = { it.trackId }) { item ->
                            OfflineBackupRow(
                                item = item,
                                onPlay = { viewModel.playFromItem(item) },
                                onRemove = { viewModel.remove(item.trackId) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OfflineBackupRow(
    item: OfflineBackupItemUiState,
    onPlay: () -> Unit,
    onRemove: () -> Unit,
) {
    val colors = MillenniumTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .millenniumSurface(
                background = appPanelBrush(),
                shape = RoundedCornerShape(8.dp),
                borderColor = colors.border,
                borderWidth = 1.dp,
                innerGlowColor = colors.highlight.copy(alpha = 0.2f),
            ).clickable(onClick = onPlay)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        MediaArtwork(item.artworkUrl, item.title, Modifier.size(52.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                item.title,
                style = AppTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                item.artists,
                style = AppTheme.typography.bodySmall,
                color = AppTheme.colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "${item.sizeMB} MB",
                style = AppTheme.typography.labelSmall,
                color = AppTheme.colors.primary,
                maxLines = 1,
            )
        }
        MillenniumIconButton(
            onClick = onRemove,
            modifier = Modifier.size(40.dp),
            style = MillenniumIconButtonStyle.Secondary,
        ) {
            AppIcon(Iconsax.IconsaxTrash, stringResource(Res.string.offline_backup_clear))
        }
    }
}
