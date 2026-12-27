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

package org.spotube.spotube.modules.home

import io.github.reactivecircus.cache4k.Cache
import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseGenre
import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseItem
import org.spotube.plugin_interfaces.plugin_apis.metadata.browse.MetadataBrowseSection
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationResult
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationStrategy
import org.spotube.spotube.modules.plugin.PluginManager

private const val RECENT_BROWSE_PAGES = 64L

/** The metadata plugin's browse pages. Every call is null while no plugin is running. */
interface BrowseSource {
    suspend fun featuredItems(): List<MetadataBrowseItem>?

    suspend fun genres(): List<MetadataBrowseGenre>?

    suspend fun list(
        genreId: String,
        paginationStrategy: PaginationStrategy? = null,
    ): PaginationResult<MetadataBrowseSection>?

    /** Everything behind a section; [parentId] is the section's `moreLink`. */
    suspend fun sublist(
        genreId: String,
        parentId: String,
        paginationStrategy: PaginationStrategy? = null,
    ): PaginationResult<MetadataBrowseItem>?

    fun invalidateCaches()
}

/** Cached per plugin and login, so a switch can never show the previous one's pages. */
class HomeScreenRepository(
    private val pluginManager: PluginManager,
) : BrowseSource {
    val plugin
        get() = pluginManager.selectedMetadataPlugin.value

    private val featuredItemCache = Cache.Builder<String, List<MetadataBrowseItem>>().build()
    private val genresCache = Cache.Builder<String, List<MetadataBrowseGenre>>().build()
    private val browseItemCache =
        Cache
            .Builder<Pair<String, PaginationStrategy?>, PaginationResult<MetadataBrowseSection>>()
            .maximumCacheSize(RECENT_BROWSE_PAGES)
            .build()
    private val sublistItemCache =
        Cache
            .Builder<Pair<String, PaginationStrategy?>, PaginationResult<MetadataBrowseItem>>()
            .maximumCacheSize(RECENT_BROWSE_PAGES)
            .build()

    private val sourceKey get() = plugin?.let { "${it.pluginId}|${it.loggedInFlow.value}|" }.orEmpty()

    override fun invalidateCaches() {
        featuredItemCache.invalidateAll()
        genresCache.invalidateAll()
        browseItemCache.invalidateAll()
        sublistItemCache.invalidateAll()
    }

    override suspend fun featuredItems() =
        plugin?.let { plugin ->
            featuredItemCache.get(sourceKey) {
                pluginManager.withScope {
                    plugin.use {
                        metadataBrowseAPI.featured()
                    }
                }
            }
        }

    override suspend fun genres() =
        plugin?.let { plugin ->
            genresCache.get(sourceKey) {
                pluginManager.withScope {
                    plugin.use {
                        metadataBrowseAPI.genres()
                    }
                }
            }
        }

    override suspend fun list(
        genreId: String,
        paginationStrategy: PaginationStrategy?,
    ) = plugin?.let { plugin ->
        browseItemCache.get(
            key = "$sourceKey$genreId" to paginationStrategy,
        ) {
            pluginManager.withScope {
                plugin.use {
                    metadataBrowseAPI.list(genreId, paginationStrategy)
                }
            }
        }
    }

    override suspend fun sublist(
        genreId: String,
        parentId: String,
        paginationStrategy: PaginationStrategy?,
    ) = plugin?.let { plugin ->
        sublistItemCache.get(
            "$sourceKey$genreId/$parentId" to paginationStrategy,
        ) {
            pluginManager.withScope {
                plugin.use {
                    metadataBrowseAPI.sublist(genreId, parentId, paginationStrategy)
                }
            }
        }
    }
}
