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

package org.spotube.spotube.core.di

import co.touchlab.kermit.Logger
import co.touchlab.kermit.koin.KermitKoinLogger
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import coil3.network.ktor3.KtorNetworkFetcherFactory
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.koin.core.context.startKoin
import org.koin.dsl.KoinAppDeclaration
import org.spotube.spotube.core.network.HttpClientFactory
import org.spotube.spotube.core.ui.image.ArtworkThumbnailMapper
import org.spotube.spotube.getPlatform
import org.spotube.spotube.isDesktop

private const val DESKTOP_DECODED_ARTWORK_CACHE_BYTES = 16L * 1024 * 1024

private object ArtworkNetworkClient : KoinComponent {
    val factory: HttpClientFactory by inject()
}

fun initKoin(configuration: KoinAppDeclaration? = null) {
    SingletonImageLoader.setSafe { context ->
        val builder = ImageLoader.Builder(context)
            .components {
                add(ArtworkThumbnailMapper)
                // Coil's service-loaded Ktor fetcher creates a second engine-backed client.
                // Reuse the app's connection pool instead; Coil never owns or closes it.
                add(KtorNetworkFetcherFactory(httpClient = { ArtworkNetworkClient.factory.default }))
            }
        if (getPlatform().isDesktop()) {
            // Skia's bitmap pixels live outside the managed heap. Keep the recently used
            // decoded covers here; Coil's disk cache still has the encoded artwork on a miss.
            builder.memoryCache { MemoryCache.Builder().maxSizeBytes(DESKTOP_DECODED_ARTWORK_CACHE_BYTES).build() }
        }
        builder.build()
    }
    startKoin {
        configuration?.invoke(this)
        logger(
            KermitKoinLogger(Logger.withTag("koin"))
        )
        modules(
            sharedModules,
            platformModules
        )
    }

}
