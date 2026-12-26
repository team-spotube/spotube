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

package org.spotube.spotube.core.discovery

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

/**
 * Android 17+ blocks all local network traffic (mDNS and incoming connections
 * to the control server) until `ACCESS_LOCAL_NETWORK` is granted; Android 13-16
 * use `NEARBY_WIFI_DEVICES`. Both are in the same permission group, but holding
 * one doesn't grant the other. Requests it when the returned lambda is invoked;
 * the caller decides when (e.g. first visit to the Devices screen).
 */
@Composable
actual fun rememberLocalNetworkPermissionRequester(
    onAnswered: () -> Unit,
    onNotNeeded: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()) { onAnswered() }
    val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN) {
        Manifest.permission.ACCESS_LOCAL_NETWORK
    } else {
        Manifest.permission.NEARBY_WIFI_DEVICES
    }

    return {
        val granted = ContextCompat.checkSelfPermission(
            context,
            permission) == PackageManager.PERMISSION_GRANTED
        if (granted) onNotNeeded() else launcher.launch(permission)
    }
}