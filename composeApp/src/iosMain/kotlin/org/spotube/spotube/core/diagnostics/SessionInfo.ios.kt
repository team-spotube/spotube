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

package org.spotube.spotube.core.diagnostics

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import platform.Foundation.NSBundle
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSThread
import platform.UIKit.UIDevice
import platform.posix.uname
import platform.posix.utsname
import kotlin.experimental.ExperimentalNativeApi

@OptIn(ExperimentalNativeApi::class)
internal actual fun platformSessionInfo(): PlatformSessionInfo {
    val device = UIDevice.currentDevice
    val simulated = NSProcessInfo.processInfo.environment["SIMULATOR_MODEL_IDENTIFIER"] as? String
    return PlatformSessionInfo(
        os = "${device.systemName} ${device.systemVersion}",
        architecture = Platform.cpuArchitecture.name.lowercase(),
        device = if (simulated != null) "$simulated (simulator)" else machineIdentifier() ?: device.model,
        installSource = if (simulated != null) "development build" else installSource(),
        homeDirectories = listOf(NSHomeDirectory()),
        // "Anna's iPhone" before iOS 16, just the model since
        userNames = listOf(device.name).filter { it != device.model })
}

internal actual fun blockingSleep(millis: Long) = NSThread.sleepForTimeInterval(millis / 1000.0)

/** For example `iPhone15,2`. */
@OptIn(ExperimentalForeignApi::class)
private fun machineIdentifier(): String? = memScoped {
    val info = alloc<utsname>()
    if (uname(info.ptr) == 0) info.machine.toKString().ifEmpty { null } else null
}

private fun installSource(): String {
    val bundle = NSBundle.mainBundle
    val receipt = bundle.appStoreReceiptURL
    return when {
        // The App Store and TestFlight strip the profile; every other way to install needs one
        bundle.pathForResource("embedded", "mobileprovision") != null -> "sideloaded"
        receipt?.lastPathComponent == "sandboxReceipt" -> "TestFlight"
        receipt?.path?.let { NSFileManager.defaultManager.fileExistsAtPath(it) } == true -> "App Store"
        else -> "unknown"
    }
}
