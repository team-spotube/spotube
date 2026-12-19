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
import androidx.compose.ui.Modifier

/** False where the platform has no [CanvasVideo] yet (iOS); the lyrics view then ignores canvases. */
expect val CanvasVideoSupported: Boolean

/**
 * A muted, endlessly looping video (a track's canvas) that fills its box, cropped to cover it.
 * Transparent until the first frame arrives, so whatever is drawn behind it shows meanwhile.
 * [url] must already be checked with `safeCanvasUrl`.
 */
@Composable
expect fun CanvasVideo(url: String, modifier: Modifier)
