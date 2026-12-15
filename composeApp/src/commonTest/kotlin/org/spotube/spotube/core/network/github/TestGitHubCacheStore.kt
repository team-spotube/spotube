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

package org.spotube.spotube.core.network.github

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.test.TestScope
import okio.FileSystem
import okio.Path
import okio.SYSTEM
import kotlin.random.Random

/** A fresh preferences file in the temp directory, like `Database.githubCacheDataStore` but per test. */
fun TestScope.testGitHubDataStore(): Pair<DataStore<Preferences>, Path> {
    val dir = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "spotube-github-cache-test-${Random.nextLong().toULong()}"
    val file = dir / "spotube_github_cache.preferences_pb"
    return PreferenceDataStoreFactory.createWithPath(scope = backgroundScope, produceFile = { file }) to file
}

fun TestScope.testGitHubCacheStore(): GitHubCacheStore = GitHubCacheStore(testGitHubDataStore().first)
