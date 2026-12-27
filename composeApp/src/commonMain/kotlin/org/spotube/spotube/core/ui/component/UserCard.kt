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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import org.jetbrains.compose.resources.stringResource
import org.spotube.plugin_interfaces.plugin_apis.metadata.user.MetadataUser
import org.spotube.spotube.core.ui.component.cards.AvatarCard
import org.spotube.spotube.core.ui.image.asArtworkModel
import org.spotube.spotube.core.ui.theming.engine.safeWebUrl
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.media_user

/** The app has no page for a user, so the card opens their profile on the web, or isn't tappable without one. */
@Composable
fun UserCard(
    user: MetadataUser,
    modifier: Modifier = Modifier,
) {
    val uriHandler = LocalUriHandler.current
    val profile = remember(user.externalUri) { user.externalUri?.let(::safeWebUrl) }
    AvatarCard(
        title = user.displayName ?: user.username,
        subtitle = stringResource(Res.string.media_user),
        imageModel = user.thumbnails.asArtworkModel(),
        onClick = if (profile == null) null else ({ runCatching { uriHandler.openUri(profile) } }),
        modifier = modifier,
    )
}
