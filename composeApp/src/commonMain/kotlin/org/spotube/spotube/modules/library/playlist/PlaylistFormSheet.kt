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

package org.spotube.spotube.modules.library.playlist

import org.spotube.spotube.core.ui.component.AdaptiveDialogBottomSheet
import androidx.compose.foundation.clickable
import org.spotube.millennium.composables.MillenniumButton
import org.spotube.millennium.composables.MillenniumButtonStyle
import org.spotube.millennium.composables.MillenniumDialog
import org.spotube.millennium.composables.MillenniumModalBottomSheet
import org.spotube.millennium.composables.MillenniumSegmentedButton
import org.spotube.millennium.composables.MillenniumSegmentedButtonDefaults
import org.spotube.millennium.composables.MillenniumSegmentedButtonRow
import org.spotube.millennium.composables.MillenniumSwitch
import org.spotube.millennium.composables.MillenniumTextField
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape

import org.spotube.spotube.core.ui.theming.AppTheme
import com.composeunstyled.SheetDetent
import com.composeunstyled.Text
import com.composeunstyled.rememberModalBottomSheetState
import com.composeunstyled.currentWindowWidthBreakpoint
import org.spotube.millennium.adaptive.WindowBreakpoints
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.github.vinceglb.filekit.dialogs.FileKitType
import io.github.vinceglb.filekit.dialogs.compose.rememberFilePickerLauncher
import io.github.vinceglb.filekit.PlatformFile
import kotlinx.coroutines.flow.drop
import org.jetbrains.compose.resources.stringResource
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.library_playlist_form_change_image
import spotube.composeapp.generated.resources.library_playlist_form_collaborative
import spotube.composeapp.generated.resources.library_playlist_form_collaborative_description
import spotube.composeapp.generated.resources.library_playlist_form_cover_content_description
import spotube.composeapp.generated.resources.library_playlist_form_cover_image
import spotube.composeapp.generated.resources.library_playlist_form_create
import spotube.composeapp.generated.resources.library_playlist_form_create_title
import spotube.composeapp.generated.resources.library_playlist_form_description_label
import spotube.composeapp.generated.resources.library_playlist_form_description_placeholder
import spotube.composeapp.generated.resources.library_playlist_form_edit_title
import spotube.composeapp.generated.resources.library_playlist_form_name_label
import spotube.composeapp.generated.resources.library_playlist_form_name_placeholder
import spotube.composeapp.generated.resources.library_playlist_form_no_image
import spotube.composeapp.generated.resources.library_playlist_form_pick_image
import spotube.composeapp.generated.resources.library_playlist_form_public
import spotube.composeapp.generated.resources.library_playlist_form_public_description
import spotube.composeapp.generated.resources.library_playlist_form_source_label
import spotube.composeapp.generated.resources.library_playlist_form_source_local
import spotube.composeapp.generated.resources.library_playlist_form_source_local_description
import spotube.composeapp.generated.resources.library_playlist_form_source_online
import spotube.composeapp.generated.resources.library_playlist_form_source_online_description
import spotube.composeapp.generated.resources.common_cancel
import spotube.composeapp.generated.resources.common_save

data class PlaylistFormData(
    val name: String = "",
    val description: String = "",
    /**
     * `null` while editing a playlist whose plugin doesn't report the visibility: the update then
     * leaves it untouched instead of guessing a value.
     */
    val isPublic: Boolean? = null,
    /** Like [isPublic], but for the "others can add tracks" flag. */
    val isCollaborating: Boolean? = null,
    val imageBase64: String = "",
    val imagePreviewUrl: String? = null,
    val source: PlaylistFormSource = PlaylistFormSource.Online
)

@Composable
fun PlaylistFormSheet(
    visible: Boolean,
    formState: PlaylistFormUiState,
    onDismiss: () -> Unit,
    onSubmit: (PlaylistFormData) -> Unit,
    onImagePicked: (PlatformFile) -> Unit,
    modifier: Modifier = Modifier,
    initialData: PlaylistFormData? = null,
    isEditing: Boolean = false,
    showSourceChoice: Boolean = false,
    defaultSource: PlaylistFormSource = PlaylistFormSource.Online
) {
    if (!visible) return

    val isLargeScreen = currentWindowWidthBreakpoint() isAtLeast WindowBreakpoints.Medium

    var name by remember(initialData) { mutableStateOf(initialData?.name ?: "") }
    var description by remember(initialData) { mutableStateOf(initialData?.description ?: "") }
    var isPublic by remember(initialData) { mutableStateOf(initialData?.isPublic ?: true) }
    var isPublicChanged by remember(initialData) { mutableStateOf(false) }
    var isCollaborating by remember(initialData) {
        mutableStateOf(
            initialData?.isCollaborating ?: false
        )
    }
    var isCollaboratingChanged by remember(initialData) { mutableStateOf(false) }
    // Transient form state, like isPublic: the create sheet defaults to the caller's suggestion
    // and the edit sheet keeps whatever the edited playlist is.
    var source by remember(initialData) {
        mutableStateOf(initialData?.source ?: defaultSource)
    }
    val imageBase64 = formState.pickedImageBase64 ?: initialData?.imageBase64.orEmpty()
    val imagePreviewUrl = if (formState.pickedImageBase64 != null) null else initialData?.imagePreviewUrl

    val nameState = rememberTextFieldState(initialData?.name ?: "")
    val descriptionState = rememberTextFieldState(initialData?.description ?: "")

    LaunchedEffect(nameState) {
        snapshotFlow { nameState.text.toString() }
            .drop(1)
            .collect { name = it }
    }
    LaunchedEffect(descriptionState) {
        snapshotFlow { descriptionState.text.toString() }
            .drop(1)
            .collect { description = it }
    }

    val imagePicker = rememberFilePickerLauncher(
        type = FileKitType.Image
    ) { file ->
        if (file != null) onImagePicked(file)
    }

    val currentData = PlaylistFormData(
        name = name,
        description = description,
        isPublic = submittedPlaylistFlag(
            initialValue = initialData?.isPublic,
            switchValue = isPublic,
            changed = isPublicChanged,
            editing = initialData != null),
        isCollaborating = submittedPlaylistFlag(
            initialValue = initialData?.isCollaborating,
            switchValue = isCollaborating,
            changed = isCollaboratingChanged,
            editing = initialData != null),
        imageBase64 = imageBase64,
        imagePreviewUrl = imagePreviewUrl,
        source = source
    )

    val handleImagePick = { imagePicker.launch() }

    val formTitle = stringResource(
        if (isEditing) Res.string.library_playlist_form_edit_title else Res.string.library_playlist_form_create_title)
    AdaptiveDialogBottomSheet(
        onDismiss = onDismiss,
        modifier = modifier,
        dialogTitle = formTitle,
        title = { Text(formTitle, style = AppTheme.typography.headlineSmall) },
        actions = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                MillenniumButton(
                    onClick = onDismiss,
                    enabled = !formState.isSubmitting,
                    style = MillenniumButtonStyle.Secondary) {
                    Text(stringResource(Res.string.common_cancel))
                }
                MillenniumButton(
                    onClick = { onSubmit(currentData) },
                    enabled = name.isNotBlank() && !formState.isProcessingImage,
                    loading = formState.isSubmitting) {
                    Text(stringResource(if (isEditing) Res.string.common_save else Res.string.library_playlist_form_create))
                }
            }
        }) {
        PlaylistFormFields(
            nameState = nameState,
            descriptionState = descriptionState,
            isPublic = isPublic,
            onIsPublicChange = {
                isPublic = it
                isPublicChanged = true
            },
            isCollaborating = isCollaborating,
            onIsCollaboratingChange = {
                isCollaborating = it
                isCollaboratingChanged = true
            },
            imageBase64 = imageBase64,
            imagePreviewUrl = imagePreviewUrl,
            isProcessingImage = formState.isProcessingImage,
            isImagePickEnabled = !formState.isSubmitting,
            onPickImage = handleImagePick,
            showSourceChoice = showSourceChoice,
            source = source,
            onSourceChange = { source = it })
    }
}

@Composable
private fun PlaylistFormFields(
    nameState: TextFieldState,
    descriptionState: TextFieldState,
    isPublic: Boolean,
    onIsPublicChange: (Boolean) -> Unit,
    isCollaborating: Boolean,
    onIsCollaboratingChange: (Boolean) -> Unit,
    imageBase64: String,
    imagePreviewUrl: String?,
    isProcessingImage: Boolean,
    isImagePickEnabled: Boolean,
    onPickImage: () -> Unit,
    showSourceChoice: Boolean = false,
    source: PlaylistFormSource = PlaylistFormSource.Online,
    onSourceChange: (PlaylistFormSource) -> Unit = {}
) {
    // AdaptiveDialogBottomSheet already scrolls its content; a second scroll here nests
    // scrollables and crashes with infinite height constraints.
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (showSourceChoice) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    stringResource(Res.string.library_playlist_form_source_label),
                    style = AppTheme.typography.bodyLarge
                )
                MillenniumSegmentedButtonRow {
                    PlaylistFormSource.entries.forEachIndexed { index, option ->
                        MillenniumSegmentedButton(
                            selected = source == option,
                            onClick = { onSourceChange(option) },
                            shape = MillenniumSegmentedButtonDefaults.itemShape(
                                index, PlaylistFormSource.entries.size)
                        ) {
                            Text(
                                stringResource(
                                    when (option) {
                                        PlaylistFormSource.Online -> Res.string.library_playlist_form_source_online
                                        PlaylistFormSource.Local -> Res.string.library_playlist_form_source_local
                                    }
                                )
                            )
                        }
                    }
                }
                Text(
                    stringResource(
                        when (source) {
                            PlaylistFormSource.Online -> Res.string.library_playlist_form_source_online_description
                            PlaylistFormSource.Local -> Res.string.library_playlist_form_source_local_description
                        }
                    ),
                    style = AppTheme.typography.bodySmall,
                    color = AppTheme.colors.onSurfaceVariant
                )
            }
        }

        MillenniumTextField(
            state = nameState,
            label = stringResource(Res.string.library_playlist_form_name_label),
            modifier = Modifier.fillMaxWidth(),
            placeholder = stringResource(Res.string.library_playlist_form_name_placeholder)
        )

        MillenniumTextField(
            state = descriptionState,
            label = stringResource(Res.string.library_playlist_form_description_label),
            modifier = Modifier.fillMaxWidth(),
            placeholder = stringResource(Res.string.library_playlist_form_description_placeholder)
        )

        // Public/collaborative are online-only concepts; a device-local playlist has no account behind it.
        if (source == PlaylistFormSource.Online) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onIsPublicChange(!isPublic) }
                    .padding(horizontal = 4.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(Res.string.library_playlist_form_public), style = AppTheme.typography.bodyLarge)
                    Text(
                        stringResource(Res.string.library_playlist_form_public_description),
                        style = AppTheme.typography.bodySmall,
                        color = AppTheme.colors.onSurfaceVariant
                    )
                }
                MillenniumSwitch(checked = isPublic, onCheckedChange = onIsPublicChange)
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onIsCollaboratingChange(!isCollaborating) }
                    .padding(horizontal = 4.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(Res.string.library_playlist_form_collaborative), style = AppTheme.typography.bodyLarge)
                    Text(
                        stringResource(Res.string.library_playlist_form_collaborative_description),
                        style = AppTheme.typography.bodySmall,
                        color = AppTheme.colors.onSurfaceVariant
                    )
                }
                MillenniumSwitch(checked = isCollaborating, onCheckedChange = onIsCollaboratingChange)
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(stringResource(Res.string.library_playlist_form_cover_image), style = AppTheme.typography.bodyLarge)
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    when {
                        imagePreviewUrl != null -> AsyncImage(
                            model = imagePreviewUrl,
                            contentDescription = stringResource(Res.string.library_playlist_form_cover_content_description),
                            modifier = Modifier.size(64.dp),
                            contentScale = ContentScale.Crop
                        )

                        imageBase64.isNotBlank() -> {
                            Text(
                                "✓",
                                style = AppTheme.typography.titleMedium,
                                color = AppTheme.colors.primary
                            )
                        }

                        else -> {
                            Text(
                                stringResource(Res.string.library_playlist_form_no_image),
                                style = AppTheme.typography.labelSmall,
                                color = AppTheme.colors.onSurfaceVariant
                            )
                        }
                    }
                }
                MillenniumButton(
                    onClick = onPickImage,
                    enabled = isImagePickEnabled,
                    loading = isProcessingImage) {
                    Text(stringResource(if (imageBase64.isNotBlank() || imagePreviewUrl != null) Res.string.library_playlist_form_change_image else Res.string.library_playlist_form_pick_image))
                }
            }
        }
    }
}
