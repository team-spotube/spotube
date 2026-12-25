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

package org.spotube.spotube.core.share

import co.touchlab.kermit.Logger
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.Path
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.UIViewController
import platform.UIKit.popoverPresentationController

class IosShareService : ShareService {
    private val logger = Logger.withTag("IosShareService")

    override fun share(url: String, title: String) {
        val nsUrl = NSURL.URLWithString(url) ?: return
        present(listOf(title, url, nsUrl))
    }

    override suspend fun shareFile(file: Path, title: String, mimeType: String): ShareFileResult =
        withContext(Dispatchers.Main) {
            val path = file.toString()
            // A file URL: a plain path would be shared as text
            if (NSFileManager.defaultManager.fileExistsAtPath(path) && present(listOf(NSURL.fileURLWithPath(path)))) {
                ShareFileResult.ShareSheetShown
            } else {
                logger.w { "Could not share the file" }
                ShareFileResult.Failed
            }
        }

    @OptIn(ExperimentalForeignApi::class)
    private fun present(items: List<Any>): Boolean {
        val presenter = topViewController() ?: return false
        val sheet = UIActivityViewController(items, null)
        // On iPad the sheet is a popover, and presenting one without a source crashes
        sheet.popoverPresentationController?.let { popover ->
            popover.sourceView = presenter.view
            popover.sourceRect = presenter.view.bounds.useContents {
                CGRectMake(origin.x + size.width / 2, origin.y + size.height / 2, 0.0, 0.0)
            }
            popover.permittedArrowDirections = 0uL
        }
        presenter.presentViewController(sheet, true, null)
        return true
    }

    /** Presenting from a controller that already presents something (a dialog, a sheet) does nothing. */
    private fun topViewController(): UIViewController? {
        var top = UIApplication.sharedApplication.keyWindow?.rootViewController ?: return null
        while (true) {
            top = top.presentedViewController?.takeIf { !it.isBeingDismissed() } ?: return top
        }
    }
}
