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

@file:OptIn(ExperimentalComposeUiApi::class)

package org.spotube.spotube.core.clipboard

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.NativeClipboard
import androidx.compose.ui.text.AnnotatedString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.compose_app.clipboardGetText
import uniffi.compose_app.clipboardSetText
import java.awt.datatransfer.ClipboardOwner
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException

private fun safeGetText(): String? = runCatching { clipboardGetText() }.getOrNull()

private fun safeSetText(text: String): Boolean = runCatching { clipboardSetText(text) }.getOrDefault(false)

private fun extractText(transferable: Transferable?): String? {
    if (transferable == null || !transferable.isDataFlavorSupported(DataFlavor.stringFlavor)) {
        return null
    }
    return runCatching {
        when (val data = transferable.getTransferData(DataFlavor.stringFlavor)) {
            is String -> data
            is CharSequence -> data.toString()
            else -> null
        }
    }.getOrNull()
}

private fun extractText(clipEntry: ClipEntry?): String? {
    if (clipEntry == null) return null
    return when (val native = clipEntry.nativeClipEntry) {
        is Transferable -> extractText(native)
        is CharSequence -> native.toString()
        else -> null
    }
}

/**
 * Pure-Java [java.awt.datatransfer.Clipboard] facade backed by the native Rust clipboard.
 *
 * Does not touch `Toolkit.getDefaultToolkit()`, so it works under headless AWT (Nucleus/Tao)
 * while still allowing Compose Foundation's `ClipboardPasteState` and `nativeClipboardHasText`
 * to query available flavors and text state.
 */
private class DesktopAwtClipboard : java.awt.datatransfer.Clipboard("Spotube") {
    override fun getContents(requestor: Any?): Transferable? =
        safeGetText()?.let(::StringSelection)

    override fun setContents(contents: Transferable?, owner: ClipboardOwner?) {
        extractText(contents)?.let(::safeSetText)
    }

    override fun getAvailableDataFlavors(): Array<DataFlavor> =
        if (!safeGetText().isNullOrEmpty()) arrayOf(DataFlavor.stringFlavor) else emptyArray()

    override fun isDataFlavorAvailable(flavor: DataFlavor): Boolean =
        flavor == DataFlavor.stringFlavor && !safeGetText().isNullOrEmpty()

    override fun getData(flavor: DataFlavor): Any {
        if (flavor == DataFlavor.stringFlavor) {
            return safeGetText() ?: throw UnsupportedFlavorException(flavor)
        }
        throw UnsupportedFlavorException(flavor)
    }
}

/**
 * Compose [Clipboard] implementation backed by Rust `arboard` over UniFFI.
 *
 * Replaces Compose Desktop's default `AwtPlatformClipboard`, which returns `NoClipboard`
 * under Nucleus' headless AWT runtime (breaking copy/paste on Windows and other desktops).
 */
class DesktopClipboard : Clipboard {
    private val awtClipboard = DesktopAwtClipboard()

    @Suppress("OVERRIDE_DEPRECATION")
    override val nativeClipboard: NativeClipboard
        get() = awtClipboard

    override suspend fun getClipEntry(): ClipEntry? = withContext(Dispatchers.IO) {
        safeGetText()?.let { ClipEntry(StringSelection(it)) }
    }

    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        withContext(Dispatchers.IO) {
            if (clipEntry == null) {
                safeSetText("")
            } else {
                extractText(clipEntry)?.let(::safeSetText)
            }
        }
    }
}

/**
 * Legacy Compose [ClipboardManager] implementation backed by Rust `arboard` over UniFFI,
 * keeping `LocalClipboardManager` call sites working under headless AWT.
 */
@Suppress("DEPRECATION")
class DesktopClipboardManager : ClipboardManager {
    private val awtClipboard = DesktopAwtClipboard()

    @Suppress("OVERRIDE_DEPRECATION")
    override val nativeClipboard: NativeClipboard
        get() = awtClipboard

    override fun getText(): AnnotatedString? = safeGetText()?.let(::AnnotatedString)

    override fun setText(annotatedString: AnnotatedString) {
        safeSetText(annotatedString.text)
    }

    override fun hasText(): Boolean = !safeGetText().isNullOrEmpty()

    override fun getClip(): ClipEntry? = safeGetText()?.let { ClipEntry(StringSelection(it)) }

    override fun setClip(clipEntry: ClipEntry?) {
        if (clipEntry == null) {
            safeSetText("")
        } else {
            extractText(clipEntry)?.let(::safeSetText)
        }
    }
}
