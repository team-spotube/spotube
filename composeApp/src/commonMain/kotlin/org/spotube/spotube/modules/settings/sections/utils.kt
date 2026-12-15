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

package org.spotube.spotube.modules.settings.sections


import org.spotube.spotube.core.ui.theming.appPanelBrush
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.millennium.composables.MillenniumSeparator
import org.spotube.millennium.theme.MillenniumTheme
import org.spotube.millennium.theme.millenniumSurface
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape

import org.spotube.spotube.core.ui.theming.AppTheme

import com.composeunstyled.Text
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.Alignment
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.spotube.plugin_interfaces.plugin_apis.audio.AudioFormat
import org.spotube.plugin_interfaces.plugin_apis.audio.AudioQuality
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.settings_audio_format_label
import spotube.composeapp.generated.resources.settings_audio_quality_lossless
import spotube.composeapp.generated.resources.settings_audio_quality_lossy
import spotube.composeapp.generated.resources.settings_download_format_m4a
import spotube.composeapp.generated.resources.settings_download_format_m4a_info
import spotube.composeapp.generated.resources.settings_download_format_webm_info
import spotube.composeapp.generated.resources.settings_download_format_webm

private val standardLossyQualities = listOf(
    AudioQuality.Lossy(bitrate = 44_000),
    AudioQuality.Lossy(bitrate = 96_000),
    AudioQuality.Lossy(bitrate = 128_000),
    AudioQuality.Lossy(bitrate = 256_000))

internal val streamingFormatPresets = listOf(
    AudioFormat(
        codec = "opus",
        container = "webm",
        qualities = standardLossyQualities),
    AudioFormat(
        codec = "aac",
        container = "mp4",
        qualities = standardLossyQualities),
    AudioFormat(
        codec = "vorbis",
        container = "ogg",
        qualities = standardLossyQualities)
)

// Downloads are the stream as the source serves it, never converted: YouTube only has AAC in MP4 (.m4a) and
// Opus in WebM (.webm). MP3 and FLAC used to be offered here but could never be produced, so they're gone.
internal val downloadFormatPresets = listOf(
    AudioFormat(
        codec = "aac",
        container = "mp4",
        qualities = standardLossyQualities),
    AudioFormat(
        codec = "opus",
        container = "webm",
        qualities = standardLossyQualities))

/** The download preset this format stands for; a saved MP3/FLAC (no longer offered) becomes AAC (.m4a). */
internal fun AudioFormat.normalizedForDownload(): AudioFormat =
    downloadFormatPresets.firstOrNull {
        it.codec.equals(codec, ignoreCase = true) && it.container.equals(container, ignoreCase = true)
    } ?: downloadFormatPresets.first()

internal fun LazyListScope.settingsSectionHeader(title: StringResource) {
    item {
        Text(
            text = stringResource(title),
            style = AppTheme.typography.labelMedium,
            color = Color.Gray,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
        )
    }
}

/**
 * The small grey label above a group of cards, in a plain column (the lazy-list [settingsSectionHeader] twin), with
 * optional [trailing] actions on the right. Same 16dp inset as every other settings header.
 */
@Composable
internal fun SettingsSectionLabel(title: StringResource, modifier: Modifier = Modifier, trailing: (@Composable RowScope.() -> Unit)? = null) {
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 40.dp).padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(title),
            style = AppTheme.typography.labelMedium,
            color = Color.Gray,
            modifier = Modifier.weight(1f),
        )
        trailing?.invoke(this)
    }
}

/**
 * A page-level title for a settings destination (used by the large-screen sidebar
 * layout, where each section is its own page rather than one entry in a long list).
 */
@Composable
internal fun SettingsPageTitle(title: StringResource) {
    Text(
        text = stringResource(title),
        style = AppTheme.typography.headlineSmall,
        fontWeight = FontWeight.SemiBold,
        color = AppTheme.colors.onSurface,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
    )
}

@Composable
internal fun SettingsItemIcon(
    imageVector: ImageVector,
    contentDescription: String,
    tint: Color = AppTheme.colors.primary) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(tint.copy(alpha = 0.12f))) {
        Box(modifier = Modifier.padding(8.dp)) {
            AppIcon(
                imageVector = imageVector,
                contentDescription = contentDescription,
                tint = tint)
        }
    }
}

internal fun availableAudioFormats(current: AudioFormat, presets: List<AudioFormat>): List<AudioFormat> {
    val options = mutableListOf(current)
    presets.forEach { preset ->
        val alreadyIncluded = options.any {
            it.codec.equals(preset.codec, ignoreCase = true) &&
                it.container.equals(preset.container, ignoreCase = true)
        }
        if (!alreadyIncluded) {
            options += preset
        }
    }
    return options
}

internal fun availableAudioQualities(format: AudioFormat, current: AudioQuality): List<AudioQuality> {
    val options = format.qualities.toMutableList()
    if (options.none { it == current }) {
        options += current
    }
    return options
}

/** Plain-words label of a download format: the file type the user ends up with, then the codec. */
@Composable
internal fun AudioFormat.downloadDisplayLabel(): String = stringResource(
    if (container.equals("webm", ignoreCase = true)) Res.string.settings_download_format_webm
    else Res.string.settings_download_format_m4a)

/** One or two sentences on what picking this download format means, shown in the chooser. */
@Composable
internal fun AudioFormat.downloadDescription(): String = stringResource(
    if (container.equals("webm", ignoreCase = true)) Res.string.settings_download_format_webm_info
    else Res.string.settings_download_format_m4a_info)

@Composable
internal fun AudioFormat.displayLabel(): String {
    return stringResource(Res.string.settings_audio_format_label, codec.uppercase(), container.uppercase())
}

internal fun AudioFormat.preferredQuality(): AudioQuality {
    return qualities.lastOrNull() ?: AudioQuality.Lossy(bitrate = 256_000)
}

internal fun AudioFormat.resolveQuality(preferred: AudioQuality): AudioQuality {
    return qualities.firstOrNull { it == preferred } ?: preferredQuality()
}

@Composable
internal fun AudioQuality.displayLabel(): String {
    return when (this) {
        is AudioQuality.Lossy -> stringResource(Res.string.settings_audio_quality_lossy, bitrate / 1000)
        is AudioQuality.Lossless -> {
            val sampleRateLabel = if (sampleRate % 1000 == 0) {
                "${sampleRate / 1000}"
            } else {
                "${sampleRate / 1000.0}"
            }
            stringResource(Res.string.settings_audio_quality_lossless, sampleRateLabel, channels)
        }
    }
}

internal fun normalizePath(path: String): String {
    return path.trim().trimEnd('/', '\\')
}

internal fun LazyListScope.settingsSectionCard(
    items: List<@Composable () -> Unit>) {
    item {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp)
                .millenniumSurface(
                    background = appPanelBrush(),
                    shape = AppTheme.shapes.medium,
                    borderColor = MillenniumTheme.colors.border,
                    borderWidth = 1.dp,
                    shadowElevation = 6.dp)
                .padding(top = 4.dp, bottom = 4.dp)
        ) {
            items.forEachIndexed { index, content ->
                if (index > 0) {
                    MillenniumSeparator()
                }
                content()
            }
        }
    }
}

