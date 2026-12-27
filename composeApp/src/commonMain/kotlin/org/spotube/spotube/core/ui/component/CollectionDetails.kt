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

import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.composeunstyled.Text
import com.composeunstyled.currentWindowWidthBreakpoint
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.adaptive.WindowBreakpoints
import org.spotube.millennium.composables.MillenniumButton
import org.spotube.millennium.composables.MillenniumButtonStyle
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.plugin_interfaces.plugin_apis.metadata.artist.MetadataArtist
import org.spotube.spotube.core.ui.misc.TextWithShimmer
import org.spotube.spotube.core.ui.misc.shimmerApply
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.engine.AppComponents
import org.spotube.spotube.core.ui.theming.engine.AppState
import org.spotube.spotube.core.ui.theming.engine.CollectionsSlots
import org.spotube.spotube.core.ui.theming.engine.ContentSlots
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.Iconsax3DotsMore
import org.spotube.spotube.resources.iconsax.IconsaxAddSquare
import org.spotube.spotube.resources.iconsax.IconsaxEdit
import org.spotube.spotube.resources.iconsax.IconsaxHeart
import org.spotube.spotube.resources.iconsax.IconsaxHeart2
import org.spotube.spotube.resources.iconsax.IconsaxPause
import org.spotube.spotube.resources.iconsax.IconsaxPlay
import org.spotube.spotube.resources.iconsax.IconsaxShuffle
import org.spotube.spotube.resources.iconsax.User
import spotube.composeapp.generated.resources.*

private const val MILLIS_PER_MINUTE = 60_000L

/** The year of a plugin's release date ("2023", "2023-05-01"), or null when it doesn't start with one. */
internal fun releaseYear(releaseDate: String?): String? = releaseDate?.take(4)?.takeIf { year -> year.length == 4 && year.all { it.isDigit() } && year != "0000" }

/** "2023 · 12 songs · 48 min", leaving out whatever isn't known. */
@Composable
internal fun collectionMeta(
    year: String?,
    songCount: Int?,
    durationMs: Long?,
): List<String> =
    buildList {
        year?.takeIf { it.isNotBlank() }?.let { add(it) }
        songCount?.takeIf { it > 0 }?.let { add(pluralStringResource(Res.plurals.collection_song_count, it, it)) }
        durationMs?.takeIf { it >= MILLIS_PER_MINUTE }?.let { total ->
            val minutes = (total / MILLIS_PER_MINUTE).toInt()
            add(
                if (minutes >= 60) {
                    stringResource(Res.string.collection_length_hours, minutes / 60, minutes % 60)
                } else {
                    stringResource(Res.string.collection_length_minutes, minutes)
                },
            )
        }
    }

/**
 * The top of a collection page: large artwork, what it is, who made it, and one Play button with quiet
 * actions beside it. It has no box of its own; [collectionBackdrop] colours the page behind it.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun CollectionDetails(
    modifier: Modifier = Modifier,
    title: String,
    description: String,
    imageURL: String,
    imageResource: DrawableResource? = null,
    ownerName: String,
    ownerImageURL: String?,
    /** Null shows the owner's name without making it a link. */
    onOwnerClick: (() -> Unit)?,
    onPlay: () -> Unit,
    onShufflePlay: (() -> Unit)? = null,
    onAddToQueue: (() -> Unit)? = null,
    isPlaying: Boolean = false,
    /** Guest in a jam session: play/shuffle are replaced by Add to Jam. */
    isJamGuest: Boolean = false,
    onAddToJam: (() -> Unit)? = null,
    isFollowing: Boolean = false,
    isFollowLoading: Boolean = false,
    isPlayLoading: Boolean = false,
    isShuffleLoading: Boolean = false,
    isAddToQueueLoading: Boolean = false,
    onFollowClick: () -> Unit = { },
    showFollowButton: Boolean = true,
    onEdit: (() -> Unit)? = null,
    sharedElementKey: String? = null,
    /** Coil model for on-device artwork; an embedded ByteArray takes priority over [imageURL]. */
    imageModel: Any? = null,
    showOwner: Boolean = true,
    extraActions: (@Composable () -> Unit)? = null,
    artworkShape: Shape? = null,
    placeholderIcon: ImageVector? = null,
    /** "Album", "Playlist"... above the title. */
    typeLabel: String? = null,
    meta: List<String> = emptyList(),
    /** Shown as links in place of the owner. */
    artists: List<MetadataArtist.Basic> = emptyList(),
    onArtistClick: (MetadataArtist.Basic) -> Unit = {},
    /** The player is on this collection, playing or paused. */
    isCurrent: Boolean = isPlaying,
    menuItems: List<AdaptiveMenuItem> = emptyList(),
    followLabel: String? = null,
    unfollowLabel: String? = null,
) {
    val compact = currentWindowWidthBreakpoint() isBelow WindowBreakpoints.Medium
    val look = AppComponents.slot(ContentSlots.CollectionHeader)[AppState.Default]
    val page = AppComponents.slot(CollectionsSlots.PageHeader)[AppState.Default]
    val shape = artworkShape ?: look.artworkShape

    val addToQueueLabel = stringResource(Res.string.player_add_to_queue_content_description)
    val editLabel = stringResource(Res.string.collection_details_edit_playlist)
    val overflow =
        buildList {
            if (onAddToQueue != null && !isJamGuest) {
                add(
                    AdaptiveMenuItem(
                        icon = Iconsax.IconsaxAddSquare,
                        label = addToQueueLabel,
                        enabled = !isAddToQueueLoading,
                        onClick = onAddToQueue,
                    ),
                )
            }
            if (onEdit != null) add(AdaptiveMenuItem(icon = Iconsax.IconsaxEdit, label = editLabel, onClick = onEdit))
            addAll(menuItems)
        }

    val artwork: @Composable () -> Unit = {
        val size = if (compact) look.compactArtworkSize else look.artworkSize
        Box(
            modifier =
                Modifier
                    .size(size)
                    .shadow(page.artworkElevation, shape, clip = false)
                    .clip(shape)
                    .sharedElementOrNone(
                        key = sharedElementKey,
                        sharedTransitionScope = LocalSharedTransitionScope.current,
                        animatedVisibilityScope = LocalAnimatedVisibilityScope.current,
                    ).background(look.ownerPlaceholderBackground)
                    .shimmerApply(),
            contentAlignment = Alignment.Center,
        ) {
            when {
                imageModel != null || imageURL.isNotBlank() -> {
                    AsyncImage(
                        model = imageModel ?: imageURL,
                        contentDescription = title,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                }

                imageResource != null -> {
                    androidx.compose.foundation.Image(
                        painter = painterResource(imageResource),
                        contentDescription = title,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                }

                placeholderIcon != null -> {
                    AppIcon(
                        imageVector = placeholderIcon,
                        contentDescription = null,
                        modifier = Modifier.size(size / 4),
                        tint = look.placeholderStyle.color,
                    )
                }

                else -> {
                    Text(
                        text = title.take(1).ifBlank { "?" }.uppercase(),
                        style = look.placeholderStyle,
                    )
                }
            }
        }
    }

    val info: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(if (compact) look.compactInfoSpacing else look.infoSpacing)) {
            if (typeLabel != null || isCurrent) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(look.ownerSpacing),
                ) {
                    typeLabel?.let { TextWithShimmer(text = it, style = page.typeStyle) }
                    if (isCurrent) PlayingIndicator(isPlaying)
                }
            }
            TextWithShimmer(
                text = title,
                style = if (compact) look.compactTitleStyle else look.titleStyle,
                maxLines = page.titleMaxLines,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            if (description.isNotBlank() && page.descriptionMaxLines > 0) {
                TextWithShimmer(
                    text = description,
                    style = if (compact) look.compactDescriptionStyle else look.descriptionStyle,
                    maxLines = page.descriptionMaxLines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            CollectionByline(
                ownerName = ownerName.takeIf { showOwner && artists.isEmpty() }.orEmpty(),
                ownerImageURL = ownerImageURL,
                onOwnerClick = onOwnerClick,
                artists = artists,
                onArtistClick = onArtistClick,
                meta = meta,
            )
        }
    }

    val playLabel =
        stringResource(if (isPlaying) Res.string.player_pause_content_description else Res.string.player_play_content_description)

    val quietActions: @Composable () -> Unit = {
        if (onShufflePlay != null && !isJamGuest) {
            HeaderAction(
                icon = Iconsax.IconsaxShuffle,
                description = stringResource(Res.string.collection_details_shuffle_play),
                loading = isShuffleLoading,
                onClick = onShufflePlay,
            )
        }
        if (showFollowButton) {
            HeaderAction(
                icon = if (isFollowing) Iconsax.IconsaxHeart2 else Iconsax.IconsaxHeart,
                description =
                    if (isFollowing) {
                        unfollowLabel ?: stringResource(Res.string.collection_unsave)
                    } else {
                        followLabel ?: stringResource(Res.string.collection_save)
                    },
                loading = isFollowLoading,
                active = isFollowing,
                onClick = onFollowClick,
            )
        }
        extraActions?.invoke()
        if (overflow.isNotEmpty()) {
            AdaptiveDropdownBottomSheet(
                items = overflow,
                trigger = { open ->
                    HeaderAction(
                        icon = Iconsax.Iconsax3DotsMore,
                        description = stringResource(Res.string.collection_more_options),
                        loading = isAddToQueueLoading,
                        onClick = open,
                    )
                },
            )
        }
    }

    Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        if (compact) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(page.compactPadding),
                verticalArrangement = Arrangement.spacedBy(page.contentSpacing),
            ) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { artwork() }
                Box(Modifier.fillMaxWidth()) { info() }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(page.actionSpacing),
                ) {
                    quietActions()
                    Spacer(Modifier.weight(1f))
                    when {
                        isJamGuest -> {
                            onAddToJam?.let { AddToJamButton(it) }
                        }

                        else -> {
                            MillenniumIconButton(
                                onClick = onPlay,
                                loading = isPlayLoading,
                                style = MillenniumIconButtonStyle.Primary,
                                size = DpSize(page.compactPlaySize, page.compactPlaySize),
                                iconSize = page.actionIconSize,
                            ) {
                                AppIcon(
                                    imageVector = if (isPlaying) Iconsax.IconsaxPause else Iconsax.IconsaxPlay,
                                    contentDescription = playLabel,
                                    modifier = Modifier.size(page.actionIconSize),
                                )
                            }
                        }
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier.widthIn(max = page.maxWidth).fillMaxWidth().padding(page.padding),
                horizontalArrangement = Arrangement.spacedBy(look.spacing + page.contentSpacing / 2),
                verticalAlignment = Alignment.Bottom,
            ) {
                artwork()
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(page.contentSpacing),
                ) {
                    info()
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(page.actionSpacing),
                        verticalArrangement = Arrangement.spacedBy(page.actionSpacing),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (isJamGuest) {
                            onAddToJam?.let { AddToJamButton(it) }
                        } else {
                            MillenniumButton(
                                onClick = onPlay,
                                loading = isPlayLoading,
                                modifier = Modifier.padding(end = look.buttonSpacing).heightIn(min = page.playHeight),
                            ) {
                                AppIcon(
                                    imageVector = if (isPlaying) Iconsax.IconsaxPause else Iconsax.IconsaxPlay,
                                    contentDescription = null,
                                )
                                Text(playLabel)
                            }
                        }
                        quietActions()
                    }
                }
            }
        }
    }
}

@Composable
private fun AddToJamButton(onClick: () -> Unit) {
    val page = AppComponents.slot(CollectionsSlots.PageHeader)[AppState.Default]
    MillenniumButton(onClick = onClick, modifier = Modifier.heightIn(min = page.playHeight)) {
        AppIcon(imageVector = Iconsax.IconsaxAddSquare, contentDescription = null)
        Text(stringResource(Res.string.track_options_add_to_jam))
    }
}

@Composable
private fun HeaderAction(
    icon: ImageVector,
    description: String,
    onClick: () -> Unit,
    loading: Boolean = false,
    active: Boolean = false,
) {
    val page = AppComponents.slot(CollectionsSlots.PageHeader)[AppState.Default]
    MillenniumIconButton(
        onClick = onClick,
        loading = loading,
        style = MillenniumIconButtonStyle.Quiet,
        size = DpSize(page.actionSize, page.actionSize),
    ) {
        AppIcon(
            imageVector = icon,
            contentDescription = description,
            tint = if (active) page.activeActionTint else page.actionTint,
            modifier = Modifier.size(page.actionIconSize).shimmerApply(),
        )
    }
}

/** The owner or the artists, then the facts, wrapping onto a second line when they don't fit. */
@Composable
private fun CollectionByline(
    ownerName: String,
    ownerImageURL: String?,
    onOwnerClick: (() -> Unit)?,
    artists: List<MetadataArtist.Basic>,
    onArtistClick: (MetadataArtist.Basic) -> Unit,
    meta: List<String>,
) {
    if (ownerName.isBlank() && artists.isEmpty() && meta.isEmpty()) return
    val look = AppComponents.slot(ContentSlots.CollectionHeader)[AppState.Default]
    val page = AppComponents.slot(CollectionsSlots.PageHeader)[AppState.Default]
    val facts = meta.joinToString(" · ")

    Column(verticalArrangement = Arrangement.spacedBy(look.compactInfoSpacing)) {
        if (artists.isNotEmpty()) {
            FlowRow(itemVerticalAlignment = Alignment.CenterVertically) {
                artists.forEachIndexed { index, artist ->
                    BylineLink(artist.name) { onArtistClick(artist) }
                    if (index < artists.lastIndex) Text(", ", style = page.linkStyle)
                }
            }
        } else if (ownerName.isNotBlank()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(look.ownerSpacing),
            ) {
                val avatar = Modifier.size(look.ownerAvatarSize).clip(CircleShape)
                if (!ownerImageURL.isNullOrBlank()) {
                    AsyncImage(
                        model = ownerImageURL,
                        contentDescription = null,
                        modifier = avatar.shimmerApply(),
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    AppIcon(
                        imageVector = Iconsax.User,
                        contentDescription = null,
                        modifier = avatar.background(look.ownerPlaceholderBackground).padding(look.ownerAvatarSize / 5),
                        tint = look.ownerPlaceholderTint,
                    )
                }
                if (onOwnerClick != null) {
                    BylineLink(ownerName, onOwnerClick)
                } else {
                    TextWithShimmer(text = ownerName, style = page.linkStyle, maxLines = 1)
                }
            }
        }
        if (facts.isNotEmpty()) TextWithShimmer(text = facts, style = page.metaStyle)
    }
}

@Composable
private fun BylineLink(
    text: String,
    onClick: () -> Unit,
) {
    val page = AppComponents.slot(CollectionsSlots.PageHeader)[AppState.Default]
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val focused by interaction.collectIsFocusedAsState()
    TextWithShimmer(
        text = text,
        style = page.linkStyle,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textDecoration = if (hovered || focused) TextDecoration.Underline else null,
        modifier = Modifier.clickable(interactionSource = interaction, indication = null, onClick = onClick),
    )
}

@Composable
@androidx.compose.ui.tooling.preview.Preview
fun CollectionDetailsPreview() {
    CollectionDetails(
        title = "My Playlist",
        description = "A collection of my favorite songs.",
        imageURL = "https://example.com/playlist.jpg",
        ownerName = "John Doe",
        ownerImageURL = "https://example.com/john.jpg",
        onOwnerClick = {},
        onPlay = {},
        onShufflePlay = {},
        onAddToQueue = {},
    )
}
